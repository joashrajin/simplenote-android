package com.automattic.simplenote.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.viewpager.widget.ViewPager

open class NoteEditorViewPager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewPager(context, attrs) {

    private var mIsEnabled: Boolean = false

    open fun isPagingEnabled(): Boolean = mIsEnabled

    open fun setPagingEnabled(enabled: Boolean) {
        mIsEnabled = enabled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        return mIsEnabled && super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!mIsEnabled) {
            return false
        }

        if (event.action == MotionEvent.ACTION_UP) {
            performClick()
        }

        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return mIsEnabled && super.performClick()
    }

    override fun arrowScroll(direction: Int): Boolean {
        return mIsEnabled && super.arrowScroll(direction)
    }
}
