package com.metrolist.shared.model

fun <T> List<T>.moveSelection(
    from: Int,
    to: Int,
    selectedIndices: Set<Int>,
): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    val moving = if (from in selectedIndices) selectedIndices.intersect(indices.toSet()) else setOf(from)
    if (to in moving) return this
    val remaining = indices.filterNot { it in moving }.toMutableList()
    val destination = remaining.indexOf(to) + if (from < to) 1 else 0
    remaining.addAll(destination, indices.filter { it in moving })
    return remaining.map(::get)
}

fun <T> selectionReorderMoves(
    original: List<T>,
    reordered: List<T>,
    moving: Set<T>,
): List<Pair<Int, Int>> {
    val current = original.toMutableList()
    val moves = mutableListOf<Pair<Int, Int>>()
    for (index in reordered.indices.reversed()) {
        val item = reordered[index]
        if (item !in moving) continue
        val from = current.indexOf(item)
        if (from < 0) return emptyList()
        current.removeAt(from)
        val to = reordered.getOrNull(index + 1)?.let(current::indexOf) ?: current.size
        if (to < 0) return emptyList()
        current.add(to, item)
        if (from != to) moves += from to to
    }
    return moves
}

/** The fewest entries to move to turn 0, 1, 2… into this order: all outside its longest increasing run. */
fun List<Int>.entriesToMove(): Set<Int> {
    val tails = mutableListOf<Int>()
    val previous = IntArray(size) { -1 }
    forEachIndexed { position, value ->
        val found = tails.binarySearch { this[it].compareTo(value) }
        val length = if (found < 0) -found - 1 else found
        if (length > 0) previous[position] = tails[length - 1]
        if (length == tails.size) tails += position else tails[length] = position
    }
    val kept = generateSequence(tails.lastOrNull()) { previous[it].takeIf { index -> index >= 0 } }.mapTo(mutableSetOf(), ::get)
    return filterNotTo(mutableSetOf()) { it in kept }
}
