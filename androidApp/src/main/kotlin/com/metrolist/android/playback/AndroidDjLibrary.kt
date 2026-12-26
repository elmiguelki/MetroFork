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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val RECENT_TASTE = 180.days
private val RADIO_TIMEOUT = 8.seconds
private val RADIO_PAUSE = 1.minutes
private const val RECENT_LIKES = 100
private const val KNOWN_SONGS = 500

/** The listening history and likes on this device, and YouTube Music's radios. */
internal class AndroidDjLibrary(
    private val dao: DatabaseDao,
) : DjLibrary {
    /** While YouTube Music is slow, the DJ uses the themes that need no radio instead of waiting for every one. */
    @Volatile
    private var radioRetry: TimeMark? = null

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
            if (radioRetry?.hasNotPassedNow() == true) throw IOException("Radio did not answer a moment ago")
            val repository = GlobalYouTubeRepository.instance
            val page =
                withTimeoutOrNull(RADIO_TIMEOUT) {
                    if (chip == null) {
                        repository.startRadioQueue(songId, playlistId = "RDAMVM$songId")
                    } else {
                        repository.startRadioQueue(songId, chip.playlistId, chip.params)
                    }
                }
            if (page == null) {
                radioRetry = TimeSource.Monotonic.markNow() + RADIO_PAUSE
                throw IOException("Radio did not answer in time")
            }
            page
        }

    override suspend fun tempos(songIds: List<String>): Map<String, SongTempo> =
        withContext(Dispatchers.IO) { dao.songTempos(songIds).first().associateBy(SongTempo::songId) }

    private suspend fun liked(): List<Song> = dao.likedSongs(SongSortType.CREATE_DATE, descending = true).first()

    private suspend fun load(songs: suspend () -> List<Song>): List<SongItem> =
        withContext(Dispatchers.IO) { songs().map(Song::toSongItem).distinctBy(SongItem::id) }
}
