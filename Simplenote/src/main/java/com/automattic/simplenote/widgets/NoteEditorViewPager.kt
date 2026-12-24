package com.automattic.simplenote.widgets

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.viewpager.widget.ViewPager

open class NoteEditorViewPager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewPager(context, attrs) {

    var isPagingEnabled: Boolean = false
        set(value) {
            // A drag under way would be left between the pages, as its later events are turned down.
            if (field && !value) {
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                super.onTouchEvent(cancel)
                cancel.recycle()
            }
            field = value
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
