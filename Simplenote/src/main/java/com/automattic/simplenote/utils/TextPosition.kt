package com.automattic.simplenote.utils

import kotlin.math.abs

private const val LONGEST_CONTEXT = 32
private val CONTEXT_LENGTHS = listOf(LONGEST_CONTEXT, 16, 8, 4)
private const val SHORTEST_CONTEXT_AT_TEXT_EDGE = 3

/** The text on both sides of [offset], which finds its place again after the text around it changed. */
fun contextAt(text: String, offset: Int): Pair<String, String> {
    val at = offset.coerceIn(0, text.length)
    return text.substring((at - LONGEST_CONTEXT).coerceAtLeast(0), at) to
        text.substring(at, (at + LONGEST_CONTEXT).coerceAtMost(text.length))
}

/** Where [position] of [oldText] is in [newText]. */
fun movedPosition(newText: String, oldText: String, position: Int): Int {
    // Ported from the iOS app, which left the offset alone for a change on both sides of it.
    val offset = position.coerceAtLeast(0)
    val shifted = offset + newText.length - oldText.length
    val moved = when {
        offset > oldText.length -> offset.coerceAtMost(newText.length)
        // Only text after the position changed.
        newText.regionMatches(0, oldText, 0, offset) -> offset
        // Only text before it changed. A position that no longer exists goes to the end.
        newText.regionMatches(shifted, oldText, offset, oldText.length - offset) -> shifted.coerceAtMost(newText.length)
        oldText.startsWith(newText) -> newText.length
        else -> {
            val (before, after) = contextAt(oldText, offset)
            return findByContext(newText, offset, before, after)
        }
    }
    return newText.outsideSurrogatePair(moved)
}

/**
 * For a change on both sides of a position: finds the text that was next to it, as near to [offset] as there is any,
 * and keeps [offset] if there is none. The longest context comes first, and of two as long the one before the position,
 * so that text added right at the position goes after it. It reads the text a few times at most, however much changed.
 */
fun findByContext(text: String, offset: Int, before: String, after: String): Int {
    val found = CONTEXT_LENGTHS
        .flatMap { listOf(before.takeLast(it) to true, after.take(it) to false) }
        .distinct()
        // Stable, so the one before the position stays first of two as long.
        .sortedByDescending { (context, _) -> context.length }
        .firstNotNullOfOrNull { (context, isBefore) ->
            val shift = if (isBefore) context.length else 0
            text.nearest(context, offset - shift)?.plus(shift)
        }
    return text.outsideSurrogatePair((found ?: offset).coerceIn(0, text.length))
}

private fun String.nearest(context: String, from: Int): Int? {
    // Less than this is only a context if the text ended there, and even then it can't be very short.
    if (context.length < SHORTEST_CONTEXT_AT_TEXT_EDGE) return null
    val start = from.coerceIn(0, length)
    val next = indexOf(context, start)
    val previous = lastIndexOf(context, start)
    return listOf(previous, next).filter { it >= 0 }.minByOrNull { abs(it - from) }
}

private fun String.outsideSurrogatePair(offset: Int): Int {
    val isInside = offset in 1 until length && this[offset - 1].isHighSurrogate() && this[offset].isLowSurrogate()
    return if (isInside) offset - 1 else offset
}
