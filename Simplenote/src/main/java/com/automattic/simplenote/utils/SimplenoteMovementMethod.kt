package com.automattic.simplenote.utils

import android.text.Spannable
import android.text.method.ArrowKeyMovementMethod
import android.view.MotionEvent
import android.widget.TextView
import com.automattic.simplenote.widgets.CheckableSpan

// Only allows onClick events for CheckableSpans
class SimplenoteMovementMethod : ArrowKeyMovementMethod() {
    private var focusDisabledForTouch = false

    override fun onTouchEvent(textView: TextView, buffer: Spannable, event: MotionEvent): Boolean {
        val action = event.action
        val layout = textView.layout
        if (layout == null) {
            if (focusDisabledForTouch && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                textView.isFocusableInTouchMode = true
                focusDisabledForTouch = false
            }
            return false
        }

        var x = event.x.toInt()
        var y = event.y.toInt()

        x -= textView.totalPaddingLeft
        y -= textView.totalPaddingTop

        x += textView.scrollX
        y += textView.scrollY

        val line = layout.getLineForVertical(y)
        val off = layout.getOffsetForHorizontal(line, x.toFloat())
        val lineStart = layout.getLineStart(line)

        // A tap in the padding above or below the text maps to the nearest line, but is not on its checkbox.
        val tapIsOnLine = y >= layout.getLineTop(line) && y < layout.getLineBottom(line)
        var checkableSpans: Array<CheckableSpan> = if (tapIsOnLine) {
            buffer.getSpans(off, off, CheckableSpan::class.java)
        } else {
            emptyArray()
        }

        // Also toggle the checkbox if the user tapped the space next to the checkbox
        if (tapIsOnLine && checkableSpans.isEmpty() && off == lineStart + 1) {
            checkableSpans = buffer.getSpans(lineStart, lineStart, CheckableSpan::class.java)
        }

        if (checkableSpans.isNotEmpty()) {
            when (action) {
                MotionEvent.ACTION_DOWN -> if (!textView.hasFocus()) {
                    textView.isFocusableInTouchMode = false
                    focusDisabledForTouch = true
                }
                MotionEvent.ACTION_UP -> {
                    checkableSpans[0].onClick(textView)
                    textView.isFocusableInTouchMode = true
                    focusDisabledForTouch = false
                }
                MotionEvent.ACTION_CANCEL -> if (focusDisabledForTouch) {
                    textView.isFocusableInTouchMode = true
                    focusDisabledForTouch = false
                }
            }

            return true
        }

        if (focusDisabledForTouch && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            textView.isFocusableInTouchMode = true
            focusDisabledForTouch = false
        }

        return false
    }

    companion object {
        private var instance: SimplenoteMovementMethod? = null

        @JvmStatic
        fun getInstance(): SimplenoteMovementMethod {
            return instance ?: SimplenoteMovementMethod().also { instance = it }
        }
    }
}
