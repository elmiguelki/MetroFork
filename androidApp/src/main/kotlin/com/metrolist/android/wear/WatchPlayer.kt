package com.metrolist.android.wear

import com.metrolist.android.playback.OtherDevicePlayback
import com.metrolist.android.playback.OtherDevicePlayer
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.wear.WearConnection
import com.metrolist.shared.wear.WearPlayerState
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearRemoteCommand
import com.metrolist.shared.wear.toSongItem
import com.metrolist.shared.wear.toWearSong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A watch with this app that music can be sent to. */
internal class NearbyWatch(
    val name: String,
    /** Reports whether the watch received the queue. */
    val play: suspend (queue: WearRemoteCommand.PlayQueue, opensApp: Boolean) -> Boolean,
    /** The version of its app. Empty when that is older than the question, and null when the watch does not answer. */
    val askVersion: suspend () -> String?,
)

/** What the watch plays by itself, for as long as it keeps its channel open. */
internal object WatchPlayer : OtherDevicePlayer {
    /** A message to the watch holds up to 100 KB. */
    private const val MAX_SONGS = 100
    private val mutablePlayback = MutableStateFlow<OtherDevicePlayback?>(null)
    override val playback: StateFlow<OtherDevicePlayback?> = mutablePlayback

    /** The newest channel. An older one can take a while to notice that the watch has left. */
    @Volatile
    private var commands: Channel<WearRemoteCommand>? = null

    suspend fun follow(connection: WearConnection) =
        coroutineScope {
            val outgoing = Channel<WearRemoteCommand>(Channel.BUFFERED)
            commands = outgoing
            val sender = launch { for (command in outgoing) connection.send(command) }
            try {
                while (isActive) {
                    val state = runInterruptible { connection.receive<WearPlayerState>() }
                    if (commands === outgoing) mutablePlayback.value = state.toPlayback()
                }
            } finally {
                sender.cancel()
                if (commands === outgoing) {
                    commands = null
                    mutablePlayback.value = null
                }
            }
        }

    private fun castDevice(name: String) =
        CastDevice(
            id = WearProtocol.WATCH_DEVICE_ID,
            name = name,
            protocol = CastProtocol.METROLIST,
            host = "",
            port = 0,
            kind = CastDeviceKind.WATCH,
        )

    private fun WearPlayerState.toPlayback(): OtherDevicePlayback? =
        song?.let {
            OtherDevicePlayback(
                player = this@WatchPlayer,
                device = castDevice(deviceName),
                song = it.toSongItem(),
                trackId = it.id,
                isPlaying = isPlaying,
                reportedPositionMs = positionMs,
                reportedAtMs = System.currentTimeMillis(),
                durationMs = durationMs,
                volume = volume,
                isShuffling = isShuffled,
                isSmartShuffling = isSmartShuffled,
                repeatMode = repeatMode,
            )
        }

    private fun send(command: WearRemoteCommand) {
        commands?.trySend(command)
    }

    /** The watch's own report can take seconds while its screen is off. */
    private fun expect(change: OtherDevicePlayback.() -> OtherDevicePlayback) {
        mutablePlayback.update { it?.copy(reportedPositionMs = it.positionMs, reportedAtMs = System.currentTimeMillis())?.change() }
    }

    override fun setPlaying(isPlaying: Boolean) {
        expect { copy(isPlaying = isPlaying) }
        send(WearRemoteCommand.SetPlaying(isPlaying))
    }

    override fun next() = send(WearRemoteCommand.Next)

    override fun previous() = send(WearRemoteCommand.Previous)

    override fun seekTo(positionMs: Long) {
        expect { copy(reportedPositionMs = positionMs) }
        send(WearRemoteCommand.SeekTo(positionMs))
    }

    override fun setVolume(volume: Float) {
        expect { copy(volume = volume) }
        send(WearRemoteCommand.SetVolume(volume))
    }

    override fun toggleShuffle() = send(WearRemoteCommand.ToggleShuffle)

    override fun setRepeatMode(mode: Int) = send(WearRemoteCommand.CycleRepeat)

    /** Null while no watch is in reach. */
    val nearby = MutableStateFlow<NearbyWatch?>(null)

    val device: Flow<CastDevice?> = nearby.map { watch -> watch?.let { castDevice(it.name) } }

    /** Plays [songs] on the watch from the first one. Reports whether the watch received them. */
    suspend fun play(
        songs: List<SongItem>,
        positionMs: Long,
    ): Boolean {
        val queue = WearRemoteCommand.PlayQueue(songs.take(MAX_SONGS).map { it.toWearSong() }, positionMs = positionMs)
        // A player that already runs needs no screen. Without one, only an open app may start to play.
        return nearby.value?.play?.invoke(queue, playback.value?.isPlaying != true) == true
    }

    /** The watch sends its queue and stops once the phone has it. */
    override fun playHere() = send(WearRemoteCommand.MoveToPhone)
}
