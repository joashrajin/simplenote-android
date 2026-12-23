package com.automattic.simplenote.widgets

import android.content.Context
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import com.automattic.simplenote.R
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable

/**
 * A chip whose remove icon answers to touches anywhere in a 48 dp square at the chip's end. Chip itself only listens
 * over the icon, which is smaller. A touch in the square is passed on as one on the icon, so pressing, cancelling and
 * exploring by touch stay the chip's own.
 */
class RemovableChip @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : Chip(context, attrs) {
    private val target = resources.getDimensionPixelSize(R.dimen.minimum_target)
    private val iconBounds = RectF()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val moved = movedOntoRemoveIcon(event) ?: return super.onTouchEvent(event)
        return super.onTouchEvent(moved).also { moved.recycle() }
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val moved = movedOntoRemoveIcon(event) ?: return super.dispatchHoverEvent(event)
        return super.dispatchHoverEvent(moved).also { moved.recycle() }
    }

    private fun movedOntoRemoveIcon(event: MotionEvent): MotionEvent? {
        val drawable = chipDrawable as? ChipDrawable
        val isAtEnd = if (layoutDirection == LAYOUT_DIRECTION_RTL) event.x <= target else event.x >= width - target
        if (drawable == null || !isCloseIconVisible || !isAtEnd || event.y < 0 || event.y > height) return null
        drawable.getCloseIconTouchBounds(iconBounds)
        return MotionEvent.obtain(event).apply { setLocation(iconBounds.centerX(), iconBounds.centerY()) }
    }
}
