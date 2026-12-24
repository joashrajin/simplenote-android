package com.automattic.simplenote.utils

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/** Builds window insets and measures laid-out views for the system-bar inset tests. */
object SystemBarInsetsTestSupport {
    fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    fun systemInsets(statusBar: Int, navigationBars: Insets, ime: Int = 0): WindowInsetsCompat =
        WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBar, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), navigationBars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, ime))
            .setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
            .build()

    fun layOut(view: View, width: Int, height: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
    }

    /** The view's bounds in [ancestor]'s coordinates, ignoring scroll. */
    fun View.boundsIn(ancestor: View): Rect {
        var left = left
        var top = top
        var parent = parent as? View
        while (parent != null && parent !== ancestor) {
            left += parent.left
            top += parent.top
            parent = parent.parent as? View
        }
        return Rect(left, top, left + width, top + height)
    }
}
