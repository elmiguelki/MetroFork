package com.metrolist.shared.wear

import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.DjBlockInfo
import com.metrolist.shared.playback.DjTheme
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Messages between the phone and its watch. The phone owns the library; the watch keeps a copy, queues its edits and
 * sends them with the next sync. Every operation opens one channel named [CHANNEL_PREFIX] plus the operation.
 */
object WearProtocol {
    const val VERSION = 1
    const val PHONE_CAPABILITY = "metrolist_phone"
    const val WATCH_CAPABILITY = "metrolist_watch"

    /** Watch apps that answer [APP_VERSION_PATH]. Older ones only have [WATCH_CAPABILITY]. */
    const val WATCH_VERSION_CAPABILITY = "metrolist_watch_version"
    const val CHANNEL_PREFIX = "/metrolist/v1/"
    const val LIBRARY_CHANGED_PATH = "/metrolist/library-changed"
    const val REVISION_KEY = "revision"
    const val NOW_PLAYING_PATH = "/metrolist/now-playing"
    const val SONG_KEY = "song"
    const val PLAYING_KEY = "playing"

    /** A message from the phone with the [WearRemoteCommand.PlayQueue] that the watch should play. */
    const val PLAY_PATH = "/metrolist/play"

    /** A message from the watch before it opens [OP_REMOTE], which keeps the phone app awake for as long as that is open. */
    const val REMOTE_OPEN_PATH = "/metrolist/remote-open"

    /** A request from the phone. The watch answers with the name of its version. */
    const val APP_VERSION_PATH = "/metrolist/app-version"

    /** The host of the link that opens the player on the watch. Its scheme is the app's package name. */
    const val PLAYER_LINK_HOST = "player"
    const val OP_SYNC = "sync"
    const val OP_SONG = "song"
    const val OP_REMOTE = "remote"
    const val OP_PLAYER = "player"
    const val LIKED_PLAYLIST_ID = "LM"

    /** The watch itself, among the [WearDevice]s. */
    const val WATCH_DEVICE_ID = "wear"

    /** Marks a playlist created on the watch until the phone reports its stored ID. */
    const val PENDING_PLAYLIST_PREFIX = "watch:"

    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            // The other app may be newer and know more devices.
            coerceInputValues = true
        }
}

@Serializable
data class WearSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val thumbnail: String? = null,
    val durationSeconds: Long? = null,
    val isExplicit: Boolean = false,
    val musicVideoType: String? = null,
)

@Serializable
data class WearPlaylist(
    val id: String,
    val name: String,
    val thumbnail: String? = null,
    val isEditable: Boolean = false,
    val songIds: List<String> = emptyList(),
    /** False while the phone still has to load the playlist's songs from YouTube Music. */
    val isComplete: Boolean = true,
)

@Serializable
data class WearLibrary(
    val songs: List<WearSong> = emptyList(),
    val playlists: List<WearPlaylist> = emptyList(),
)

@Serializable
sealed interface WearEdit {
    val editId: String

    @Serializable
    @SerialName("create_playlist")
    data class CreatePlaylist(
        override val editId: String,
        val playlistId: String,
        val name: String,
    ) : WearEdit

    @Serializable
    @SerialName("rename_playlist")
    data class RenamePlaylist(
        override val editId: String,
        val playlistId: String,
        val name: String,
    ) : WearEdit

    @Serializable
    @SerialName("delete_playlist")
    data class DeletePlaylist(
        override val editId: String,
        val playlistId: String,
    ) : WearEdit

    @Serializable
    @SerialName("add_song")
    data class AddSong(
        override val editId: String,
        val playlistId: String,
        val song: WearSong,
    ) : WearEdit

    @Serializable
    @SerialName("remove_song")
    data class RemoveSong(
        override val editId: String,
        val playlistId: String,
        val song: WearSong,
    ) : WearEdit

    @Serializable
    @SerialName("set_liked")
    data class SetLiked(
        override val editId: String,
        val song: WearSong,
        val liked: Boolean,
    ) : WearEdit
}

@Serializable
data class WearSyncRequest(
    val version: Int = WearProtocol.VERSION,
    val knownRevision: String? = null,
    val edits: List<WearEdit> = emptyList(),
)

@Serializable
enum class WearEditStatus { APPLIED, REJECTED, RETRY }

