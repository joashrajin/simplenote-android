package com.automattic.simplenote.widgets

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.style.CharacterStyle
import android.text.style.ScaleXSpan

/**
 * Decides which checklists of the editor keep a [CenteredImageSpan] checkbox. Only the ones around the visible area
 * do: every [CenteredImageSpan] after the cursor is an UpdateLayout span, so DynamicLayout reflows its paragraph
 * twice per keystroke for each of them.
 */
class ChecklistIconWindow(private val context: Context) {

    /** The lowest offset at which the last [apply] added or took away an icon. */
    private var firstChange = 0

    /**
     * End offset of the line that sits a quarter of [viewportHeightPx] below the bottom of the visible area, or
     * [textLength] when there is no layout yet. The window only needs to reach just past the visible area: every
     * [CenteredImageSpan] past the cursor is an UpdateLayout span that makes DynamicLayout reflow its paragraph per
     * keystroke, so a smaller window keeps the per-keystroke cost down.
     */
    fun limitOffset(layout: Layout?, visibleBottomPx: Int, viewportHeightPx: Int, textLength: Int): Int {
        if (layout == null || textLength == 0) {
            return textLength
        }

        val target = (visibleBottomPx + viewportHeightPx / 4).coerceAtLeast(0)
        val line = layout.getLineForVertical(target).coerceIn(0, layout.lineCount - 1)
        return layout.getLineEnd(line).coerceIn(0, textLength)
    }

