package com.metrolist.wear.data

import android.content.Context
import com.metrolist.shared.wear.WearSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class OfflineSong(
    val song: WearSong,
    val fileName: String,
    val bytes: Long,
)

@Serializable
data class OfflineState(
    val playlistIds: Set<String> = emptySet(),
    val songs: Map<String, OfflineSong> = emptyMap(),
)

data class DownloadProgress(
    val songId: String,
    val fraction: Float?,
)

/** Playlists kept on the watch and the audio files that belong to them. */
class OfflineStore(
    context: Context,
    private val library: LibraryStore,
    private val scope: CoroutineScope,
) {
    val directory = File(context.filesDir, "downloads").apply { mkdirs() }
    private val file = JsonFile(File(context.filesDir, "offline.json"), OfflineState.serializer()) { OfflineState() }
    private val mutableState = MutableStateFlow(readExisting())
    val state: StateFlow<OfflineState> = mutableState
    val progress = MutableStateFlow<DownloadProgress?>(null)
    val failedSongIds = MutableStateFlow<Set<String>>(emptySet())

    /** Removes files whose playlist is gone and calls [onMissing] when the kept playlists gain songs that are not stored. */
    fun observe(onMissing: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            var previous = emptySet<String>()
            combine(library.view, mutableState) { view, offline -> wanted(view, offline.playlistIds) to offline.songs.keys }
                .distinctUntilChanged()
                .collect { (wanted, stored) ->
                    // Before the first sync there is no library, which says nothing about what the user wants to keep.
                    if (library.view.value.isSynced) removeFiles(stored - wanted)
                    if ((wanted - stored - previous).isNotEmpty()) onMissing()
                    previous = wanted
                }
        }
    }

    fun keepPlaylist(id: String) {
        failedSongIds.value = emptySet()
        update { it.copy(playlistIds = it.playlistIds + id) }
    }

    fun removePlaylist(id: String) = update { it.copy(playlistIds = it.playlistIds - id) }

    fun renamePlaylistIds(ids: Map<String, String>) {
        if (ids.isNotEmpty()) update { state -> state.copy(playlistIds = state.playlistIds.mapTo(mutableSetOf()) { ids[it] ?: it }) }
    }

    fun nextMissing(): WearSong? {
        val view = library.view.value
        val offline = mutableState.value
        return wanted(view, offline.playlistIds)
            .firstOrNull { it !in offline.songs && it !in failedSongIds.value }
            ?.let(view::song)
    }

    fun fileFor(songId: String): File? =
        mutableState.value.songs[songId]
            ?.let { File(directory, it.fileName) }
            ?.takeIf(File::isFile)

    /** Moves a finished file into place, unless the user stopped keeping the song while it was being fetched. */
    fun store(
        song: WearSong,
        source: File,
    ) {
        if (song.id !in wanted(library.view.value, mutableState.value.playlistIds)) {
            source.delete()
            return
        }
        val target = File(directory, song.id.replace(UNSAFE_CHARACTER, "_"))
        check(source.renameTo(target)) { "Could not store the downloaded song" }
        update { it.copy(songs = it.songs + (song.id to OfflineSong(song, target.name, target.length()))) }
    }

    fun markFailed(songId: String) = failedSongIds.update { it + songId }

    fun retryFailed() {
        failedSongIds.value = emptySet()
    }

    private fun wanted(
        view: LibraryView,
        playlistIds: Set<String>,
    ): Set<String> = playlistIds.mapNotNull(view::playlist).flatMapTo(LinkedHashSet()) { it.songIds }

    private fun removeFiles(songIds: Set<String>) {
        if (songIds.isEmpty()) return
        val removed = songIds.mapNotNull { mutableState.value.songs[it] }
        update { it.copy(songs = it.songs - songIds) }
        removed.forEach { File(directory, it.fileName).delete() }
    }

    private fun readExisting(): OfflineState {
        val stored = file.read()
        val songs = stored.songs.filterValues { File(directory, it.fileName).length() == it.bytes }
        val known = songs.values.mapTo(mutableSetOf()) { it.fileName }
        directory
            .listFiles()
            .orEmpty()
            .filterNot { it.name in known }
            .forEach(File::delete)
        return stored.copy(songs = songs)
    }

    @Synchronized
    private fun update(transform: (OfflineState) -> OfflineState) {
        val next = transform(mutableState.value)
        if (next == mutableState.value) return
        file.write(next)
        mutableState.value = next
    }

    private companion object {
        val UNSAFE_CHARACTER = Regex("[^A-Za-z0-9._-]")
    }
}
