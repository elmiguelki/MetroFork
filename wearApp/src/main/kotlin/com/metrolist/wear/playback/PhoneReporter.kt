package com.metrolist.wear.playback

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.shared.wear.WearPlayerState
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.wear.sync.PhoneLink
import com.metrolist.wear.sync.PhoneRemote
import com.metrolist.wear.sync.useCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Lets the phone show and control what the watch plays by itself. */
class PhoneReporter(
    private val context: Context,
    private val link: PhoneLink,
    private val remote: PhoneRemote,
    private val smartShuffle: SmartShuffle,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val state = MutableStateFlow(WearPlayerState())

    /** When [state] was taken, in the time of [SystemClock.elapsedRealtime]. */
    @Volatile
    private var updatedAtMs = 0L

    /** Reports the position only when something else changes, since the phone counts on by itself. */
    fun update(player: ExoPlayer) {
        val song = player.currentMediaItem?.toWearSong()
        updatedAtMs = SystemClock.elapsedRealtime()
        state.value =
            WearPlayerState(
                song = song,
                isPlaying = player.isPlaying,
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { it > 0 } ?: ((song?.durationSeconds ?: 0) * 1_000),
                isShuffled = player.shuffleModeEnabled,
                isSmartShuffled = player.shuffleModeEnabled && smartShuffle.state.value.isEnabled,
                repeatMode = player.repeatMode,
                volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            )
    }

    /** Keeps a channel to the phone open while the watch plays, and for a while after it paused. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(player: () -> ExoPlayer) =
        state
            .map { it.isPlaying }
            .distinctUntilChanged()
            .transformLatest { isPlaying ->
                if (isPlaying) {
                    emit(true)
                } else {
                    delay(PAUSED_VISIBLE)
                    emit(false)
                }
            }.distinctUntilChanged()
            .collectLatest { isVisible ->
                while (isVisible) {
                    try {
                        connect(player)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: IOException) {
                        Timber.d(error, "The phone does not follow the watch")
                    }
                    delay(RECONNECT)
                }
            }

    private suspend fun connect(player: () -> ExoPlayer) =
        link.open(WearProtocol.OP_PLAYER).useCancellable { connection ->
            val deviceName = link.watchName() ?: Build.MODEL
            coroutineScope {
                val sender =
                    launch {
                        state.collect {
                            // Opening the channel takes a while, and the song goes on meanwhile.
                            val elapsedMs = if (it.isPlaying) SystemClock.elapsedRealtime() - updatedAtMs else 0
                            connection.send(it.copy(deviceName = deviceName, positionMs = it.positionMs + elapsedMs))
                        }
                    }
                try {
                    while (isActive) {
                        val command = connection.receive<WearRemoteCommand>()
                        withContext(Dispatchers.Main) { execute(command, player()) }
                    }
                } finally {
                    sender.cancel()
                }
            }
        }

    private suspend fun execute(
        command: WearRemoteCommand,
        player: ExoPlayer,
    ) {
        when (command) {
            WearRemoteCommand.TogglePlay -> {
                player.togglePlay()
            }

            is WearRemoteCommand.SetPlaying -> {
                if (command.isPlaying != player.wantsPlayback) player.togglePlay()
            }

            WearRemoteCommand.Next -> {
                player.seekToNext()
            }

            WearRemoteCommand.Previous -> {
                player.seekToPrevious()
            }

            is WearRemoteCommand.SeekTo -> {
                player.seekTo(command.positionMs)
            }

            WearRemoteCommand.ToggleShuffle -> {
                if (!player.shuffleModeEnabled ||
                    !smartShuffle.enable(player.songs())
                ) {
                    player.shuffleModeEnabled = !player.shuffleModeEnabled
                }
            }

            WearRemoteCommand.CycleRepeat -> {
                player.repeatMode = player.nextRepeatMode()
            }

            is WearRemoteCommand.SetVolume -> {
                val level = (command.volume.coerceIn(0f, 1f) * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
                update(player)
            }

            WearRemoteCommand.MoveToPhone -> {
                val songs = player.songs()
                val index = songs.indexOfFirst { it.id == player.currentMediaItem?.mediaId }
                if (index >= 0 && remote.play(songs, index, player.currentPosition)) player.pause()
            }

            else -> {
                Timber.d("The watch does not support this command")
            }
        }
    }

    private companion object {
        val PAUSED_VISIBLE = 10.minutes
        val RECONNECT = 5.seconds
    }
}