    /**
     * Gives every [CheckableSpan] that starts at or before [limit] and has no icon yet one built by [iconFor], takes
     * the icons of the checklists past [limit] away, and returns how many icons it added or took away. Image spans that
     * do not belong to a checklist are left alone.
     */
    fun apply(editable: Editable, limit: Int, iconFor: (checked: Boolean) -> Drawable): Int {
        firstChange = editable.length
        val allCheckables = editable.getSpans(0, editable.length, CheckableSpan::class.java)
        if (allCheckables.isEmpty()) {
            return 0
        }

        val inWindowCheckables = ArrayList<CheckableEntry>(allCheckables.size)
        var afterLimitCheckables: HashSet<Long>? = null
        for (checkable in allCheckables) {
            val start = editable.getSpanStart(checkable)
            val end = editable.getSpanEnd(checkable)
            if (start < 0 || end < 0) {
                continue
            }
            if (start <= limit) {
                inWindowCheckables.add(CheckableEntry(checkable, start, end))
            } else {
                val afterLimit = afterLimitCheckables ?: HashSet<Long>().also { afterLimitCheckables = it }
                afterLimit.add(packRange(start, end))
            }
        }

        var changed = 0
        val allImages = editable.getSpans(0, editable.length, CenteredImageSpan::class.java)
        var unitImageStarts: HashSet<Int>? = if (inWindowCheckables.isNotEmpty() && allImages.isNotEmpty()) {
            HashSet((allImages.size * 4) / 3 + 1)
        } else {
            null
        }
        var nonUnitImageRanges: ArrayList<Long>? = null

        for (image in allImages) {
            val start = editable.getSpanStart(image)
            val end = editable.getSpanEnd(image)
            if (start < 0 || end < 0) {
                continue
            }
            if (start > limit && afterLimitCheckables?.contains(packRange(start, end)) == true) {
                editable.removeSpan(image)
                firstChange = minOf(firstChange, start)
                changed++
            } else if (inWindowCheckables.isNotEmpty()) {
                if (end == start + 1) {
                    val starts = unitImageStarts ?: HashSet<Int>().also { unitImageStarts = it }
                    starts.add(start)
                } else {
                    val ranges = nonUnitImageRanges ?: ArrayList<Long>().also { nonUnitImageRanges = it }
                    ranges.add(packRange(start, end))
                }
            }
        }

        var missing: ArrayList<CheckableEntry>? = null
        for (i in inWindowCheckables.indices) {
            val entry = inWindowCheckables[i]
            if (!hasRetainedImage(entry.start, entry.end, unitImageStarts, nonUnitImageRanges)) {
                val list = missing ?: ArrayList<CheckableEntry>().also { missing = it }
                list.add(entry)
            }
        }

        if (missing != null) {
            val missingEntries = missing
            val trackAdded = missingEntries.size > 1
            if (trackAdded) {
                missingEntries.sortBy { it.start }
            }
            for (i in missingEntries.indices) {
                val entry = missingEntries[i]
                if (trackAdded && hasRetainedImage(entry.start, entry.end, unitImageStarts, nonUnitImageRanges)) {
                    continue
                }
                editable.setSpan(
                    CenteredImageSpan(context, iconFor(entry.span.isChecked)),
                    entry.start,
                    entry.end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                if (trackAdded) {
                    if (entry.end == entry.start + 1) {
                        val starts = unitImageStarts ?: HashSet<Int>().also { unitImageStarts = it }
                        starts.add(entry.start)
                    } else {
                        val ranges = nonUnitImageRanges ?: ArrayList<Long>().also { nonUnitImageRanges = it }
                        ranges.add(packRange(entry.start, entry.end))
                    }
                }
                firstChange = minOf(firstChange, entry.start)
                changed++
            }
        }

        return changed
    }

    /**
     * Reflows one paragraph to another number of lines and back, by stretching one of its characters past the width of
     * the line for a moment. The character comes from the paragraph of the first change the last [apply] made, or else
     * from above it, so that every line below the changes counts as moved. Returns false when [layout] kept its number
     * of lines, or when that paragraph is so much of the note that reflowing it costs more than recording every block.
     */
    fun changeLineCountForAMoment(editable: Editable, layout: Layout): Boolean {
        val paragraphEnd = editable.indexOf('\n', firstChange).let { if (it < 0) editable.length else it }
        val at = (firstChange until paragraphEnd).firstOrNull { editable[it].isLetterOrDigit() }
            ?: (firstChange - 1 downTo 0).firstOrNull { editable[it].isLetterOrDigit() }
            ?: return false
        val paragraphStart = editable.lastIndexOf('\n', at) + 1
        val nextBreak = editable.indexOf('\n', at).let { if (it < 0) editable.length else it }
        if (nextBreak - paragraphStart > editable.length / LARGEST_REFLOWED_PART) {
            return false
        }

        val lineCount = layout.lineCount
        // Wrapped, so that it is no ParcelableSpan: with a keyboard that follows the text, TextView takes one that
        // comes or goes for a change of the text, and scrolls to the cursor when the keyboard ends its next batch.
        val stretch = CharacterStyle.wrap(ScaleXSpan(PAST_THE_LINE_WIDTH))
        return try {
            editable.setSpan(stretch, at, at + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            layout.lineCount != lineCount
        } finally {
            editable.removeSpan(stretch)
        }
    }

    /** Start of the last checkbox icon in [editable], or -1 when it has none. */
    fun lastIconStart(editable: Editable): Int =
        editable.getSpans(0, editable.length, CenteredImageSpan::class.java)
            .maxOfOrNull { editable.getSpanStart(it) } ?: -1

    private fun hasRetainedImage(
        start: Int,
        end: Int,
        unitImageStarts: Set<Int>?,
        nonUnitImageRanges: List<Long>?
    ): Boolean {
        if (unitImageStarts != null) {
            if (end == start + 1) {
                if (start in unitImageStarts) {
                    return true
                }
            } else if (start == end) {
                if (start in unitImageStarts || (start - 1) in unitImageStarts) {
                    return true
                }
            } else {
                for (pos in start until end) {
                    if (pos in unitImageStarts) {
                        return true
                    }
                }
            }
        }
        if (nonUnitImageRanges != null) {
            for (i in nonUnitImageRanges.indices) {
                val packed = nonUnitImageRanges[i]
                if (rangesOverlap(start, end, unpackStart(packed), unpackEnd(packed))) {
                    return true
                }
            }
        }
        return false
    }

    private class CheckableEntry(val span: CheckableSpan, val start: Int, val end: Int)

    private companion object {
        const val PAST_THE_LINE_WIDTH = 1000f

        // Half: on a 50k note the two costs cross at about two fifths (emulator) to three fifths (Galaxy S21 FE).
        const val LARGEST_REFLOWED_PART = 2

        fun packRange(start: Int, end: Int): Long =
            (start.toLong() shl 32) or (end.toLong() and 0xffffffffL)

        fun unpackStart(packed: Long): Int = (packed ushr 32).toInt()

        fun unpackEnd(packed: Long): Int = packed.toInt()

        fun rangesOverlap(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean {
            if (aStart > bEnd || aEnd < bStart) {
                return false
            }
            if (aStart != aEnd && bStart != bEnd && (aStart == bEnd || aEnd == bStart)) {
                return false
            }
            return true
        }
    }
}
