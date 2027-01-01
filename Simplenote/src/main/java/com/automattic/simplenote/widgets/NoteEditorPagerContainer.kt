package com.automattic.simplenote.widgets

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * Wraps [androidx.viewpager2.widget.ViewPager2] (which is final) so that a transient zero-height
 * measure pass keeps the previous measured height.
 */
class NoteEditorPagerContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // Android 15 reports a keyboard as tall as the window for a moment while the user switches keyboards. That leaves
    // no height for the pager, and Android takes the focus from a view without a size. Keeping the last height keeps
    // the cursor in the note and the note from scrolling.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hasNoHeight = heightMeasureSpec == MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)
        super.onMeasure(
            widthMeasureSpec,
            if (hasNoHeight) {
                MeasureSpec.makeMeasureSpec(measuredHeight.coerceAtLeast(1), MeasureSpec.EXACTLY)
            } else {
                heightMeasureSpec
            }
        )
    }
}
