package com.metrolist.android.playback

import android.content.Context
import com.metrolist.android.R
import com.metrolist.shared.api.lyrics.LyricsTranslationClient
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.DjIntroduction
import com.metrolist.shared.playback.DjTheme
import com.metrolist.shared.playback.PlaybackSnackbarEvents
import com.metrolist.shared.playback.djBlock
import com.metrolist.shared.playback.spokenArtist
import com.metrolist.shared.playback.spokenTitle
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Lets the song be heard, and a blend finish, before the voice comes in. */
private const val SPEECH_DELAY_MS = 1_500L
private const val COMMENTARY_WAIT_MS = 12_000L
private val VOICE_RECOVERY_LIMIT = 6.seconds
private const val PAUSE_GRACE_MS = 700L
private const val MUSIC_GAIN_UNDER_SPEECH = 0.3f
private const val FADE_STEPS = 12
private const val FADE_STEP_MS = 30L

/** Presents each DJ block aloud over the start of its first song. Runs on the main thread, like the queue. */
internal class AndroidDjHost(
    private val scope: CoroutineScope,
    private val context: Context,
    private val player: AndroidPlaybackPlayer,
    private val commentator: LyricsTranslationClient,
    private val playsOnThisDevice: () -> Boolean,
) {
    private class Pending(
        val introduction: DjIntroduction,
        val commentary: Deferred<String?>?,
    ) {
        val songId = introduction.songs.first().id
    }

    private val pending = mutableListOf<Pending>()
    private var voice: AndroidDjVoice? = null
    private var voiceChoice = 0
    private var fade: Job? = null
    private var presentation: Job? = null
    private var musicGain = 1f
    private var warnedAboutVoice = false

    /** Prepares the words for [songs], a block that was just queued behind [previous]. */
    fun prepare(
        songs: List<SongItem>,
        previous: SongItem?,
        opensSession: Boolean = false,
    ) {
        val block = songs.firstOrNull()?.djBlock ?: return
        if (!Settings.shared.djSpeaks) return
        val introduction = DjIntroduction(block, songs, previous, opensSession)
        val commentary =
            if (Settings.shared.djUsesAi && Settings.shared.hasAiCredentials) {
                scope.async {
                    commentator
                        .writeDjCommentary(introduction, Locale.getDefault().getDisplayName(Locale.ENGLISH))
                        .onFailure { Timber.tag(TAG).w("AI commentary failed: %s", it::class.simpleName) }
                        .getOrNull()
                }
            } else {
                null
            }
        pending += Pending(introduction, commentary)
        startedVoice()
    }

    private fun startedVoice(): AndroidDjVoice = voice ?: AndroidDjVoice(context).also { voice = it }

    /** Drops the words for blocks that will not play. */
    fun clear() {
        pending.forEach { it.commentary?.cancel() }
        pending.clear()
    }

    fun stop() {
        clear()
        presentation?.cancel()
    }

    fun observe() {
        scope.launch {
            player.currentSong.distinctUntilChangedBy { it?.id }.collectLatest { song ->
                val index = pending.indexOfFirst { it.songId == song?.id }
                if (index < 0) return@collectLatest
                val current = pending[index]
                pending.subList(0, index).forEach { it.commentary?.cancel() }
                pending.subList(0, index + 1).clear()
                try {
                    coroutineScope { presentation = launch { present(current) } }
                } finally {
                    current.commentary?.cancel()
                }
            }
        }
    }

    fun release() {
        voice?.shutdown()
        voice = null
    }

    private suspend fun present(current: Pending) {
        player.isPlaying.first { it }
        delay(SPEECH_DELAY_MS)
        val commentary = current.commentary?.let { withTimeoutOrNull(COMMENTARY_WAIT_MS) { it.await() } }
        if (!Settings.shared.djSpeaks || !playsOnThisDevice() || !player.isPlaying.value) return
        if (commentary != null) {
            speakOverMusic(commentary, Locale.getDefault())
        } else {
            speakOverMusic(localWords(current.introduction), Locale.forLanguageTag(context.getString(R.string.dj_speech_language)))
        }
    }

    private suspend fun speakOverMusic(
        text: String,
        locale: Locale,
    ) = coroutineScope {
        val speaking =
            launch {
                try {
                    val result = say(text, locale)
                    if (result != AndroidDjVoice.Result.SPOKEN && !warnedAboutVoice) {
                        warnedAboutVoice = true
                        Timber.tag(TAG).w("Introduction in %s failed: %s", locale.toLanguageTag(), result)
                        PlaybackSnackbarEvents.emit(context.getString(R.string.dj_no_voice, locale.displayLanguage))
                    }
                } finally {
                    fadeMusicTo(1f)
                }
            }
        val pauseWatch =
            launch {
                while (true) {
                    player.isPlaying.first { !it }
                    // A short rebuffer is not a pause.
                    delay(PAUSE_GRACE_MS)
                    if (!player.isPlaying.value) speaking.cancel()
                }
            }
        speaking.join()
        pauseWatch.cancel()
    }

    /** Android can stop the engine at any time, and an installed voice can turn out to be broken. */
    private suspend fun say(
        text: String,
        locale: Locale,
    ): AndroidDjVoice.Result {
        val start = TimeSource.Monotonic.markNow()
        var result = AndroidDjVoice.Result.NO_VOICE
        for (choice in listOf(voiceChoice, voiceChoice, voiceChoice + 1, voiceChoice + 2)) {
            var hasStarted = false
            result =
                startedVoice().say(text, locale, player.localVolume.value, choice) {
                    hasStarted = true
                    fadeMusicTo(MUSIC_GAIN_UNDER_SPEECH)
                }
            if (hasStarted) voiceChoice = choice
            if (hasStarted || start.elapsedNow() > VOICE_RECOVERY_LIMIT) break
            release()
        }
        return result
    }

    private fun localWords(introduction: DjIntroduction): String {
        val first = introduction.songs.first()
        val label = introduction.block.label.orEmpty()
        val title = first.spokenTitle
        val artist = first.spokenArtist
        val words =
            when (introduction.block.theme) {
                DjTheme.FAVORITES -> context.getString(R.string.dj_say_favorites, title, artist)
                DjTheme.FORGOTTEN -> context.getString(R.string.dj_say_forgotten, title, artist)
                DjTheme.DISCOVERY -> context.getString(R.string.dj_say_discovery, title, artist)
                DjTheme.MOOD -> context.getString(R.string.dj_say_mood, title, artist, label)
                DjTheme.ARTIST -> context.getString(R.string.dj_say_artist, title, label)
                DjTheme.DECADE -> context.getString(R.string.dj_say_decade, title, artist, label)
                DjTheme.REQUEST -> context.getString(R.string.dj_say_request, title, artist)
            }
        return if (introduction.opensSession) "${context.getString(R.string.dj_say_welcome)} $words" else words
    }

    private fun fadeMusicTo(gain: Float) {
        fade?.cancel()
        if (musicGain == gain) return
        val start = musicGain
        fade =
            scope.launch {
                repeat(FADE_STEPS) { step ->
                    musicGain = if (step == FADE_STEPS - 1) gain else start + (gain - start) * (step + 1) / FADE_STEPS
                    player.setSpeechGain(musicGain)
                    delay(FADE_STEP_MS)
                }
            }
    }

    private companion object {
        const val TAG = "DjHost"
    }
}
