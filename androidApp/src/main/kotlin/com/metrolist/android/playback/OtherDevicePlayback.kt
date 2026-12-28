package com.metrolist.android.playback

import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.listentogether.AndroidListenTogetherManager
import com.metrolist.android.spotifyconnect.AndroidSpotifyConnect
import com.metrolist.android.spotifyconnect.deviceName
import com.metrolist.android.wear.WatchPlayer
import com.metrolist.shared.cast.CastConnectionStatus
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.playback.MusicQueueState
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A player on another device, which the phone shows and controls in place of its own. */
internal interface OtherDevicePlayer {
    /** Null while it has nothing to show. */
    val playback: StateFlow<OtherDevicePlayback?>

    fun setPlaying(isPlaying: Boolean)

    fun next()

    fun previous()

    fun seekTo(positionMs: Long)

    fun setVolume(volume: Float)

    fun toggleShuffle()

    /** Takes one of the repeat modes of Media3's player. */
    fun setRepeatMode(mode: Int)

    /** Continues the playback on this phone. */
    fun playHere()
}

internal data class OtherDevicePlayback(
    val player: OtherDevicePlayer,
    val device: CastDevice,
    val song: SongItem,
    /** Stays the same while [song] is looked up. */
    val trackId: String,
    val isPlaying: Boolean,
    /** The position at [reportedAtMs], in milliseconds since the epoch. */
    val reportedPositionMs: Long,
    val reportedAtMs: Long,
    val durationMs: Long,
    val volume: Float,
    /** Whether the device keeps its volume to itself. */
    val isVolumeFixed: Boolean = false,
    val isShuffling: Boolean,
    val isSmartShuffling: Boolean,
    val repeatMode: Int,
) {
    val positionMs: Long
        get() {
            val elapsedMs = if (isPlaying) (System.currentTimeMillis() - reportedAtMs).coerceAtLeast(0) else 0
            val position = reportedPositionMs + elapsedMs
            return if (durationMs > 0) position.coerceIn(0, durationMs) else position
        }

    // Keys of the local queue count up from zero, so this one never names one of its entries.
    val queueEntry: MusicQueueEntry
        get() = MusicQueueEntry(Long.MIN_VALUE + (trackId.hashCode().toLong() and 0xffffffffL), song)

    val queueState: MusicQueueState get() = MusicQueueState(listOf(queueEntry), currentIndex = 0)

    /** The rest of the app shows the device like a cast receiver. */
    val castState: CastState
        get() =
            CastState(
                status = CastConnectionStatus.CONNECTED,
                device = device,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                volume = volume,
            )
}

/** Picks what the phone's player shows while the phone plays nothing itself. */
internal object OtherDevices {
    private const val POSITION_INTERVAL_MS = 500L
    private val mutablePlayback = MutableStateFlow<OtherDevicePlayback?>(null)
    private val mutablePositionMs = MutableStateFlow(0L)

    /** The player and track that the user swiped away. */
    private val dismissed = MutableStateFlow<Pair<OtherDevicePlayer, String>?>(null)

    val playback: StateFlow<OtherDevicePlayback?> = mutablePlayback

    /** Whether the user wants Spotify's playback shown while the app is closed. */
    val listensInBackground: Boolean
        get() = Settings.shared.spotifyConnectEnabled && Settings.shared.spotifyConnectBackground

    fun listensInBackground(): Flow<Boolean> = snapshotFlow { listensInBackground }.distinctUntilChanged()

    /** Follows [playback], whose own position only changes when it is asked. */
    val positionMs: StateFlow<Long> = mutablePositionMs

    fun start(
        context: Context,
        connection: PlayerConnection,
        scope: CoroutineScope,
    ) {
        scope.launch(Dispatchers.Main) {
            combine(
                AndroidSpotifyConnect.playback,
                WatchPlayer.playback,
                connection.isUsed(),
                dismissed,
            ) { spotify, watch, isUsed, hidden ->
                val candidates = listOfNotNull(watch, spotify).filterNot { isUsed || hidden == it.player to it.trackId }
                candidates.firstOrNull { it.isPlaying } ?: candidates.firstOrNull()
            }.collectLatest { current ->
                mutablePositionMs.value = current?.positionMs ?: 0L
                mutablePlayback.value = current
                while (current?.isPlaying == true) {
                    delay(POSITION_INTERVAL_MS)
                    mutablePositionMs.value = current.positionMs
                }
            }
        }
        scope.launch(Dispatchers.Main) {
            val isForeground =
                ProcessLifecycleOwner
                    .get()
                    .lifecycle.currentStateFlow
                    .map { it.isAtLeast(Lifecycle.State.STARTED) }
            combine(
                playback.map { it?.isPlaying == true },
                listensInBackground(),
                isForeground,
            ) { isPlaying, listens, foreground -> if (foreground) isPlaying to listens else false to false }
                .distinctUntilChanged()
                .collect { (isPlaying, listens) -> if (isPlaying || listens) OtherDeviceService.start(context.applicationContext) }
        }
        scope.launch { listensInBackground().collect { OtherDeviceStartReceiver.setEnabled(context.applicationContext, it) } }
    }

    /** The Spotify app on this phone shows its own controls. */
    fun playsOnThisPhone(
        context: Context,
        device: CastDevice,
    ) = device.kind == CastDeviceKind.PHONE &&
        (device.name == deviceName(context) || context.getSystemService(AudioManager::class.java).isMusicActive)

    /** Hides the playback until its device plays another track. */
    fun dismiss() {
        dismissed.value = playback.value?.let { it.player to it.trackId }
    }

    private fun PlayerConnection.isUsed(): Flow<Boolean> =
        combine(
            localPlayback.wantsPlayback,
            localPlayback.castState,
            AndroidDeviceConnect.manager.remote.state,
            AndroidListenTogetherManager.playbackRequired,
        ) { wantsPlayback, cast, deviceConnect, isInRoom ->
            wantsPlayback || cast.isConnected || deviceConnect.sessionId != null || isInRoom
        }.distinctUntilChanged()
}

/** [local], except while the phone shows another device. Then it is what [select] takes from that playback. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class PresentedFlow<T>(
    private val local: StateFlow<T>,
    private val select: (OtherDevicePlayback) -> T,
) : StateFlow<T> {
    override val value: T get() = present(local.value, OtherDevices.playback.value)

    override val replayCache: List<T> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        // The position only makes the flows that select it emit again.
        combine(local, OtherDevices.playback, OtherDevices.positionMs) { localValue, playback, _ -> present(localValue, playback) }
            .distinctUntilChanged()
            .collect(collector)
        awaitCancellation()
    }

    private fun present(
        localValue: T,
        playback: OtherDevicePlayback?,
    ): T = if (playback == null) localValue else select(playback)
}
