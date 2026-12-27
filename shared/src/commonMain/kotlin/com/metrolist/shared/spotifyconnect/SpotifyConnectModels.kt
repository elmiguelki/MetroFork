package com.metrolist.shared.spotifyconnect

import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.model.SongItem

const val SPOTIFY_SONG_PREFIX = "spotify:"

/** Whether the song has no counterpart on YouTube Music, so it cannot be liked or played here. */
val SongItem.isOnlyOnSpotify: Boolean get() = id.startsWith(SPOTIFY_SONG_PREFIX)

enum class SpotifyConnectStatus {
    OFF,
    CONNECTING,
    CONNECTED,

    /** Spotify no longer accepts the stored session. */
    SIGNED_OUT,

    /** Spotify refuses this device. */
    REFUSED,
}

/** What Metrolist plays, as another Spotify app shows it. */
data class SpotifyConnectPlayback(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val positionMs: Long,
    /** When [positionMs] was read, in milliseconds since the epoch. */
    val timestampMs: Long,
    val isPlaying: Boolean,
)

/** What the Spotify account plays, on any of its devices. */
data class SpotifyConnectCluster(
    val activeDeviceId: String? = null,
    val devices: List<SpotifyConnectDevice> = emptyList(),
    val track: SpotifyConnectTrack? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** When [positionMs] was right, by this device's clock. */
    val receivedAtMs: Long = 0,
    val isShuffling: Boolean = false,
    val repeat: SpotifyConnectRepeat = SpotifyConnectRepeat.OFF,
) {
    val activeDevice: SpotifyConnectDevice? get() = devices.firstOrNull { it.id == activeDeviceId }

    fun positionAt(nowMs: Long): Long {
        val position = positionMs + if (isPlaying) (nowMs - receivedAtMs).coerceAtLeast(0) else 0
        return if (durationMs > 0) position.coerceIn(0, durationMs) else position
    }

    /** The state to expect once the active device has followed [command]. A song change is only known afterwards. */
    fun expectedAfter(
        command: SpotifyConnectCommand,
        nowMs: Long,
    ): SpotifyConnectCluster =
        when (command) {
            SpotifyConnectCommand.Play -> {
                copy(isPlaying = true, positionMs = positionAt(nowMs), receivedAtMs = nowMs)
            }

            SpotifyConnectCommand.Pause -> {
                copy(isPlaying = false, positionMs = positionAt(nowMs), receivedAtMs = nowMs)
            }

            is SpotifyConnectCommand.Seek -> {
                copy(positionMs = command.positionMs, receivedAtMs = nowMs)
            }

            is SpotifyConnectCommand.Shuffle -> {
                copy(isShuffling = command.isEnabled)
            }

            is SpotifyConnectCommand.Repeat -> {
                copy(repeat = command.mode)
            }

            is SpotifyConnectCommand.Volume -> {
                copy(devices = devices.map { if (it.id == activeDeviceId) it.copy(volume = command.level) else it })
            }

            SpotifyConnectCommand.Next, SpotifyConnectCommand.Previous, is SpotifyConnectCommand.TakeOver -> {
                this
            }
        }
}

data class SpotifyConnectDevice(
    val id: String,
    val name: String,
    /** From 0 to 1, or null when the device keeps its volume to itself. */
    val volume: Float? = null,
    val kind: CastDeviceKind? = null,
)

data class SpotifyConnectTrack(
    val id: String,
    val title: String,
    val artist: String,
    val imageUrl: String?,
)

enum class SpotifyConnectRepeat { OFF, ALL, ONE }

/** What a Spotify app asks of Metrolist, or Metrolist of another device. */
sealed interface SpotifyConnectCommand {
    data object Play : SpotifyConnectCommand

    data object Pause : SpotifyConnectCommand

    data object Next : SpotifyConnectCommand

    data object Previous : SpotifyConnectCommand

    data class Seek(
        val positionMs: Long,
    ) : SpotifyConnectCommand

    data class Shuffle(
        val isEnabled: Boolean,
    ) : SpotifyConnectCommand

    data class Repeat(
        val mode: SpotifyConnectRepeat,
    ) : SpotifyConnectCommand

    data class Volume(
        val level: Float,
    ) : SpotifyConnectCommand

    /** Plays [track] on this device, from [positionMs]. */
    data class TakeOver(
        val track: SpotifyConnectTrack,
        val positionMs: Long,
    ) : SpotifyConnectCommand
}
