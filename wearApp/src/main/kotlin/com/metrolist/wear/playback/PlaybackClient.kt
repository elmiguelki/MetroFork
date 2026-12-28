package com.metrolist.wear.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.toWearSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import timber.log.Timber

private const val DISCONNECT_DELAY_MS = 120_000L

data class PlaybackState(
    val song: WearSong? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    /** Playback is wanted but waits for headphones. */
    val needsOutput: Boolean = false,
    val hasError: Boolean = false,
    val isShuffled: Boolean = false,
    val isSmartShuffled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val index: Int = 0,
    val queue: List<WearSong> = emptyList(),
    /** Indices into [queue] in the order they play. */
    val playOrder: List<Int> = emptyList(),
    val suggestedIds: Set<String> = emptySet(),
)

/** Also true while the song loads. */
internal val Player.wantsPlayback: Boolean
    get() = playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

internal fun Player.togglePlay() {
    if (wantsPlayback) {
        pause()
    } else {
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        play()
    }
}

internal fun Player.nextRepeatMode(): Int =
    when (repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }

internal fun Player.songs(): List<WearSong> = List(mediaItemCount) { getMediaItemAt(it).toWearSong() }.filterNotNull()

/** The screens' access to [PlaybackService]. Call it on the main thread. */
class PlaybackClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val smartShuffle: SmartShuffle,
) {
    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState
    private var controller: MediaController? = null

    var isAppOpen = false
        private set
    private var connecting: Job? = null
    private var disconnecting: Job? = null
    private var radio: Job? = null
    private var queueItems: List<MediaItem> = emptyList()
    private var queueSongs: List<WearSong> = emptyList()

    init {
        scope.launch(Dispatchers.Main) { smartShuffle.state.collect { update() } }
    }

    val positionMs: Long get() = controller?.currentPosition ?: 0L
    val durationMs: Long get() = controller?.duration?.takeIf { it > 0L } ?: (state.value.song?.durationSeconds ?: 0L) * 1_000L

    /** Called when the app opens. */
    fun open() {
        isAppOpen = true
        connect()
    }

    private fun connect() {
        disconnecting?.cancel()
        if (controller != null || connecting?.isActive == true) return
        connecting =
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                    controller =
                        MediaController
                            .Builder(context, token)
                            .setListener(
                                object : MediaController.Listener {
                                    override fun onDisconnected(controller: MediaController) {
                                        this@PlaybackClient.controller = null
                                    }
                                },
                            ).buildAsync()
                            .await()
                            .also { it.addListener(stateListener) }
                    update()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.w(error, "Could not connect to playback")
                }
            }
    }

    /**
     * Lets the service stop once the app is closed and nothing plays. It waits because the system's panel for choosing
     * headphones also closes the app, and the player has to be there to start once they are chosen.
     */
    fun close() {
        isAppOpen = false
        disconnecting?.cancel()
        disconnecting =
            scope.launch(Dispatchers.Main) {
                delay(DISCONNECT_DELAY_MS)
                release()
            }
    }

    private fun release() {
        connecting?.cancel()
        controller?.release()
        controller = null
    }

    fun play(
        songs: List<WearSong>,
        startIndex: Int = 0,
        shuffled: Boolean = false,
    ) = play(songs, startIndex, shuffled, isRadio = false)

    private fun play(
        songs: List<WearSong>,
        startIndex: Int,
        shuffled: Boolean,
        isRadio: Boolean,
        positionMs: Long = 0L,
    ) = withController {
        if (songs.isEmpty()) return@withController
        radio?.cancel()
        smartShuffle.reset(isRadio)
        it.shuffleModeEnabled = shuffled
        it.setMediaItems(songs.map { song -> song.toMediaItem() }, if (shuffled) songs.indices.random() else startIndex, positionMs)
        it.prepare()
        it.play()
    }

    /** Continues a queue from another device. */
    fun play(
        songs: List<WearSong>,
        startIndex: Int,
        positionMs: Long,
    ) = play(songs, startIndex, shuffled = false, isRadio = false, positionMs)

    /** Plays [song] at once and continues with songs like it when they arrive. */
    fun startRadio(song: WearSong) {
        play(listOf(song), startIndex = 0, shuffled = false, isRadio = true)
        radio =
            scope.launch(Dispatchers.Main) {
                try {
                    val songs = GlobalYouTube.repository.startRadioQueue(song.id).songs
                    val similar = songs.filterNot { it.id == song.id }.map { it.toWearSong().toMediaItem() }
                    withController { if (it.currentMediaItem?.mediaId == song.id) it.addMediaItems(similar) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.w(error, "Radio is unavailable")
                }
            }
    }

    fun playNext(song: WearSong) = add(song) { it.currentMediaItemIndex + 1 }

    fun addToQueue(song: WearSong) = add(song) { it.mediaItemCount }

    private fun add(
        song: WearSong,
        index: (Player) -> Int,
    ) = withController {
        if (it.mediaItemCount == 0) {
            it.setMediaItem(song.toMediaItem())
            it.prepare()
            it.play()
        } else {
            it.addMediaItem(index(it), song.toMediaItem())
        }
    }

    fun togglePlay() =
        withController {
            it.togglePlay()
        }

    fun pause() = withController { it.pause() }

    fun next() = withController { it.seekToNext() }

    fun previous() = withController { it.seekToPrevious() }

    fun skipTo(index: Int) =
        withController {
            it.seekToDefaultPosition(index)
            it.prepare()
            it.play()
        }

    fun removeFromQueue(index: Int) = withController { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) }

    /** Off, shuffle, smart shuffle, and off again. */
    fun toggleShuffle() =
        withController {
            if (!it.shuffleModeEnabled || !smartShuffle.enable(state.value.queue)) it.shuffleModeEnabled = !it.shuffleModeEnabled
        }

    fun cycleRepeat() =
        withController {
            it.repeatMode = it.nextRepeatMode()
        }

    /** The controller only works on the main thread, and messages from the phone arrive on another one. */
    private fun withController(action: (MediaController) -> Unit) {
        scope.launch(Dispatchers.Main.immediate) {
            if (controller?.isConnected != true) {
                connect()
                connecting?.join()
            }
            controller?.let(action)
        }
    }

    private fun update() {
        val player = controller ?: return
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        if (items != queueItems) {
            queueItems = items
            queueSongs =
                items.map {
                    it.toWearSong() ?: WearSong(
                        it.mediaId,
                        it.mediaMetadata.title
                            ?.toString()
                            .orEmpty(),
                        "",
                    )
                }
        }
        val wantsPlayback = player.wantsPlayback
        mutableState.value =
            PlaybackState(
                song = queueSongs.getOrNull(player.currentMediaItemIndex),
                isPlaying = wantsPlayback && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isBuffering = wantsPlayback && player.playbackState == Player.STATE_BUFFERING,
                needsOutput =
                    wantsPlayback && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
                hasError = player.playerError != null,
                isShuffled = player.shuffleModeEnabled,
                isSmartShuffled = player.shuffleModeEnabled && smartShuffle.state.value.isEnabled,
                repeatMode = player.repeatMode,
                index = player.currentMediaItemIndex,
                queue = queueSongs,
                playOrder = if (player.shuffleModeEnabled) player.shuffledOrder() else queueSongs.indices.toList(),
                suggestedIds = smartShuffle.state.value.suggestedIds,
            )
    }

    private val stateListener =
        object : Player.Listener {
            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                update()
                // The service gave the paused player up. Its session only ends without a controller.
                if (!isAppOpen && events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_IDLE) {
                    scope.launch(Dispatchers.Main) { release() }
                }
            }
        }
}
