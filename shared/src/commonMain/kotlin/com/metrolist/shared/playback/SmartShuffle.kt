package com.metrolist.shared.playback

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isNonMusicalVideo
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Smart shuffle needs more than this many songs. */
private const val SMART_SHUFFLE_MINIMUM_SONGS = 15
private const val SONGS_PER_SUGGESTION = 3
private const val SEEDS_PER_ROUND = 3
private const val RANK_DAMPING = 10.0
private const val MUSIC_VIDEO_WEIGHT = 0.5

fun String?.isSmartShuffleQueueSource(): Boolean = this == QUEUE_SOURCE_SMART_SHUFFLE

private fun SongItem.isQueuedByListener(): Boolean =
    !queueSourceTitle.isSmartShuffleQueueSource() && !queueSourceTitle.isRecommendationGeneratedQueueSource()

/** The same for the album version and the music video of a song, which have different IDs. */
internal fun SongItem.versionKey(): Pair<String, String?> =
    title.substringBefore(" (").trim().lowercase() to artists.firstOrNull()?.name?.lowercase()

fun List<SongItem>.isLongEnoughForSmartShuffle(): Boolean = count(SongItem::isQueuedByListener) > SMART_SHUFFLE_MINIMUM_SONGS

fun List<SongItem>.hasUpcomingSmartSuggestions(currentIndex: Int): Boolean =
    drop(currentIndex + 1).any { it.queueSourceTitle.isSmartShuffleQueueSource() }

/** Indices before which the next suggestions go: one after every third of the next [songsAhead] songs of the listener's own. */
fun smartShuffleSlots(
    songs: List<SongItem>,
    currentIndex: Int,
    songsAhead: Int = Int.MAX_VALUE,
): List<Int> {
    if (currentIndex !in songs.indices) return emptyList()
    var run =
        songs
            .subList(0, currentIndex + 1)
            .takeLastWhile(SongItem::isQueuedByListener)
            .size
            // At least one own song plays before the first suggestion, so the track that is already preloaded stays next.
            .coerceAtMost(SONGS_PER_SUGGESTION - 1)
    val slots = mutableListOf<Int>()
    var remaining = songsAhead
    for (index in currentIndex + 1..songs.lastIndex) {
        if (remaining == 0) break
        val song = songs[index]
        if (song.queueSourceTitle.isSmartShuffleQueueSource()) {
            run = 0
            continue
        }
        if (!song.isQueuedByListener()) break
        remaining--
        run++
        if (run >= SONGS_PER_SUGGESTION && songs.getOrNull(index + 1)?.queueSourceTitle.isSmartShuffleQueueSource() != true) {
            slots += index + 1
            run = 0
        }
    }
    return slots
}

/**
 * Finds songs that fit a queue. It asks for the radio of a few songs about to play and prefers the songs that several of those
 * radios agree on, near the top, and that the listener has not played lately.
 */
class SmartShuffleRecommender(
    private val loadRadio: suspend (songId: String) -> List<SongItem>,
) {
    private val scores = mutableMapOf<String, Double>()
    private val candidates = linkedMapOf<String, SongItem>()
    private val seeds = mutableSetOf<String>()
    private val suggested = mutableSetOf<String>()

    suspend fun suggest(
        queue: List<SongItem>,
        currentIndex: Int,
        count: Int,
        isAllowed: (SongItem) -> Boolean,
    ): List<SongItem> {
        val nextSeeds =
            queue
                .drop(currentIndex.coerceAtLeast(0))
                .filter { it.isQueuedByListener() && !it.isLocal && !it.isUploaded && it.id !in seeds }
                .take(count * SONGS_PER_SUGGESTION)
                .shuffled()
                .take(SEEDS_PER_ROUND)
        val radios =
            coroutineScope {
                nextSeeds
                    .map { seed ->
                        async {
                            try {
                                seed.id to loadRadio(seed.id)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll()
            }
        radios.filterNotNull().forEach { (seedId, radio) ->
            seeds += seedId
            radio.distinctBy(SongItem::id).forEachIndexed { rank, song ->
                candidates.getOrPut(song.id) { song }
                scores[song.id] = (scores[song.id] ?: 0.0) + 1.0 / (RANK_DAMPING + rank)
            }
        }
        val queued = queue.filter { it.isQueuedByListener() || it.queueSourceTitle.isSmartShuffleQueueSource() }
        val queuedIds = queued.mapTo(mutableSetOf(), SongItem::id)
        val queuedVersions = queued.mapTo(mutableSetOf(), SongItem::versionKey)
        val ranked =
            candidates.values
                .filter { it.id !in queuedIds && it.versionKey() !in queuedVersions && it.id !in suggested }
                .filter { !it.isNonMusicalVideo && !it.isPodcast && !it.isUnavailable && isAllowed(it) }
                .sortedByDescending { it.score() }
                .distinctBy(SongItem::versionKey)
        // Drawing from a pool twice as large keeps the suggestions different each time.
        val pool = ranked.distinctBy { it.artists.firstOrNull()?.name ?: it.id }.take(count * 2).shuffled()
        return (pool + ranked)
            .distinctBy(SongItem::id)
            .take(count)
            .onEach { suggested += it.id }
            .map { it.copy(queueSourceTitle = QUEUE_SOURCE_SMART_SHUFFLE, queuePlaylistId = null) }
    }

    private fun SongItem.score(): Double =
        scores.getValue(id) * (1.0 - ListeningRecency.of(id)) * (if (isVideoSong) MUSIC_VIDEO_WEIGHT else 1.0)
}