@Serializable
data class WearEditOutcome(
    val editId: String,
    val status: WearEditStatus,
    /** The stored ID of a playlist created by this edit. */
    val playlistId: String? = null,
)

@Serializable
data class WearSyncResponse(
    val version: Int = WearProtocol.VERSION,
    val revision: String,
    /** Null when the watch already holds [revision]. */
    val library: WearLibrary? = null,
    val outcomes: List<WearEditOutcome> = emptyList(),
)

@Serializable
data class WearSongRequest(
    val song: WearSong,
)

/** Followed by [length] raw bytes unless [available] is false. */
@Serializable
data class WearSongResponse(
    val available: Boolean,
    val mimeType: String? = null,
    val length: Long = 0L,
)

@Serializable
data class WearRemoteState(
    val song: WearSong? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isShuffled: Boolean = false,
    val isSmartShuffled: Boolean = false,
    val repeatMode: Int = 0,
    val isLiked: Boolean = false,
    val volume: Float = 0f,
    val dj: WearDjState = WearDjState(),
    /** The other device that plays the song, or null when the phone plays it itself. */
    val deviceName: String? = null,
    /** The current song and what follows it. Null when it did not change, or when the watch did not ask for it. */
    val queue: List<WearQueueEntry>? = null,
    /** Where the music can play, without the watch. Sent like [queue]. */
    val devices: List<WearDevice>? = null,
    /** How many commands of this channel the phone has run. */
    val completedCommands: Int = 0,
)

@Serializable
data class WearDevice(
    val id: String,
    val name: String,
    val protocol: CastProtocol? = null,
    val kind: CastDeviceKind? = null,
    val isActive: Boolean = false,
)

/** What the watch plays by itself. The position is the one at the time of sending. */
@Serializable
data class WearPlayerState(
    val deviceName: String = "",
    val song: WearSong? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isShuffled: Boolean = false,
    val isSmartShuffled: Boolean = false,
    val repeatMode: Int = 0,
    val volume: Float = 0f,
)

@Serializable
data class WearQueueEntry(
    val key: Long,
    val song: WearSong,
    val isSuggestion: Boolean = false,
)

@Serializable
enum class WearDjStatus { READY, WORKING, NOT_READY, NOTHING_FOUND }

@Serializable
data class WearDjState(
    /** The name of the [DjTheme] that plays, or null when the queue is not a DJ session. */
    val theme: String? = null,
    val label: String? = null,
    val status: WearDjStatus = WearDjStatus.READY,
) {
    val block: DjBlockInfo?
        get() = DjTheme.entries.firstOrNull { it.name == theme }?.let { DjBlockInfo(it, label) }
}

@Serializable
sealed interface WearRemoteCommand {
    /** Unlike [TogglePlay], this is safe to send while the shown state is out of date. */
    @Serializable
    @SerialName("set_playing")
    data class SetPlaying(
        val isPlaying: Boolean,
    ) : WearRemoteCommand

    @Serializable
    @SerialName("seek")
    data class SeekTo(
        val positionMs: Long,
    ) : WearRemoteCommand

    /** Asks the watch to continue its queue on the phone. */
    @Serializable
    @SerialName("move_to_phone")
    data object MoveToPhone : WearRemoteCommand

    @Serializable
    @SerialName("toggle")
    data object TogglePlay : WearRemoteCommand

    @Serializable
    @SerialName("next")
    data object Next : WearRemoteCommand

    @Serializable
    @SerialName("previous")
    data object Previous : WearRemoteCommand

    @Serializable
    @SerialName("shuffle")
    data object ToggleShuffle : WearRemoteCommand

    @Serializable
    @SerialName("repeat")
    data object CycleRepeat : WearRemoteCommand

    @Serializable
    @SerialName("like")
    data object ToggleLike : WearRemoteCommand

    @Serializable
    @SerialName("volume")
    data class SetVolume(
        val volume: Float,
    ) : WearRemoteCommand

    @Serializable
    @SerialName("dj_start")
    data object StartDj : WearRemoteCommand

    @Serializable
    @SerialName("dj_change")
    data object ChangeDjTheme : WearRemoteCommand

    @Serializable
    @SerialName("dj_stop")
    data object StopDj : WearRemoteCommand

    @Serializable
    @SerialName("dj_ask")
    data class AskDj(
        val request: String,
    ) : WearRemoteCommand

