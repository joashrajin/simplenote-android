package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pins checkbox taps in the editor. Native graphics gives the text real glyph widths, and touch
 * coordinates are derived from the laid-out text so the tests target offsets rather than metrics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimplenoteMovementMethodTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val method = SimplenoteMovementMethod.getInstance()

    private val firstCheckbox = CheckableSpan()
    private val secondCheckbox = CheckableSpan()

    private class FocusableTextView(context: Context) : TextView(context) {
        var focused = false

        override fun hasFocus() = focused
    }

    private fun checklistText() = SpannableStringBuilder("☐ first\n☐ second").apply {
        setSpan(firstCheckbox, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(secondCheckbox, SECOND_LINE_START, SECOND_LINE_START + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun textView(
        text: CharSequence = checklistText(),
        configure: TextView.() -> Unit = {}
    ): FocusableTextView {
        return FocusableTextView(context).apply {
            setText(text, TextView.BufferType.SPANNABLE)
            configure()
            measure(
                MeasureSpec.makeMeasureSpec(SIZE, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(SIZE, MeasureSpec.EXACTLY)
            )
            layout(0, 0, SIZE, SIZE)
        }
    }

    private fun touch(view: TextView, action: Int, offset: Int): Boolean {
        val layout = view.layout
        val line = layout.getLineForOffset(offset)
        val x = layout.getPrimaryHorizontal(offset) + view.totalPaddingLeft - view.scrollX
        val y = layout.getLineTop(line) + 1f + view.totalPaddingTop - view.scrollY
        return touchAt(view, action, x, y)
    }

    private fun touchAt(view: TextView, action: Int, x: Float, y: Float): Boolean {
        val event = MotionEvent.obtain(0L, 0L, action, x, y, 0)
        return try {
            method.onTouchEvent(view, view.text as Spannable, event)
        } finally {
            event.recycle()
        }
    }

    @Test
    fun getInstanceReturnsOneSharedInstance() {
        assertSame(SimplenoteMovementMethod.getInstance(), SimplenoteMovementMethod.getInstance())
    }

    @Test
    fun downOnACheckboxConsumesTheEventAndBlocksFocusOnAnUnfocusedView() {
        val view = textView()

        assertTrue(touch(view, MotionEvent.ACTION_DOWN, 0))

        assertFalse(view.isFocusableInTouchMode)
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun downOnACheckboxLeavesAFocusedViewFocusable() {
        val view = textView { isFocusableInTouchMode = true }
        view.focused = true

        assertTrue(touch(view, MotionEvent.ACTION_DOWN, 0))

        assertTrue(view.isFocusableInTouchMode)
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun upOnACheckboxTogglesItAndRestoresFocusability() {
        val view = textView()

        touch(view, MotionEvent.ACTION_DOWN, 0)
        assertTrue(touch(view, MotionEvent.ACTION_UP, 0))

        assertTrue(firstCheckbox.isChecked)
        assertFalse(secondCheckbox.isChecked)
        assertTrue(view.isFocusableInTouchMode)

        assertTrue(touch(view, MotionEvent.ACTION_UP, 0))
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun upOnTheSpaceAfterACheckboxTogglesIt() {
        val view = textView()

        assertTrue(touch(view, MotionEvent.ACTION_UP, 1))
        assertTrue(touch(view, MotionEvent.ACTION_UP, SECOND_LINE_START + 1))

        assertTrue(firstCheckbox.isChecked)
        assertTrue(secondCheckbox.isChecked)
    }

    @Test
    fun touchesOnTextAreNotConsumed() {
        val view = textView { isFocusableInTouchMode = true }

        assertFalse(touch(view, MotionEvent.ACTION_DOWN, 4))
        assertFalse(touch(view, MotionEvent.ACTION_UP, 4))
        assertFalse(touch(view, MotionEvent.ACTION_UP, SECOND_LINE_START + 4))

        assertFalse(firstCheckbox.isChecked)
        assertFalse(secondCheckbox.isChecked)
        assertTrue(view.isFocusableInTouchMode)
    }

    @Test
    fun otherActionsOnACheckboxAreConsumedWithoutEffect() {
        val view = textView { isFocusableInTouchMode = true }

        assertTrue(touch(view, MotionEvent.ACTION_MOVE, 0))
        assertTrue(touch(view, MotionEvent.ACTION_CANCEL, 0))

        assertFalse(firstCheckbox.isChecked)
        assertTrue(view.isFocusableInTouchMode)
    }

    @Test
    fun touchesAccountForPaddingAndScroll() {
        val view = textView { setPadding(120, 80, 0, 0) }
        view.scrollTo(0, view.layout.getLineTop(1))

        assertTrue(touch(view, MotionEvent.ACTION_UP, SECOND_LINE_START))
        assertFalse(touch(view, MotionEvent.ACTION_UP, SECOND_LINE_START + 4))

        assertFalse(firstCheckbox.isChecked)
        assertTrue(secondCheckbox.isChecked)
    }

    @Test
    fun returnsFalseWithoutCrashingWhenLayoutIsNull() {
        val text = SpannableStringBuilder("☐ first").apply {
            setSpan(firstCheckbox, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val unlaidOutView = FocusableTextView(context).apply {
            setText(text, TextView.BufferType.SPANNABLE)
        }
        val event = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
        try {
            assertFalse(method.onTouchEvent(unlaidOutView, unlaidOutView.text as Spannable, event))
        } finally {
            event.recycle()
        }
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun cancelAfterDownOnCheckboxRestoresFocusabilityWithoutToggling() {
        val view = textView()

        assertTrue(touch(view, MotionEvent.ACTION_DOWN, 0))
        assertFalse(view.isFocusableInTouchMode)

        assertTrue(touch(view, MotionEvent.ACTION_CANCEL, 0))
        assertTrue(view.isFocusableInTouchMode)
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun upOutsideCheckboxAfterDownOnCheckboxRestoresFocusabilityWithoutToggling() {
        val view = textView()

        assertTrue(touch(view, MotionEvent.ACTION_DOWN, 0))
        assertFalse(view.isFocusableInTouchMode)

        assertFalse(touch(view, MotionEvent.ACTION_UP, 4))
        assertTrue(view.isFocusableInTouchMode)
        assertFalse(firstCheckbox.isChecked)
    }

    @Test
    fun upBelowTheLastLineDoesNotToggleItsCheckbox() {
        val view = textView { isFocusableInTouchMode = true }
        val layout = view.layout
        val x = layout.getPrimaryHorizontal(SECOND_LINE_START) + view.totalPaddingLeft
        val belowText = layout.getLineBottom(layout.lineCount - 1) + view.totalPaddingTop + BELOW_TEXT
        assertTrue(belowText < SIZE)

        assertFalse(touchAt(view, MotionEvent.ACTION_DOWN, x, belowText.toFloat()))
        assertFalse(touchAt(view, MotionEvent.ACTION_UP, x, belowText.toFloat()))

        assertFalse(firstCheckbox.isChecked)
        assertFalse(secondCheckbox.isChecked)
        assertTrue(view.isFocusableInTouchMode)
    }

    @Test
    fun upInTheTopPaddingDoesNotToggleTheFirstCheckbox() {
        val view = textView { setPadding(0, TOP_PADDING, 0, 0) }

        assertFalse(touchAt(view, MotionEvent.ACTION_UP, view.layout.getPrimaryHorizontal(0), TOP_PADDING / 2f))

        assertFalse(firstCheckbox.isChecked)
        assertFalse(secondCheckbox.isChecked)
    }

    @Test
    fun upOnACheckboxIndentedByOneSpaceTogglesIt() {
        val indented = SpannableStringBuilder(" ☐ indented").apply {
            setSpan(firstCheckbox, 1, 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val view = textView(indented)

        assertTrue(touch(view, MotionEvent.ACTION_UP, 1))

        assertTrue(firstCheckbox.isChecked)
    }

    @Test
    fun upInTheBottomPaddingOfAnEditorUnderItsLastChecklistDoesNotToggleIt() {
        val editor = SimplenoteEditText(ContextThemeWrapper(context, ThemeUtils.getStyle(context))).apply {
            setText("Groceries\n- [ ] milk")
            processChecklists()
            setPadding(0, 0, 0, BOTTOM_PADDING)
            measure(
                MeasureSpec.makeMeasureSpec(SIZE, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(SIZE, MeasureSpec.EXACTLY)
            )
            layout(0, 0, SIZE, SIZE)
        }
        val text = editor.text
        val checkbox = text.getSpans(0, text.length, CheckableSpan::class.java).single()
        val layout = editor.layout
        val x = layout.getPrimaryHorizontal(text.getSpanStart(checkbox)) + editor.totalPaddingLeft + 1f
        val lastLineBottom = layout.getLineBottom(layout.lineCount - 1) + editor.totalPaddingTop
        val inBottomPadding = SIZE - BOTTOM_PADDING / 2f
        assertTrue(lastLineBottom < inBottomPadding)

        assertFalse(touchAt(editor, MotionEvent.ACTION_DOWN, x, inBottomPadding))
        assertFalse(touchAt(editor, MotionEvent.ACTION_UP, x, inBottomPadding))

        assertFalse(checkbox.isChecked)

        // A tap on the checkbox itself still toggles it.
        val onLine = layout.getLineTop(layout.lineCount - 1) + editor.totalPaddingTop + 1f
        assertTrue(touchAt(editor, MotionEvent.ACTION_UP, x, onLine))
        assertTrue(checkbox.isChecked)
    }

    private companion object {
        const val SIZE = 1000
        const val SECOND_LINE_START = 8
        const val BELOW_TEXT = 100
        const val TOP_PADDING = 200
        const val BOTTOM_PADDING = 400
    }
}
