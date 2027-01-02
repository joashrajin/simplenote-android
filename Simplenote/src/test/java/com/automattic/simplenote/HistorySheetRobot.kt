package com.automattic.simplenote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.compose.HistorySheetTags
import com.automattic.simplenote.compose.RowHorizontalPadding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import kotlin.math.roundToInt

private const val DRAG_EVENTS = 40

/** The only part of the History sheet tests that knows how the sheet is built. */
class HistorySheetRobot(private val sheet: HistoryBottomSheetDialog) {
    /** The slider's position: the older versions from 0, then the newest one at [versions]. */
    val position: Int
        get() = range.current.roundToInt()

    val versions: Int
        get() = range.range.endInclusive.roundToInt()

    val isSliderShown: Boolean
        get() = nodeOrNull(HistorySheetTags.SLIDER) != null

    val isSliderFocused: Boolean
        get() = slider.config[SemanticsProperties.Focused]

    /** The date over the slider. Null when the sheet shows none. */
    val date: String?
        get() = nodeOrNull(HistorySheetTags.DATE)?.sheetTexts()?.single()

    val isLoading: Boolean
        get() = nodeOrNull(HistorySheetTags.LOADING) != null

    /** Null when the sheet shows no error. */
    val error: String?
        get() = nodeOrNull(HistorySheetTags.ERROR)?.sheetTexts()?.single()

    val isCancelShown: Boolean
        get() = nodeOrNull(HistorySheetTags.CANCEL) != null

    val isRestoreShown: Boolean
        get() = nodeOrNull(HistorySheetTags.RESTORE) != null

    val isRestoreEnabled: Boolean
        get() = !node(HistorySheetTags.RESTORE).config.contains(SemanticsProperties.Disabled)

    /** The height of what the sheet draws. */
    val height: Int
        get() = sheet.requireView().height

    /** The last haptic feedback of the slider, or -1. */
    val sliderHaptic: Int
        get() = lastHaptic()

    /** The last haptic feedback of Restore, or -1. */
    val restoreHaptic: Int
        get() = lastHaptic()

    /** What TalkBack reads as the slider's value. */
    val sliderStateDescription: String?
        get() = slider.config.getOrNull(SemanticsProperties.StateDescription)

    /** The user picks the version at [position], as TalkBack does. */
    fun moveTo(position: Int) {
        slider.config[SemanticsActions.SetProgress].action!!.invoke(position.toFloat())
        idle()
    }

    fun tapCancel() = tap(HistorySheetTags.CANCEL)

    fun tapRestore() = tap(HistorySheetTags.RESTORE)

    /** Taps Cancel without idling the main looper beforehand (for testing mid-throttle cancellation). */
    fun tapCancelImmediately() = tapImmediately(HistorySheetTags.CANCEL)

    /** Taps Restore without idling the main looper beforehand (for testing mid-throttle flush). */
    fun tapRestoreImmediately() = tapImmediately(HistorySheetTags.RESTORE)

    /** What TalkBack is told about the slider. */
    fun accessibilityNode(): AccessibilityNodeInfo = accessibility().createAccessibilityNodeInfo(slider.id)!!

    /** Every node of the sheet's content as TalkBack is told about it, walked from the top. */
    fun accessibilityTree(): List<AccessibilityNodeInfo> {
        val provider = accessibility()

        fun walk(id: Int): List<AccessibilityNodeInfo> {
            val node = checkNotNull(provider.createAccessibilityNodeInfo(id)) { "No node $id" }
            // Only a connected accessibility service is given the children themselves
            val children = ReflectionHelpers.getField<Any?>(node, "mChildNodeIds") ?: return listOf(node)
            val size = ReflectionHelpers.callInstanceMethod<Int>(children, "size")
            return listOf(node) + (0 until size).flatMap { index ->
                val childId = ReflectionHelpers.callInstanceMethod<Long>(
                    children,
                    "get",
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, index),
                )
                // The upper half of the id is the virtual view's
                walk((childId shr Int.SIZE_BITS).toInt())
            }
        }