    @Serializable
    @SerialName("play")
    data class PlayQueue(
        val songs: List<WearSong>,
        val startIndex: Int = 0,
        val title: String? = null,
        val positionMs: Long = 0L,
    ) : WearRemoteCommand

    @Serializable
    @SerialName("add")
    data class AddToQueue(
        val song: WearSong,
        val playNext: Boolean = false,
    ) : WearRemoteCommand

    /** Adds the queue to the states of this channel. */
    @Serializable
    @SerialName("show_queue")
    data object ShowQueue : WearRemoteCommand

    /** Adds the devices to the states of this channel. */
    @Serializable
    @SerialName("show_devices")
    data object ShowDevices : WearRemoteCommand

    /** Continues the music on another device. */
    @Serializable
    @SerialName("play_on")
    data class PlayOn(
        val deviceId: String,
    ) : WearRemoteCommand

    @Serializable
    @SerialName("skip_to")
    data class SkipTo(
        val key: Long,
    ) : WearRemoteCommand
}

fun SongItem.toWearSong(): WearSong =
    WearSong(
        id = id,
        title = title,
        artist = artists.joinToString(", ") { it.name },
        album = album?.name,
        thumbnail = thumbnail?.takeIf { it.startsWith("https://") },
        durationSeconds = duration,
        isExplicit = isExplicit,
        musicVideoType = musicVideoType,
    )

fun WearSong.toSongItem(): SongItem =
    SongItem(
        id = id,
        title = title,
        thumbnail = thumbnail,
        artists = listOf(ArtistTiny(id = null, name = artist)).filter { it.name.isNotBlank() },
        album = album?.let { AlbumTiny(id = null, name = it) },
        duration = durationSeconds,
        isExplicit = isExplicit,
        musicVideoType = musicVideoType,
    )

/** The library as it will look once the phone applies [edits], so the watch shows its own changes at once. */
fun WearLibrary.withEdits(edits: List<WearEdit>): WearLibrary = edits.fold(this) { library, edit -> library.withEdit(edit) }

private fun WearLibrary.withEdit(edit: WearEdit): WearLibrary =
    when (edit) {
        is WearEdit.CreatePlaylist -> {
            if (playlists.any { it.id == edit.playlistId }) {
                this
            } else {
                copy(playlists = listOf(WearPlaylist(edit.playlistId, edit.name, isEditable = true)) + playlists)
            }
        }

        is WearEdit.RenamePlaylist -> {
            updatePlaylist(edit.playlistId) { it.copy(name = edit.name) }
        }

        is WearEdit.DeletePlaylist -> {
            copy(playlists = playlists.filterNot { it.id == edit.playlistId })
        }

        is WearEdit.AddSong -> {
            withSong(edit.song).updatePlaylist(edit.playlistId) {
                if (edit.song.id in it.songIds) it else it.copy(songIds = it.songIds + edit.song.id)
            }
        }

        is WearEdit.RemoveSong -> {
            updatePlaylist(edit.playlistId) { it.copy(songIds = it.songIds - setOf(edit.song.id)) }
        }

        is WearEdit.SetLiked -> {
            withSong(edit.song).updatePlaylist(WearProtocol.LIKED_PLAYLIST_ID) {
                val others = it.songIds - setOf(edit.song.id)
                it.copy(songIds = if (edit.liked) listOf(edit.song.id) + others else others)
            }
        }
    }

private fun WearLibrary.withSong(song: WearSong): WearLibrary = if (songs.any { it.id == song.id }) this else copy(songs = songs + song)

private fun WearLibrary.updatePlaylist(
    id: String,
    transform: (WearPlaylist) -> WearPlaylist,
): WearLibrary = copy(playlists = playlists.map { if (it.id == id) transform(it) else it })

/** Points edits queued for a playlist created on the watch at the ID the phone stored it under. */
fun WearEdit.withPlaylistIds(ids: Map<String, String>): WearEdit =
    when (this) {
        is WearEdit.CreatePlaylist, is WearEdit.SetLiked -> this
        is WearEdit.RenamePlaylist -> ids[playlistId]?.let { copy(playlistId = it) } ?: this
        is WearEdit.DeletePlaylist -> ids[playlistId]?.let { copy(playlistId = it) } ?: this
        is WearEdit.AddSong -> ids[playlistId]?.let { copy(playlistId = it) } ?: this
        is WearEdit.RemoveSong -> ids[playlistId]?.let { copy(playlistId = it) } ?: this
    }
