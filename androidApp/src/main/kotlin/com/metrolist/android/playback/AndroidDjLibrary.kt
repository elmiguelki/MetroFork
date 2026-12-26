package com.metrolist.android.playback

import com.metrolist.shared.constants.SongSortType
import com.metrolist.shared.db.daos.DatabaseDao
import com.metrolist.shared.db.entities.Song
import com.metrolist.shared.db.entities.SongTempo
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RadioQueuePage
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.DjLibrary
import com.metrolist.shared.state.GlobalYouTubeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.days

private val RECENT_TASTE = 180.days
private const val RECENT_LIKES = 100
private const val KNOWN_SONGS = 500

/** The listening history and likes on this device, and YouTube Music's radios. */
internal class AndroidDjLibrary(
    private val dao: DatabaseDao,
) : DjLibrary {
    override suspend fun favorites(): List<SongItem> =
        load {
            val since = System.currentTimeMillis() - RECENT_TASTE.inWholeMilliseconds
            dao.mostPlayedSongs(since).first() + liked().take(RECENT_LIKES)
        }

    override suspend fun forgotten(): List<SongItem> = load { dao.forgottenFavorites().first() }

    override suspend fun known(): List<SongItem> = load { dao.mostPlayedSongs(0L, limit = KNOWN_SONGS).first() + liked() }

    override suspend fun radio(
        songId: String,
        chip: RadioQueueChip?,
    ): RadioQueuePage =
        withContext(Dispatchers.IO) {
            val repository = GlobalYouTubeRepository.instance
            if (chip == null) {
                repository.startRadioQueue(songId, playlistId = "RDAMVM$songId")
            } else {
                repository.startRadioQueue(songId, chip.playlistId, chip.params)
            }
        }

    override suspend fun tempos(songIds: List<String>): Map<String, SongTempo> =
        withContext(Dispatchers.IO) { dao.songTempos(songIds).first().associateBy(SongTempo::songId) }

    private suspend fun liked(): List<Song> = dao.likedSongs(SongSortType.CREATE_DATE, descending = true).first()

    private suspend fun load(songs: suspend () -> List<Song>): List<SongItem> =
        withContext(Dispatchers.IO) { songs().map(Song::toSongItem).distinctBy(SongItem::id) }
}
