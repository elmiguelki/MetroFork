package com.metrolist.android.wear

import android.content.Context
import androidx.core.content.edit
import com.metrolist.shared.api.PlaylistSongAlreadyPresentException
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.playlist.addSongToStoredPlaylist
import com.metrolist.shared.playlist.createStoredPlaylist
import com.metrolist.shared.playlist.deleteStoredPlaylist
import com.metrolist.shared.playlist.removeSongFromStoredPlaylist
import com.metrolist.shared.playlist.updateStoredPlaylist
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.wear.WearEdit
import com.metrolist.shared.wear.WearEditOutcome
import com.metrolist.shared.wear.WearEditStatus
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.toSongItem
import com.metrolist.shared.wear.withPlaylistIds
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.IOException

/** Applies edits made on the watch through the same functions as the phone's own UI, so they also reach YouTube Music. */
internal class WearEditApplier(
    context: Context,
    private val database: MusicDatabase,
) {
    private val preferences = context.getSharedPreferences("metrolist_wear_edits", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    suspend fun apply(edits: List<WearEdit>): List<WearEditOutcome> =
        mutex.withLock {
            // A lost reply makes the watch send an edit again; the stored outcome keeps it from being applied twice.
            val history = readHistory()
            val createdIds = mutableMapOf<String, String>()
            var blocked = false
            val outcomes =
                edits.map { edit ->
                    val outcome =
                        history[edit.editId]
                            ?: if (blocked) {
                                WearEditOutcome(
                                    edit.editId,
                                    WearEditStatus.RETRY,
                                )
                            } else {
                                applyOne(edit.withPlaylistIds(createdIds))
                            }
                    if (outcome.status == WearEditStatus.RETRY) blocked = true
                    if (edit is WearEdit.CreatePlaylist) outcome.playlistId?.let { createdIds[edit.playlistId] = it }
                    if (outcome.status != WearEditStatus.RETRY && edit.editId !in history) {
                        history[edit.editId] = outcome
                        writeHistory(history)
                    }
                    outcome
                }
            outcomes
        }

    private suspend fun applyOne(edit: WearEdit): WearEditOutcome {
        val repository = GlobalYouTubeRepository.instance
        val dao = database.dao()
        var playlistId: String? = null
        val result: Result<Unit> =
            when (edit) {
                is WearEdit.CreatePlaylist -> {
                    createStoredPlaylist(database, repository, edit.name).map { id ->
                        playlistId = dao.findPlaylistEntity(id)?.id ?: id
                    }
                }

                is WearEdit.RenamePlaylist -> {
                    val entity = dao.findPlaylistEntity(edit.playlistId)
                    if (entity == null) {
                        Result.failure(NoSuchElementException())
                    } else {
                        updateStoredPlaylist(
                            database = database,
                            repository = repository,
                            id = entity.id,
                            currentName = entity.name,
                            currentDescription = entity.description,
                            name = edit.name,
                            description = entity.description.orEmpty(),
                        )
                    }
                }

                is WearEdit.DeletePlaylist -> {
                    deleteStoredPlaylist(database, repository, edit.playlistId).recoverIf<NoSuchElementException>()
                }

                is WearEdit.AddSong -> {
                    addSongToStoredPlaylist(database, repository, edit.playlistId, edit.song.toSongItem())
                        .recoverIf<PlaylistSongAlreadyPresentException>()
                }

                is WearEdit.RemoveSong -> {
                    if (edit.playlistId == WearProtocol.LIKED_PLAYLIST_ID) {
                        SongLikeState.removeLike(edit.song.id)
                        Result.success(Unit)
                    } else {
                        removeSongFromStoredPlaylist(database, repository, edit.playlistId, edit.song.toSongItem())
                    }
                }

                is WearEdit.SetLiked -> {
                    if (edit.liked) SongLikeState.addLike(edit.song.toSongItem()) else SongLikeState.removeLike(edit.song.id)
                    Result.success(Unit)
                }
            }
        val error = result.exceptionOrNull() ?: return WearEditOutcome(edit.editId, WearEditStatus.APPLIED, playlistId)
        val offline = !PlaybackNetworkStateStore.current.connected || generateSequence(error) { it.cause }.any { it is IOException }
        Timber.tag(TAG).w(error, "Watch edit failed type=%s retry=%b", edit::class.simpleName, offline)
        return WearEditOutcome(edit.editId, if (offline) WearEditStatus.RETRY else WearEditStatus.REJECTED)
    }

    private inline fun <reified E : Throwable> Result<Unit>.recoverIf(): Result<Unit> =
        if (exceptionOrNull() is E) Result.success(Unit) else this

    private fun readHistory(): LinkedHashMap<String, WearEditOutcome> {
        val stored = preferences.getString(KEY_OUTCOMES, null) ?: return LinkedHashMap()
        return runCatching { WearProtocol.json.decodeFromString<List<WearEditOutcome>>(stored) }
            .getOrDefault(emptyList())
            .associateByTo(LinkedHashMap()) { it.editId }
    }

    private fun writeHistory(history: Map<String, WearEditOutcome>) {
        val recent = history.values.toList().takeLast(MAX_OUTCOMES)
        preferences.edit(commit = true) { putString(KEY_OUTCOMES, WearProtocol.json.encodeToString(recent)) }
    }

    private companion object {
        const val TAG = "WearEditApplier"
        const val KEY_OUTCOMES = "outcomes"
        const val MAX_OUTCOMES = 500
    }
}
