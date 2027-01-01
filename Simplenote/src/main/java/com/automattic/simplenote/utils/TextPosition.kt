package com.automattic.simplenote.utils

import kotlin.math.max
import kotlin.math.min

private val CONTEXT_LENGTHS = listOf(32, 16, 8, 6)

// A shorter piece is too often found somewhere else.
private const val SHORTEST_CONTEXT = 6

// What both sides need to be believed when they say that text was added between them.
private const val SURE_CONTEXT = 12

// How far outside the place that the length of the text allows a context still counts.
private const val MARGIN = 32

/** Where [position] of [oldText] is in [newText]. */
fun movedPosition(newText: String, oldText: String, position: Int): Int {
    // Ported from the iOS app, which left the offset alone for a change on both sides of it.
    val offset = position.coerceAtLeast(0)
    val shifted = offset + newText.length - oldText.length
    val kept = offset.coerceAtMost(newText.length)
    val moved = when {
        offset > oldText.length -> kept
        // Only text after the position changed.
        newText.regionMatches(0, oldText, 0, offset) -> offset
        // Only text before it changed. A position that no longer exists goes to the end.
        newText.regionMatches(shifted, oldText, offset, oldText.length - offset) -> shifted.coerceAtMost(newText.length)
        else -> findByContext(newText, oldText, offset) ?: kept
    }
    return newText.outsideSurrogatePair(moved)
}

/**
 * Where the selection from [start] to [end] of [oldText] is in [newText]. It stays a selection only if its text is
 * still there as it was, so that typing never replaces text that the user did not select. Otherwise it becomes a
 * cursor at its end.
 */
fun movedSelection(newText: String, oldText: String, start: Int, end: Int): Pair<Int, Int> {
    val movedStart = movedPosition(newText, oldText, start)
    val movedEnd = movedPosition(newText, oldText, end)
    val length = end - start
    val isSameText = start >= 0 && movedEnd - movedStart == length &&
        newText.regionMatches(min(movedStart, movedEnd), oldText, min(start, end), max(length, -length))
    return (if (isSameText) movedStart else movedEnd) to movedEnd
}

/**
 * For a change on both sides of a position: finds the text that was next to it. Only a piece that is there once, in
 * both texts, and near where the position can have gone, counts. It gives null, for the caller to leave the position
 * alone, when there is none or when they disagree. It reads each text a few times at most, however much changed.
 */
private fun findByContext(newText: String, oldText: String, offset: Int): Int? {
    val shifted = offset + newText.length - oldText.length
    val near = min(offset, shifted) - MARGIN..max(offset, shifted) + MARGIN
    fun places(pieces: List<String>, isBefore: Boolean): List<Pair<Int, Int>> = pieces
        .distinct()
        .filter { it.length >= SHORTEST_CONTEXT }
        .mapNotNull { piece ->
            val place = newText.onlyPlaceOf(piece)?.plus(if (isBefore) piece.length else 0)
            place?.takeIf { it in near && oldText.onlyPlaceOf(piece) != null }?.to(piece.length)
        }

    val before = places(CONTEXT_LENGTHS.map { oldText.substring((offset - it).coerceAtLeast(0), offset) }, true)
    val after = places(
        CONTEXT_LENGTHS.map { oldText.substring(offset, (offset + it).coerceAtMost(oldText.length)) },
        false,
    )
    val placeBefore = before.map { it.first }.distinct()
    val placeAfter = after.map { it.first }.distinct()
    val isAgreed = placeBefore.size <= 1 && placeAfter.size <= 1 && (
        before.isEmpty() || after.isEmpty() || placeBefore == placeAfter ||
            // Text added right at the position: it goes after it, as for a change after the position alone.
            placeBefore[0] < placeAfter[0] && min(before.longest(), after.longest()) >= SURE_CONTEXT
        )
    return if (isAgreed) (placeBefore + placeAfter).firstOrNull() else null
}

private fun List<Pair<Int, Int>>.longest() = maxOf { it.second }

private fun String.onlyPlaceOf(piece: String): Int? {
    val first = indexOf(piece)
    return first.takeIf { it >= 0 && indexOf(piece, it + 1) < 0 }
}

private fun String.outsideSurrogatePair(offset: Int): Int {
    val isInside = offset in 1 until length && this[offset - 1].isHighSurrogate() && this[offset].isLowSurrogate()
    return if (isInside) offset - 1 else offset
}
