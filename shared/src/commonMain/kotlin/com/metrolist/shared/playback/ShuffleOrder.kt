package com.metrolist.shared.playback

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import kotlin.concurrent.Volatile
import kotlin.math.pow
import kotlin.time.Clock

/** When each song was last played, kept in memory because the queue shuffles synchronously. */
object ListeningRecency {
    @Volatile
    private var lastPlayedAt: Map<String, Long> = emptyMap()

    fun publish(values: Map<String, Long>) {
        lastPlayedAt = values
    }

    /** 1 for a song that just played, halving every [HALF_LIFE_MS], 0 for one that never played. */
    fun of(
        songId: String,
        nowMs: Long = Clock.System.now().toEpochMilliseconds(),
    ): Double {
        val playedAt = lastPlayedAt[songId] ?: return 0.0
        return 0.5.pow((nowMs - playedAt).coerceAtLeast(0L) / HALF_LIFE_MS)
    }

    val isEmpty: Boolean get() = lastPlayedAt.isEmpty()

    private const val HALF_LIFE_MS = 3.0 * 24 * 60 * 60 * 1_000
}

/** Like [spreadShuffled], and recently played songs tend to come up later. */
internal fun <T> List<T>.shuffledForListening(
    after: SongItem? = null,
    song: (T) -> SongItem,
): List<T> {
    if (ListeningRecency.isEmpty || !Settings.shared.fewerShuffleRepeats) return spreadShuffled(after, song = song)
    val now = Clock.System.now().toEpochMilliseconds()
    val recency = associate { song(it).id to ListeningRecency.of(song(it).id, now) }
    return freshestShuffle(
        draw = { spreadShuffled(after, song = song) },
        attempts = (MAX_SPREAD_SONGS / size.coerceAtLeast(1)).coerceIn(MIN_CANDIDATE_ORDERS, CANDIDATE_ORDERS),
    ) { recency.getValue(song(it).id) }
}

/**
 * Draws several random orders and returns the freshest one.
 * An order loses points for every recently played song, and more the earlier that song comes up. Every order stays possible,
 * unlike sorting by recency, which would play the same sequence each time.
 */
internal fun <T> List<T>.freshestShuffle(
    draw: () -> List<T>,
    attempts: Int,
    recency: (T) -> Double,
): List<T> {
    if (all { recency(it) == 0.0 }) return draw()
    var best = emptyList<T>()
    var lowestPenalty = Double.MAX_VALUE
    repeat(attempts) {
        val order = draw()
        var penalty = 0.0
        order.forEachIndexed { position, item -> penalty += recency(item) * (1.0 - position.toDouble() / order.size) }
        if (penalty < lowestPenalty) {
            lowestPenalty = penalty
            best = order
        }
    }
    return best
}

private const val CANDIDATE_ORDERS = 50
private const val MIN_CANDIDATE_ORDERS = 5

/** The queue shuffles on the main thread, so long queues get fewer orders to choose from. */
private const val MAX_SPREAD_SONGS = 20_000
