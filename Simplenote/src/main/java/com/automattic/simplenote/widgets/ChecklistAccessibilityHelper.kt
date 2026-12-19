package com.automattic.simplenote.widgets

import android.graphics.Rect
import android.os.Bundle
import android.text.Editable
import android.view.accessibility.AccessibilityEvent
import android.widget.CheckBox
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.DisplayUtils

/**
 * Exposes each [CheckableSpan] inside a [SimplenoteEditText] as a virtual checkbox node so
 * TalkBack and other accessibility services can announce checklist state and toggle items.
 */
internal class ChecklistAccessibilityHelper(
    private val editText: SimplenoteEditText,
) : ExploreByTouchHelper(editText) {

    public override fun getVirtualViewAt(x: Float, y: Float): Int {
        val editable = editText.text ?: return INVALID_ID
        val bounds = Rect()
        val targetX = x.toInt()
        val targetY = y.toInt()
        for (span in sortedCheckableSpans(editable)) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            if (start < 0 || end <= start) continue
            computeBounds(start, end, bounds)
            if (bounds.contains(targetX, targetY)) {
                return start
            }
        }
        return INVALID_ID
    }

    public override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        val editable = editText.text ?: return
        for (span in sortedCheckableSpans(editable)) {
            val start = editable.getSpanStart(span)
            if (start >= 0) {
                virtualViewIds.add(start)
            }
        }
    }

    override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        val editable = editText.text
        val span = findSpanAt(editable, virtualViewId)
        val bounds = Rect()
        if (editable != null && span != null) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            computeBounds(start, end, bounds)
            node.contentDescription = extractItemLabel(editable, end)
            node.isChecked = span.isChecked
        } else {
            bounds.set(0, 0, 1, 1)
            node.contentDescription = editText.context.getString(R.string.checklist_item_empty)
            node.isChecked = false
        }

        node.className = CheckBox::class.java.name
        node.isCheckable = true
        node.isClickable = true
        node.isFocusable = true
        node.isEnabled = editText.isEnabled && !editText.isReadOnly
        node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        @Suppress("DEPRECATION")
        node.setBoundsInParent(bounds)
    }

    override fun onPerformActionForVirtualView(
        virtualViewId: Int,
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || !editText.isEnabled || editText.isReadOnly) {
            return false
        }
        val span = findSpanAt(editText.text, virtualViewId) ?: return false
        span.onClick(editText)
        invalidateVirtualView(virtualViewId)
        sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
        return true
    }

    private fun sortedCheckableSpans(editable: Editable): List<CheckableSpan> {
        return editable.getSpans(0, editable.length, CheckableSpan::class.java)
            .filter { editable.getSpanStart(it) >= 0 }
            .sortedBy { editable.getSpanStart(it) }
    }

    private fun findSpanAt(editable: Editable?, startOffset: Int): CheckableSpan? {
        if (editable == null || startOffset < 0 || startOffset > editable.length) {
            return null
        }
        val endOffset = (startOffset + 1).coerceAtMost(editable.length)
        return editable.getSpans(startOffset, endOffset, CheckableSpan::class.java)
            .firstOrNull { editable.getSpanStart(it) == startOffset }
    }

    private fun extractItemLabel(editable: Editable, spanEnd: Int): String {
        val lineEnd = editable.indexOf('\n', spanEnd).let { if (it == -1) editable.length else it }
        val text = if (spanEnd in 0..lineEnd) {
            editable.subSequence(spanEnd, lineEnd).toString().trim()
        } else {
            ""
        }
        return text.ifEmpty { editText.context.getString(R.string.checklist_item_empty) }
    }

    private fun computeBounds(spanStart: Int, spanEnd: Int, outRect: Rect) {
        val layout = editText.layout
        val iconSize = DisplayUtils.getChecklistIconSize(editText.context, false).coerceAtLeast(1)
        if (layout == null || spanStart < 0 || spanStart > layout.text.length) {
            outRect.set(0, 0, iconSize, iconSize)
            return
        }
        val safeEnd = spanEnd.coerceIn(spanStart, layout.text.length)
        val line = layout.getLineForOffset(spanStart)
        val startX = layout.getPrimaryHorizontal(spanStart).toInt()
        val endX = layout.getPrimaryHorizontal(safeEnd).toInt()
        val left = minOf(startX, endX) + editText.totalPaddingLeft - editText.scrollX
        val rawRight = maxOf(startX, endX) + editText.totalPaddingLeft - editText.scrollX
        val right = if (rawRight > left) rawRight else left + iconSize
        val top = layout.getLineTop(line) + editText.totalPaddingTop - editText.scrollY
        val bottom = (layout.getLineBottom(line) + editText.totalPaddingTop - editText.scrollY)
            .coerceAtLeast(top + 1)
        outRect.set(left, top, right, bottom)
    }
}
