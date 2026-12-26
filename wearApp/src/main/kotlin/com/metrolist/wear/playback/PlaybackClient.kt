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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import timber.log.Timber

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

/** The screens' access to [PlaybackService]. Call it on the main thread. */
class PlaybackClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val smartShuffle: SmartShuffle,
) {
    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState
    private var controller: MediaController? = null
    private var connecting: Job? = null
    private var radio: Job? = null
    private var queueItems: List<MediaItem> = emptyList()
    private var queueSongs: List<WearSong> = emptyList()

    init {
        scope.launch(Dispatchers.Main) { smartShuffle.state.collect { update() } }
    }

    val positionMs: Long get() = controller?.currentPosition ?: 0L
    val durationMs: Long get() = controller?.duration?.takeIf { it > 0L } ?: (state.value.song?.durationSeconds ?: 0L) * 1_000L

    fun connect() {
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

    /** Lets the service stop once the app is closed and nothing plays. */
    fun disconnect() {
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
    ) = withController {
        if (songs.isEmpty()) return@withController
        radio?.cancel()
        smartShuffle.reset(isRadio)
        it.shuffleModeEnabled = shuffled
        it.setMediaItems(songs.map { song -> song.toMediaItem() }, if (shuffled) songs.indices.random() else startIndex, 0L)
        it.prepare()
        it.play()
    }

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
            if (it.playWhenReady && it.playbackState != Player.STATE_IDLE && it.playbackState != Player.STATE_ENDED) {
                it.pause()
            } else {
                if (it.playbackState == Player.STATE_IDLE) it.prepare()
                if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
                it.play()
            }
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
            it.repeatMode =
                when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
        }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.takeIf { it.isConnected }?.let(action) ?: scope.launch(Dispatchers.Main) {
            connect()
            connecting?.join()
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
        val wantsPlayback = player.playWhenReady && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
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
            ) = update()
        }
}
