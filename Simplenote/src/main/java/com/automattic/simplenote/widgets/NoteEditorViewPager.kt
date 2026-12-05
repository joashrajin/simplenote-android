package com.automattic.simplenote.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.viewpager.widget.ViewPager

open class NoteEditorViewPager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewPager(context, attrs) {

    var isPagingEnabled: Boolean = false

    fun setPagingEnabled(enabled: Boolean) {
        isPagingEnabled = enabled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        return isPagingEnabled && super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isPagingEnabled) {
            return false
        }

        if (event.action == MotionEvent.ACTION_UP) {
            performClick()
        }

        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return isPagingEnabled && super.performClick()
    }

    override fun arrowScroll(direction: Int): Boolean {
        return isPagingEnabled && super.arrowScroll(direction)
    }
}
