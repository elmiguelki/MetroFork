package com.metrolist.wear.data

import android.content.Context
import com.metrolist.shared.wear.WearEdit
import com.metrolist.shared.wear.WearEditStatus
import com.metrolist.shared.wear.WearLibrary
import com.metrolist.shared.wear.WearPlaylist
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.WearSyncResponse
import com.metrolist.shared.wear.withEdits
import com.metrolist.shared.wear.withPlaylistIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class StoredLibrary(
    val revision: String? = null,
    val library: WearLibrary = WearLibrary(),
    /** Edits made on the watch that the phone has not confirmed yet. */
    val edits: List<WearEdit> = emptyList(),
)

/** The library as shown on the watch: the last copy from the phone plus edits that still have to reach it. */
class LibraryView(
    stored: StoredLibrary,
) {
    private val library = stored.library.withEdits(stored.edits)
    val isSynced = stored.revision != null
    val pendingEdits = stored.edits.size
    val playlists: List<WearPlaylist> = library.playlists
    private val songsById = library.songs.associateBy { it.id }

    fun playlist(id: String): WearPlaylist? = playlists.firstOrNull { it.id == id }

    fun songs(playlist: WearPlaylist): List<WearSong> = playlist.songIds.mapNotNull(songsById::get)

    fun song(id: String): WearSong? = songsById[id]

    fun isLiked(songId: String): Boolean = playlist(WearProtocol.LIKED_PLAYLIST_ID)?.songIds?.contains(songId) == true
}

class LibraryStore(
    context: Context,
    scope: CoroutineScope,
) {
    private val file = JsonFile(File(context.filesDir, "library.json"), StoredLibrary.serializer()) { StoredLibrary() }
    private val mutableState = MutableStateFlow(file.read())
    private val storedIds = ConcurrentHashMap<String, String>()
    val state: StateFlow<StoredLibrary> = mutableState
    val view: StateFlow<LibraryView> =
        mutableState
            .map(::LibraryView)
            .stateIn(scope, SharingStarted.Eagerly, LibraryView(mutableState.value))

    fun createPlaylist(name: String): String {
        val id = WearProtocol.PENDING_PLAYLIST_PREFIX + UUID.randomUUID()
        add(WearEdit.CreatePlaylist(newId(), id, name))
        return id
    }

    fun renamePlaylist(
        playlistId: String,
        name: String,
    ) = add(WearEdit.RenamePlaylist(newId(), playlistId, name))

    fun deletePlaylist(playlistId: String) = add(WearEdit.DeletePlaylist(newId(), playlistId))

    fun addSong(
        playlistId: String,
        song: WearSong,
    ) = add(WearEdit.AddSong(newId(), playlistId, song))

    fun removeSong(
        playlistId: String,
        song: WearSong,
    ) = add(WearEdit.RemoveSong(newId(), playlistId, song))

    fun setLiked(
        song: WearSong,
        liked: Boolean,
    ) = add(WearEdit.SetLiked(newId(), song, liked))

    /** The ID that a playlist created on the watch goes by now. */
    fun currentPlaylistId(id: String): String = storedIds[id] ?: id

    /** Stores the phone's answer and returns the new IDs of playlists created on the watch. */
    @Synchronized
    fun apply(response: WearSyncResponse): Map<String, String> {
        val current = mutableState.value
        val finished =
            response.outcomes.filter { it.status != WearEditStatus.RETRY }.associateBy { it.editId }
        val createdIds =
            current.edits
                .filterIsInstance<WearEdit.CreatePlaylist>()
                .mapNotNull { edit -> finished[edit.editId]?.playlistId?.let { edit.playlistId to it } }
                .toMap()
        storedIds.putAll(createdIds)
        save(
            current.copy(
                revision = response.revision,
                library = response.library ?: current.library,
                edits = current.edits.filterNot { it.editId in finished }.map { it.withPlaylistIds(createdIds) },
            ),
        )
        return createdIds
    }

    @Synchronized
    private fun add(edit: WearEdit) = save(mutableState.value.let { it.copy(edits = it.edits + edit) })

    private fun save(value: StoredLibrary) {
        file.write(value)
        mutableState.value = value
    }

    private fun newId(): String = UUID.randomUUID().toString()
}