        return walk(AccessibilityNodeProvider.HOST_VIEW_ID)
    }

    /** TalkBack's gesture for one step up or down. */
    fun scroll(forward: Boolean) {
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        accessibility().performAction(slider.id, action, null)
        idle()
    }

    /** Two of TalkBack's steps that both arrive before the sheet draws its next frame. */
    fun scrollTwiceBeforeNextFrame(forward: Boolean) {
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val provider = accessibility()
        val id = slider.id
        repeat(2) { provider.performAction(id, action, null) }
        idle()
    }

    /** Keys that all arrive before the sheet draws its next frame. */
    fun pressBeforeNextFrame(vararg keyCodes: Int) {
        val dialog = sheet.requireDialog()
        keyCodes.forEach {
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, it))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, it))
        }
        idle()
    }

    /** The screen is touched, or a key moves the focus. */
    fun setTouched(isTouched: Boolean) {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(isTouched)
        // Robolectric's instrumentation does not tell the views, which the window's root does after a touch or a key
        ReflectionHelpers.callInstanceMethod<Boolean>(
            sheet.requireDialog().window!!.decorView.parent,
            "ensureTouchMode",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, isTouched),
        )
        idle()
    }

    /** The slider as the sheet draws it now. */
    fun sliderPicture(): Bitmap {
        val bounds = slider.boundsInWindow
        val view = sheet.requireView()
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val all = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(all))
        return Bitmap.createBitmap(
            all,
            bounds.left.roundToInt() - location[0],
            bounds.top.roundToInt() - location[1],
            bounds.width.roundToInt(),
            bounds.height.roundToInt(),
        )
    }

    /** Gives the slider the focus of a keyboard. */
    fun focusSlider() {
        setTouched(false)
        slider.config[SemanticsActions.RequestFocus].action!!.invoke()
        idle()
        assertTrue("the slider did not take the focus", isSliderFocused)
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
    fun drag(from: Float, to: Float, stepDelayMs: Long = 10L, release: Boolean = true) {
        // A finger reaches the slider inside its padding, which is not what Compose reports as its bounds
        val center = slider.boundsInWindow.center
        val halfWidth = slider.layoutInfo.width / 2f - px(RowHorizontalPadding) - 1
        fun x(fraction: Float) = center.x + halfWidth * (2 * fraction - 1)

        swipe(x(from), x(to), center.y, stepDelayMs = stepDelayMs, release = release)
    }

    /** A finger drags across the full slider bounds from edge to edge so high-revision tracks reach position 0. */
    fun dragAcrossTrack(from: Float, to: Float, stepDelayMs: Long = 10L, release: Boolean = true) {
        val bounds = slider.boundsInWindow
        val left = bounds.left + 1f
        val right = bounds.right - 1f
        fun x(fraction: Float) = left + (right - left) * fraction

        swipe(x(from), x(to), bounds.center.y, stepDelayMs = stepDelayMs, release = release)
    }

    /** A finger starts at [distance] from the sheet's left or right edge, level with the slider, and drags inwards. */
    fun dragFromEdge(left: Boolean, distance: Dp) {
        val window = sheet.requireDialog().window!!.decorView
        val from = if (left) px(distance) else window.width - px(distance)

        swipe(from, window.width / 2f, slider.boundsInWindow.center.y)
    }

    /** What the sheet keeps the system's Back gesture away from, in the sheet's own pixels. */
    fun gestureExclusion(): List<Rect> = composeView(sheet.requireView()).systemGestureExclusionRects

    /**
     * Where the thumb is drawn, in the sheet's own pixels. 0 is the left end of its way and 1 the right end. Its way
     * ends half of its width inside the slider's padding.
     */
    fun thumbCenter(fraction: Float): Point {
        val end = px(RowHorizontalPadding + 2.dp)
        val view = composeView(sheet.requireView())
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val x = end + (view.width - 2 * end) * fraction
        return Point(x.roundToInt(), (slider.boundsInWindow.center.y - location[1]).roundToInt())
    }

    fun px(dp: Dp): Float = dp.value * slider.layoutInfo.density.density

    private fun swipe(from: Float, to: Float, y: Float, stepDelayMs: Long = 10L, release: Boolean = true) {
        val start = SystemClock.uptimeMillis()

        fun send(action: Int, x: Float, step: Int) {
            val event = MotionEvent.obtain(start, start + step * stepDelayMs, action, x, y, 0)
            sheet.requireDialog().window!!.decorView.dispatchTouchEvent(event)
            event.recycle()
            if (stepDelayMs > 0L) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(stepDelayMs))
            } else {
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

        send(MotionEvent.ACTION_DOWN, from, 0)
        for (step in 1..DRAG_EVENTS) {
            send(MotionEvent.ACTION_MOVE, from + (to - from) * step / DRAG_EVENTS, step)
        }
        if (release) {
            send(MotionEvent.ACTION_UP, to, DRAG_EVENTS + 1)
            idle()
        }
    }

    /** Checks that the date, the slider and both buttons are all on screen. */
    fun assertControlsOnScreen() {
        listOf(HistorySheetTags.DATE, HistorySheetTags.SLIDER, HistorySheetTags.CANCEL, HistorySheetTags.RESTORE)
            .forEach { tag ->
                val node = node(tag)
                val visible = node.boundsInWindow
                assertEquals("$tag is cut off", node.size.height, visible.height.roundToInt())
                val window = sheet.requireDialog().window!!.decorView
                assertTrue("$tag ends below the window", visible.bottom <= window.height)
            }
    }

    private val range: ProgressBarRangeInfo
        get() = slider.config[SemanticsProperties.ProgressBarRangeInfo]

    private val slider: SemanticsNode
        get() = node(HistorySheetTags.SLIDER)

    private fun tap(tag: String) {
        val button = node(tag)
        assertFalse("the button is disabled", button.config.contains(SemanticsProperties.Disabled))
        button.sheetClick()
    }

    private fun tapImmediately(tag: String) {
        val view = sheet.requireDialog().window!!.decorView
        val button = semanticsNodesNow(view).singleOrNull { it.sheetTag() == tag }
            ?: error("No $tag on the sheet")
        assertFalse("the button is disabled", button.config.contains(SemanticsProperties.Disabled))
        button.config[SemanticsActions.OnClick].action!!.invoke()
    }

    private fun node(tag: String): SemanticsNode = checkNotNull(nodeOrNull(tag)) { "No $tag on the sheet" }

    private fun nodeOrNull(tag: String): SemanticsNode? =
        semanticsNodes(sheet.requireDialog().window!!.decorView).singleOrNull { it.sheetTag() == tag }

    private fun lastHaptic(): Int = shadowOf(sheet.requireView()).lastHapticFeedbackPerformed()

    private fun accessibility(): AccessibilityNodeProvider =
        composeView(sheet.requireView()).accessibilityNodeProvider

    private fun composeView(view: View): View =
        if (view is ViewRootForTest) view else composeView((view as ViewGroup).children.first())

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }
}
