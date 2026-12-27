package com.automattic.simplenote

import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.time.Duration

private const val DRAG_EVENTS = 40

/** The only part of the History sheet tests that knows how the sheet is built. */
class HistorySheetRobot(private val sheet: HistoryBottomSheetDialog) {
    /** The slider's position: the older versions from 0, then the newest one at [versions]. */
    val position: Int
        get() = slider.progress

    val versions: Int
        get() = slider.max

    val isSliderShown: Boolean
        get() = isShown(slider)

    val isSliderFocused: Boolean
        get() = slider.isFocused

    /** The date over the slider. Null when the sheet shows none. */
    val date: String?
        get() = view<TextView>(R.id.history_date).takeIf(::isShown)?.text?.toString()

    val isLoading: Boolean
        get() = isShown(view(R.id.history_progress_bar))

    /** Null when the sheet shows no error. */
    val error: String?
        get() = view<TextView>(R.id.history_error_text).takeIf(::isShown)?.text?.toString()

    val isCancelShown: Boolean
        get() = isShown(cancel)

    val isRestoreShown: Boolean
        get() = isShown(restore)

    val isRestoreEnabled: Boolean
        get() = restore.isEnabled

    /** The height of what the sheet draws. */
    val height: Int
        get() = sheet.requireView().height

    /** The last haptic feedback of the slider, or -1. */
    val sliderHaptic: Int
        get() = shadowOf(slider).lastHapticFeedbackPerformed()

    /** The last haptic feedback of Restore, or -1. */
    val restoreHaptic: Int
        get() = shadowOf(restore).lastHapticFeedbackPerformed()

    /** The user picks the version at [position], as TalkBack does. */
    fun moveTo(position: Int) {
        val value = Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, position.toFloat())
        }
        slider.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, value)
    }

    fun tapCancel() = tap(cancel)

    fun tapRestore() = tap(restore)

    /** What TalkBack is told about the slider. */
    fun accessibilityNode(): AccessibilityNodeInfo = slider.createAccessibilityNodeInfo()

    /** TalkBack's gesture for one step up or down. */
    fun scroll(forward: Boolean) {
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        slider.performAccessibilityAction(action, null)
        idle()
    }

    /** Gives the slider the focus of a keyboard. */
    fun focusSlider() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        assertTrue("the slider did not take the focus", slider.requestFocus())
        idle()
    }

    /** Returns false if the sheet leaves the key to the system, which moves the focus on an arrow. */
    fun press(keyCode: Int): Boolean {
        val dialog = sheet.requireDialog()
        val isTaken = dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        idle()
        return isTaken
    }

    /** A finger drags along the slider. 0 is its left end and 1 its right end. */
    fun drag(from: Float, to: Float) {
        val bounds = windowBounds(slider)
        val start = SystemClock.uptimeMillis()
        val y = bounds.exactCenterY()
        fun x(fraction: Float) = bounds.left + 1 + (bounds.width() - 2) * fraction

        fun send(action: Int, x: Float, step: Int) {
            val event = MotionEvent.obtain(start, start + step * 10L, action, x, y, 0)
            sheet.requireDialog().window!!.decorView.dispatchTouchEvent(event)
            event.recycle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        }

        send(MotionEvent.ACTION_DOWN, x(from), 0)
        for (step in 1..DRAG_EVENTS) {
            send(MotionEvent.ACTION_MOVE, x(from + (to - from) * step / DRAG_EVENTS), step)
        }
        send(MotionEvent.ACTION_UP, x(to), DRAG_EVENTS + 1)
        idle()
    }

    /** Checks that the date, the slider and both buttons are all on screen. */
    fun assertControlsOnScreen() {
        listOf("date" to view<View>(R.id.history_date), "slider" to slider, "Cancel" to cancel, "Restore" to restore)
            .forEach { (name, view) ->
                val visible = Rect()
                assertTrue("$name is not on screen", view.getGlobalVisibleRect(visible))
                assertEquals("$name is cut off", view.height, visible.height())
                assertTrue(
                    "$name ends below the window",
                    windowBounds(view).bottom <= sheet.requireDialog().window!!.decorView.height,
                )
            }
    }

    private val slider: SeekBar
        get() = view(R.id.seek_bar)

    private val cancel: View
        get() = view(R.id.cancel_history_button)

    private val restore: View
        get() = view(R.id.restore_history_button)

    private fun <T : View> view(id: Int): T = sheet.requireDialog().findViewById(id)

    private fun tap(button: View) {
        assertTrue("the button is not on the sheet", isShown(button))
        assertTrue("the button is disabled", button.isEnabled)
        button.performClick()
    }

    // Not View.isShown(), which is false for a sheet whose host is stopped.
    private fun isShown(view: View): Boolean =
        generateSequence(view) { it.parent as? View }
            .takeWhile { it.id != R.id.history_view }
            .all { it.visibility == View.VISIBLE }

    private fun windowBounds(view: View): Rect {
        val location = IntArray(2).also(view::getLocationInWindow)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }
}
