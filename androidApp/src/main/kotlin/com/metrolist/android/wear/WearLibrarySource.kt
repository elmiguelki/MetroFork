package com.metrolist.android.wear

import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.Playlist
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.db.loadAndCachePlaylist
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.liked_songs
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.wear.WearLibrary
import com.metrolist.shared.wear.WearPlaylist
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.toWearSong
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import timber.log.Timber
import java.security.MessageDigest

internal data class WearLibrarySnapshot(
    val revision: String,
    val library: WearLibrary,
)

/** Builds the copy of the library that the watch keeps. */
internal class WearLibrarySource(
    private val database: MusicDatabase,
) {
    private val loadMutex = Mutex()
    private val attemptedPlaylists = mutableSetOf<String>()

    /** Emits after playlists, their songs or likes change. Editing a playlist's songs updates its stored row. */
    val changes: Flow<Unit> = combine(database.dao().allPlaylists(), SongLikeState.likedSongsFlow) { _, _ -> }

    suspend fun snapshot(): WearLibrarySnapshot {
        val songs = LinkedHashMap<String, WearSong>()

        fun List<SongItem>.register(): List<String> =
            filterNot { it.isLocal || it.isUnavailable || it.id.isBlank() }
                .distinctBy { it.id }
                .map { song ->
                    songs.getOrPut(song.id) { song.toWearSong() }
                    song.id
                }

        val liked = SongLikeState.likedSongsForDisplay
        val likedPlaylist =
            WearPlaylist(
                id = WearProtocol.LIKED_PLAYLIST_ID,
                name = getString(Res.string.liked_songs),
                thumbnail = liked.firstNotNullOfOrNull { song -> song.thumbnail?.takeIf { it.startsWith("https://") } },
                songIds = liked.register(),
            )
        val playlists =
            storedPlaylists().map { playlist ->
                val items =
                    database
                        .dao()
                        .playlistSongs(playlist.id)
                        .first()
                        .map { it.toSongItem() }
                val ids = items.register()
                WearPlaylist(
                    id = playlist.id,
                    name = playlist.title,
                    thumbnail =
                        playlist.thumbnailUrl?.takeIf { it.startsWith("https://") } ?: ids.firstOrNull()?.let { songs[it]?.thumbnail },
                    isEditable = playlist.playlist.isEditable,
                    songIds = ids,
                    isComplete = !playlist.needsSongs(items.size),
                )
            }
        val library = WearLibrary(songs.values.toList(), listOf(likedPlaylist) + playlists)
        return WearLibrarySnapshot(library.revision(), library)
    }

    /** Fetches songs of remote playlists that were never opened on this phone. Each one is tried once per process. */
    suspend fun loadMissingPlaylists() =
        loadMutex.withLock {
            if (!PlaybackNetworkStateStore.current.connected) return@withLock
            for (playlist in storedPlaylists()) {
                val stored =
                    database
                        .dao()
                        .playlistSongs(playlist.id)
                        .first()
                        .size
                if (!playlist.needsSongs(stored) || !attemptedPlaylists.add(playlist.id)) continue
                try {
                    database.loadAndCachePlaylist(GlobalYouTubeRepository.instance, playlist.id)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Could not load a playlist for the watch")
                }
            }
        }

    private suspend fun storedPlaylists(): List<Playlist> =
        database
            .dao()
            .libraryPlaylistsWithCounts()
            .filterNot { it.playlist.browseId?.removePrefix("VL") == WearProtocol.LIKED_PLAYLIST_ID }
            .distinctBy { it.playlist.browseId?.removePrefix("VL") ?: it.id }
            .sortedByDescending { it.playlist.lastUpdateTime }

    private fun Playlist.needsSongs(stored: Int): Boolean = playlist.browseId != null && !playlist.isLocal && stored == 0 && songCount > 0

    private fun WearLibrary.revision(): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(WearProtocol.json.encodeToString(this).encodeToByteArray())
            .take(16)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "WearLibrarySource"
    }
}
