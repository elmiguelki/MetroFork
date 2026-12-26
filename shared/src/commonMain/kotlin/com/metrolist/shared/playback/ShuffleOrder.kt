package com.metrolist.shared.playback

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import kotlin.concurrent.Volatile
import kotlin.math.pow
import kotlin.random.Random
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

internal fun <T> List<T>.shuffledForListening(song: (T) -> SongItem): List<T> {
    if (ListeningRecency.isEmpty || !Settings.shared.fewerShuffleRepeats) return shuffled()
    val now = Clock.System.now().toEpochMilliseconds()
    return freshestShuffle(DoubleArray(size) { ListeningRecency.of(song(this[it]).id, now) }).map(::get)
}

/**
 * Draws several random orders and returns the freshest one as indices into [recency].
 * An order loses points for every recently played song, and more the earlier that song comes up. Every order stays possible,
 * unlike sorting by recency, which would play the same sequence each time.
 */
internal fun freshestShuffle(
    recency: DoubleArray,
    random: Random = Random.Default,
): List<Int> {
    val order = recency.indices.toMutableList()
    if (recency.all { it == 0.0 }) return order.apply { shuffle(random) }
    var best = emptyList<Int>()
    var lowestPenalty = Double.MAX_VALUE
    repeat(CANDIDATE_ORDERS) {
        order.shuffle(random)
        var penalty = 0.0
        order.forEachIndexed { position, index -> penalty += recency[index] * (1.0 - position.toDouble() / order.size) }
        if (penalty < lowestPenalty) {
            lowestPenalty = penalty
            best = order.toList()
        }
    }
    return best
}

private const val CANDIDATE_ORDERS = 50
