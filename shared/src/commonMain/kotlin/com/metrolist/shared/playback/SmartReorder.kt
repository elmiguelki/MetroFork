package com.metrolist.shared.playback

import com.metrolist.shared.db.entities.SongTempo
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.ui.components.camelotKey
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/** Beat-matching one song at half or double time works, but the same tempo sounds better. */
private const val DOUBLE_TIME_COST = 0.4
private const val UNMATCHED_TEMPO_COST = 2.0
private const val UNKNOWN_KEY_COST = 0.4
private const val CLASHING_KEY_COST = 0.8
private const val MAX_MOVED_SONGS = 3
private const val MAX_FULL_SEARCH_SIZE = 1_000

private class BlendPoint(
    tempo: SongTempo,
    bpm: Double,
) {
    val octave = ln(bpm) / ln(2.0)
    private val camelot = camelotKey(tempo.keyName)
    val keyNumber = camelot?.dropLast(1)?.toInt()
    val isMinor = camelot?.last() == 'A'
}

/** Songs that stay next to each other because the listener edited the transitions between them. */
private class Block(
    val songs: List<Int>,
    val first: BlendPoint,
    val last: BlendPoint,
)

private fun blendCost(
    from: BlendPoint,
    to: BlendPoint,
): Double {
    val octaves = abs(from.octave - to.octave)
    val isDoubleTime = abs(octaves - 1.0) < octaves
    val stretch = min(octaves, abs(octaves - 1.0)) * ln(2.0) / MAX_BEATMATCH_STRETCH
    val tempo = (if (stretch <= 1.0) stretch else UNMATCHED_TEMPO_COST + octaves) + if (isDoubleTime) DOUBLE_TIME_COST else 0.0
    return tempo + keyCost(from, to)
}

/** Neighbours on the Camelot wheel, and a major key with its relative minor, share almost all their notes. */
private fun keyCost(
    from: BlendPoint,
    to: BlendPoint,
): Double {
    val a = from.keyNumber ?: return UNKNOWN_KEY_COST
    val b = to.keyNumber ?: return UNKNOWN_KEY_COST
    val around = (a - b).mod(12)
    val steps = min(around, 12 - around)
    val sameMode = from.isMinor == to.isMinor
    return when {
        steps == 0 -> if (sameMode) 0.0 else 0.2
        steps == 1 && sameMode -> 0.2
        else -> CLASHING_KEY_COST + steps * 0.05
    }
}

/**
 * The order of [songs], as indices, in which each one blends best into the next by tempo and key. The song that opens the
 * playlist stays first, pairs in [customTransitions] stay together, and songs without a tempo in [tempos] go last.
 */
fun smartMixOrder(
    songs: List<SongItem>,
    tempos: Map<String, SongTempo>,
    customTransitions: Set<Pair<String, String>> = emptySet(),
): List<Int> {
    val points =
        songs.map { song ->
            val tempo = tempos[song.id]?.takeUnless { song.isUnavailable }
            tempo?.bpm?.takeIf { it.isFinite() && it > 0.0 }?.let { BlendPoint(tempo, it) }
        }
    val chains = mutableListOf<MutableList<Int>>()
    songs.indices.forEach { index ->
        val isGlued = index > 0 && (songs[index - 1].id to songs[index].id) in customTransitions
        if (isGlued) chains.last() += index else chains += mutableListOf(index)
    }
    val blocks = mutableListOf<Block>()
    val rest = mutableListOf<Int>()
    chains.forEach { chain ->
        val first = points[chain.first()]
        val last = points[chain.last()]
        if (first != null && last != null) blocks += Block(chain, first, last) else rest += chain
    }
    return improve(nearestNeighbours(blocks)).flatMap { it.songs } + rest
}

private fun nearestNeighbours(blocks: List<Block>): MutableList<Block> {
    if (blocks.isEmpty()) return mutableListOf()
    val left = blocks.drop(1).toMutableList()
    val ordered = mutableListOf(blocks.first())
    while (left.isNotEmpty()) {
        val from = ordered.last().last
        val nearest = left.indices.minBy { blendCost(from, left[it].first) }
        ordered += left.removeAt(nearest)
    }
    return ordered
}

/** Moves runs of up to [MAX_MOVED_SONGS] to wherever the whole order blends better, until no move helps. */
private fun improve(order: MutableList<Block>): List<Block> {
    fun cost(
        from: Int,
        to: Int,
    ) = if (to > order.lastIndex) 0.0 else blendCost(order[from].last, order[to].first)

    repeat(if (order.size <= MAX_FULL_SEARCH_SIZE) 30 else 2) {
        var improved = false
        for (length in 1..MAX_MOVED_SONGS) {
            for (start in 1..order.size - length) {
                val end = start + length - 1
                val joined = if (end == order.lastIndex) 0.0 else blendCost(order[start - 1].last, order[end + 1].first)
                val saved = cost(start - 1, start) + cost(end, end + 1) - joined
                var best = -1
                var bestGain = 1e-9
                for (after in order.indices) {
                    if (after in start - 1..end) continue
                    val entered = blendCost(order[after].last, order[start].first)
                    val left = if (after == order.lastIndex) 0.0 else blendCost(order[end].last, order[after + 1].first)
                    val gain = saved - (entered + left - cost(after, after + 1))
                    if (gain > bestGain) {
                        best = after
                        bestGain = gain
                    }
                }
                if (best < 0) continue
                val run = order.subList(start, end + 1).toList()
                order.subList(start, end + 1).clear()
                order.addAll(if (best > end) best - length + 1 else best + 1, run)
                improved = true
            }
        }
        if (!improved) return order
    }
    return order
}
