package com.automattic.simplenote.widgets

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.Layout
import android.text.Spannable

/**
 * Decides which checklists of the editor keep a [CenteredImageSpan] checkbox. Only the ones around the visible area
 * do: every [CenteredImageSpan] after the cursor is an UpdateLayout span, so DynamicLayout reflows its paragraph
 * twice per keystroke for each of them.
 */
class ChecklistIconWindow(private val context: Context) {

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
        val checkables = editable.getSpans(0, editable.length, CheckableSpan::class.java)
            .filter { editable.getSpanStart(it) in 0..limit }
            .sortedBy { editable.getSpanStart(it) }

        var changed = 0

        for (image in editable.getSpans(0, editable.length, CenteredImageSpan::class.java)) {
            val start = editable.getSpanStart(image)
            val end = editable.getSpanEnd(image)
            if (start > limit && hasCheckableAt(editable, start, end)) {
                editable.removeSpan(image)
                changed++
            }
        }

        for (checkable in checkables) {
            val start = editable.getSpanStart(checkable)
            val end = editable.getSpanEnd(checkable)
            if (editable.getSpans(start, end, CenteredImageSpan::class.java).isEmpty()) {
                editable.setSpan(
                    CenteredImageSpan(context, iconFor(checkable.isChecked)),
                    start,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                changed++
            }
        }

        return changed
    }

    /** Start of the last checkbox icon in [editable], or -1 when it has none. */
    fun lastIconStart(editable: Editable): Int =
        editable.getSpans(0, editable.length, CenteredImageSpan::class.java)
            .maxOfOrNull { editable.getSpanStart(it) } ?: -1

    private fun hasCheckableAt(editable: Editable, start: Int, end: Int): Boolean =
        editable.getSpans(start, end, CheckableSpan::class.java)
            .any { editable.getSpanStart(it) == start && editable.getSpanEnd(it) == end }
}