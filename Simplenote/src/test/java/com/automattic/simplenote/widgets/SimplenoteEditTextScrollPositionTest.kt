package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * A checkbox icon changes the height of its line, and TextView answers a new layout by scrolling to the cursor. Icons
 * come and go as the note is scrolled, so a focused editor must not take that for a reason to scroll back, while every
 * scroll that does follow the cursor still has to reach it.
 *
 * Each test runs twice: with every checklist keeping its icon, and with the window of icons the editor falls back to.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextScrollPositionTest(private val isWindowed: Boolean) {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private var drawnScrollY = 0

    @Test
    fun aScrollAwayFromTheCursorStaysWhereItIs() {
        val (scroll, editor) = focusedEditor()
        val before = icons(editor)

        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)
        val scrolled = scroll.scrollY
        settle(scroll)

        assertIconsArrivedAsScrolled(editor, before)
        assertEquals(scrolled, scroll.scrollY)
    }

    /** The icons of a large checklist change on most scroll events, the first while the cursor is still in view. */
    @Test
    fun aScrollThatStartsWithTheCursorInViewIsNotPulledBack() {
        val (scroll, editor) = focusedEditor()
        var position = 0

        touch(editor)
        repeat(STEPS) {
            position += HEIGHT / 3
            scroll.scrollTo(0, position)
            settle(scroll)
            assertEquals(position, scroll.scrollY)
        }
    }

    @Test
    fun aSearchMatchFarFromTheCursorStaysAtTheTop() {
        val (scroll, editor) = focusedEditor()
        val match = requireNotNull(editor.text).indexOf("plain 41")

        editor.scrollViewportToOffset(scroll, match, false)
        settle(scroll)

        val layout = requireNotNull(editor.layout)
        assertEquals(layout.getLineTop(layout.getLineForOffset(match)), scroll.scrollY)
    }

    @Test
    fun typingAfterScrollingAwayBringsTheCursorBackIntoView() {
        val (scroll, editor) = focusedEditor()
        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)
        settle(scroll)

        requireNotNull(editor.text).insert(editor.selectionEnd, "typed")
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /**
     * The window adds the icons above a far cursor while the scroll to it is under way, which moves the cursor further
     * down, so that scroll has to be aimed again.
     */
    @Test
    fun aCursorMovedFarAwayIsStillReachedWhenIconsArriveAboveIt() {
        val (scroll, editor) = focusedEditor()

        editor.setSelection(editor.length())
        settle(scroll)

        assertEquals("Every checklist above the cursor has its icon", LINES / 2, icons(editor))
        assertCursorInView(scroll, editor)
    }

    @Test
    fun aCursorThatMovesBeforeTheNewLayoutIsStillFollowed() {
        val (scroll, editor) = focusedEditor()
        leaveAnIconToAdd(scroll, editor)
        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)

        editor.updateChecklistIconWindow()
        editor.setSelection(2)
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /** As a screen reader or a mouse wheel scrolls, without touching the editor. */
    @Test
    fun aScrollWithoutATouchStaysOnceTheCursorWasReached() {
        val (scroll, editor) = focusedEditor()
        editor.setSelection(editor.length())
        settle(scroll)
        assertCursorInView(scroll, editor)

        scroll.scrollTo(0, 0)
        settle(scroll)

        assertEquals(0, scroll.scrollY)
    }

    /** No icon update has seen the cursor reached, so only the touch says the scroll to it is over. */
    @Test
    fun aSwipeRightAfterAFollowedCursorStays() {
        val (scroll, editor) = focusedEditor()
        followUnseenByTheWindow(scroll, editor)

        swipeTo(scroll, editor, HEIGHT)
        settle(scroll)

        assertEquals(HEIGHT, scroll.scrollY)
    }

    /** A forward delete changes the text at the cursor without moving it, so no selection change is reported. */
    @Test
    fun aForwardDeleteBeforeTheNewLayoutIsStillFollowed() {
        val (scroll, editor) = focusedEditor()
        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)

        editor.updateChecklistIconWindow()
        requireNotNull(editor.text).delete(0, 1)
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /** A search match can be scrolled to with a scroll to the cursor still pending, as on rotating with one open. */
    @Test
    fun aSearchScrollEndsAPendingFollow() {
        val (scroll, editor) = focusedEditor()
        followUnseenByTheWindow(scroll, editor)
        val match = requireNotNull(editor.text).indexOf("plain 41")

        // Animated, as the editor scrolls to search matches.
        editor.scrollViewportToOffset(scroll, match, true)
        settle(scroll)

        val layout = requireNotNull(editor.layout)
        assertEquals(layout.getLineTop(layout.getLineForOffset(match)), scroll.scrollY)
    }

    /** As the keyboard does, which pads the editor's parent and so shortens the scroll view. */
    @Test
    fun aViewportThatShrinksOverTheCursorBringsItBackIntoView() {
        val (scroll, editor) = focusedEditor()
        val layout = requireNotNull(editor.layout)
        editor.setSelection(layout.getLineStart(layout.getLineForVertical(HEIGHT - HEIGHT / 5)))
        settle(scroll)
        touch(editor)

        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /** A fling can bring the cursor into view just before the icons above it arrive and push it out again. */
    @Test
    fun aScrollThatBringsTheCursorIntoViewStaysAsIconsArriveAboveIt() {
        val (scroll, editor) = focusedEditor()
        editor.setSelection(requireNotNull(editor.layout).getLineStart(FAR_LINE))
        settle(scroll)
        swipeTo(scroll, editor, 0)
        settle(scroll)
        val before = icons(editor)

        putAtTheBottom(scroll, editor, FAR_LINE)
        val scrolled = scroll.scrollY
        assertCursorInView(scroll, editor)
        settle(scroll)

        assertIconsArrivedAsScrolled(editor, before)
        assertEquals(scrolled, scroll.scrollY)
    }

    /** A finger or a wheel can take a cursor that was in view out of it between an icon update and its frame. */
    @Test
    fun aScrollPastTheCursorBeforeTheNewLayoutStays() {
        val (scroll, editor) = focusedEditor()
        leaveAnIconToAdd(scroll, editor)
        editor.setSelection(requireNotNull(editor.layout).getLineStart(MIDDLE_LINE))
        settle(scroll)
        touch(editor)
        scroll.scrollTo(0, HEIGHT / 2)
        assertCursorInView(scroll, editor)

        editor.updateChecklistIconWindow()
        assertIconUpdateAskedForALayout(editor)
        scroll.scrollTo(0, HEIGHT * 2)
        settle(scroll)

        assertEquals(HEIGHT * 2, scroll.scrollY)
    }

    /** Up to Android 8.1 an icon change leaves no layout to judge the cursor by until the next pass. */
    @Test
    @Config(sdk = [27])
    fun aScrollPastTheCursorStaysWhereAnIconChangeDropsTheLayout() = aScrollPastTheCursorBeforeTheNewLayoutStays()

    /** As the editor sets a note again for a change from another device, restoring the saved position after. */
    @Test
    fun textSyncedInAboveTheCursorLeavesItInView() {
        val (scroll, editor) = focusedEditor()
        cursorOnTheBottomLine(scroll, editor)
        val saved = scroll.scrollY
        val line = editor.layout.getLineStart(BOTTOM_LINE)
        val word = editor.text.substring(line + 2, editor.layout.getLineEnd(BOTTOM_LINE) - 1)
        val content = "synced line\n".repeat(SYNCED_LINES) + editor.plainTextContent

        editor.setText(content)
        scroll.post { editor.scrollViewportTo(scroll, saved) }
        editor.setSelection(content.indexOf(word))
        editor.processChecklists()
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    @Test
    fun aCursorMovedJustBeforeAQueuedIconUpdateIsStillFollowed() {
        val (scroll, editor) = focusedEditor()
        leaveAnIconToAdd(scroll, editor)
        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)

        editor.setSelection(2)
        editor.updateChecklistIconWindow()
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    @Test
    fun enterOnTheBottomLineKeepsTheCursorInView() {
        val (scroll, editor) = focusedEditor()
        convertAsTheFragmentDoes(editor)
        val line = cursorOnTheBottomLine(scroll, editor)

        val before = icons(editor)

        requireNotNull(editor.text).insert(requireNotNull(editor.layout).getLineEnd(line) - 1, "\n- [ ] ")
        settle(scroll)

        assertTrue("Expected the icon window to move", icons(editor) > before)
        assertCursorInView(scroll, editor)
    }

    @Test
    fun undoAtTheEndOfALongChecklistKeepsTheCursorInView() {
        val (scroll, editor) = longChecklistAfterEnterNearTheEnd()

        editor.onTextContextMenuItem(android.R.id.undo)
        drawTheFrameBeforeTheIconUpdate(scroll)
        settle(scroll)

        assertEquals(LONG_LINES, checkboxes(editor))
        assertCursorInView(scroll, editor)
    }

    @Test
    fun redoAtTheEndOfALongChecklistKeepsTheCursorInView() {
        val (scroll, editor) = longChecklistAfterEnterNearTheEnd()
        editor.onTextContextMenuItem(android.R.id.undo)
        settle(scroll)

        editor.onTextContextMenuItem(android.R.id.redo)
        drawTheFrameBeforeTheIconUpdate(scroll)
        settle(scroll)

        assertEquals(LONG_LINES + 1, checkboxes(editor))
        assertCursorInView(scroll, editor)
    }

    @Test
    fun theChecklistButtonOnTheBottomLineKeepsTheCursorInView() {
        val (scroll, editor) = focusedEditor((1..LINES).joinToString("\n") {
            if (it % 2 == 0 && it != BOTTOM_LINE + 1) "- [ ] item $it" else "plain $it"
        })
        convertAsTheFragmentDoes(editor)
        cursorOnTheBottomLine(scroll, editor)

        editor.insertChecklist()
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /** The scroll view keeps a touch to itself while it is scrolling, so the editor hears nothing of this one. */
    @Test
    fun aTouchThatStopsAScrollToTheCursorEndsIt() {
        val (scroll, editor) = focusedEditor()
        followUnderWay(scroll, editor)

        press(scroll, WIDTH / 2f)
        scroll.scrollTo(0, HEIGHT)
        settle(scroll)

        assertEquals(HEIGHT, scroll.scrollY)
        assertStaysAsTheViewportShrinks(scroll)
    }

    /** The touch can land after an icon update has asked for the layout that would aim the scroll again. */
    @Test
    fun aTouchCancelsAScrollToTheCursorThatWaitsForItsLayout() {
        val (scroll, editor) = focusedEditor()
        leaveAnIconToAdd(scroll, editor)
        followUnderWay(scroll, editor)
        // Part of the way there, where the icon window has more to do.
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        scroll.computeScroll()
        editor.updateChecklistIconWindow()
        assertIconUpdateAskedForALayout(editor)

        press(scroll, WIDTH / 2f)
        val stopped = scroll.scrollY
        settle(scroll)

        assertEquals(stopped, scroll.scrollY)
        assertStaysAsTheViewportShrinks(scroll)
    }

    @Test
    fun aTouchBesideTheEditorEndsAScrollToTheCursor() {
        val (scroll, editor) = focusedEditor()
        followUnseenByTheWindow(scroll, editor)

        press(scroll, 2f)
        scroll.scrollTo(0, HEIGHT)
        settle(scroll)

        assertEquals(HEIGHT, scroll.scrollY)
        assertStaysAsTheViewportShrinks(scroll)
    }

    /** A wheel beside the text reaches the outer scroll view. */
    @Test
    fun aWheelBesideTheTextEndsAScrollToTheCursor() {
        val (scroll, editor) = focusedEditor()
        followUnseenByTheWindow(scroll, editor)

        turnWheel(scroll)
        scroll.scrollTo(0, HEIGHT)
        settle(scroll)

        assertEquals(HEIGHT, scroll.scrollY)
        assertStaysAsTheViewportShrinks(scroll)
    }

    /** A wheel over the text reaches the editor, and then the inner scroll view, which scrolls the outer one. */
    @Test
    fun aWheelOverTheTextEndsAScrollToTheCursor() {
        val (scroll, editor) = focusedEditor()
        followUnseenByTheWindow(scroll, editor)

        turnWheel(editor)
        scroll.scrollTo(0, HEIGHT)
        settle(scroll)

        assertEquals(HEIGHT, scroll.scrollY)
        assertStaysAsTheViewportShrinks(scroll)
    }

    /** As the keyboard changing height while the note is scrolled away from the cursor. */
    @Test
    fun aResizeAlongsideAnIconLayoutDoesNotPullTheEditorBack() {
        val (scroll, editor) = focusedEditor()
        leaveAnIconToAdd(scroll, editor)
        swipeTo(scroll, editor, requireNotNull(editor.layout).height / 2)
        val scrolled = scroll.scrollY

        editor.updateChecklistIconWindow()
        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT - HEIGHT / 10)
        settle(scroll)

        assertEquals(scrolled, scroll.scrollY)
    }

    /** No icon changes here, so nothing but the editor itself can bring the cursor back over the keyboard. */
    @Test
    fun aViewportThatShrinksOverTheCursorOfAPlainNoteBringsItBackIntoView() {
        val (scroll, editor) = focusedEditor((1..LINES).joinToString("\n") { "plain $it" })
        cursorOnTheBottomLine(scroll, editor)
        touch(editor)

        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    /** A scroll without a touch, as an accessibility service makes, once the scroll to the cursor is over. */
    @Test
    fun aViewportThatShrinksAfterTheCursorWasReachedAndLeftStaysWhereItIs() {
        val (scroll, editor) = focusedEditor()
        editor.setSelection(editor.length())
        settle(scroll)
        assertCursorInView(scroll, editor)
        scroll.scrollTo(0, 0)
        settle(scroll)

        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)

        assertEquals(0, scroll.scrollY)
    }

    private fun focusedEditor(content: String = checklistNote()): Pair<NestedScrollView, SimplenoteEditText> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        // The note editor's own layout: two nested scroll views, side padding and the tag row.
        val scroll = activity.layoutInflater.inflate(R.layout.fragment_note_editor, null) as NestedScrollView
        val editor = scroll.findViewById<SimplenoteEditText>(R.id.note_content)
        if (isWindowed) editor.withIconWindow()
        editor.setText(content)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        idle()
        editor.processChecklists()
        idle()
        editor.requestFocus()
        editor.setSelection(0)
        settle(scroll)
        assertEquals(0, scroll.scrollY)
        if (isWindowed) {
            assertTrue("Expected the window to hold icons back", !content.contains('[') || icons(editor) < LINES / 2)
        } else {
            assertEquals("Expected every checklist to have its icon", checkboxes(editor), icons(editor))
        }
        return scroll to editor
    }

    /** With the window, a scroll brings icons with it. Otherwise they are all there to begin with. */
    private fun assertIconsArrivedAsScrolled(editor: SimplenoteEditText, before: Int) {
        if (isWindowed) {
            assertTrue("Expected the window to give icons", icons(editor) > before)
        } else {
            assertEquals(checkboxes(editor), icons(editor))
        }
    }

    private fun assertIconUpdateAskedForALayout(editor: SimplenoteEditText) {
        assertTrue("Expected the icon update to ask for a layout", editor.isLayoutRequested)
    }

    /** With every icon kept, an update has none to add unless a checkbox has lost its own. */
    private fun leaveAnIconToAdd(scroll: NestedScrollView, editor: SimplenoteEditText) {
        if (isWindowed) return
        val text = requireNotNull(editor.text)
        val last = text.getSpans(0, text.length, CenteredImageSpan::class.java).maxByOrNull { text.getSpanStart(it) }
        text.removeSpan(requireNotNull(last))
        settle(scroll)
    }

    /** The editor brings the cursor back into a smaller viewport only while it still follows it. */
    private fun assertStaysAsTheViewportShrinks(scroll: NestedScrollView) {
        val scrolled = scroll.scrollY
        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)
        assertEquals(scrolled, scroll.scrollY)
    }

    private fun checklistNote() = (1..LINES).joinToString("\n") { if (it % 2 == 0) "- [ ] item $it" else "plain $it" }

    /** Moves the cursor to the end and scrolls there, before any icon update has seen it arrive. */
    private fun followUnseenByTheWindow(scroll: NestedScrollView, editor: SimplenoteEditText) {
        editor.setSelection(editor.length())
        repeat(FRAMES) {
            scroll.viewTreeObserver.dispatchOnPreDraw()
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            scroll.computeScroll()
        }
        assertTrue("Expected a scroll to the cursor", scroll.scrollY > 0)
    }

    /** A drag starts with a touch on the editor, which the scroll view then takes over. */
    private fun touch(editor: SimplenoteEditText) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(now, now, action, 1f, 1f, 0)
            editor.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun swipeTo(scroll: NestedScrollView, editor: SimplenoteEditText, y: Int) {
        touch(editor)
        scroll.scrollTo(0, y)
    }

    /**
     * Draws frames as the screen does, which Robolectric does not do by itself: TextView follows the cursor just before
     * one is drawn, listeners hear of a scroll as it is drawn, and a smooth scroll moves as frames compute it.
     */
    private fun settle(scroll: NestedScrollView) = repeat(FRAMES) {
        idle()
        scroll.viewTreeObserver.dispatchOnPreDraw()
        if (scroll.scrollY != drawnScrollY) {
            drawnScrollY = scroll.scrollY
            val listeners = ViewTreeObserver::class.java.getDeclaredMethod("dispatchOnScrollChanged")
            listeners.apply { isAccessible = true }.invoke(scroll.viewTreeObserver)
        }
        scroll.computeScroll()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun icons(editor: SimplenoteEditText): Int {
        val text = requireNotNull(editor.text)
        return text.getSpans(0, text.length, CenteredImageSpan::class.java).size
    }

    /** Where the top of the editor's first line is in the scroll view's content. */
    private fun textTop(scroll: NestedScrollView, editor: SimplenoteEditText): Int {
        var top = editor.totalPaddingTop
        var view: View = editor
        while (view !== scroll) {
            top += view.top
            view = view.parent as View
        }
        return top
    }

    private fun assertCursorInView(scroll: NestedScrollView, editor: SimplenoteEditText) {
        val layout = requireNotNull(editor.layout)
        val line = layout.getLineForOffset(editor.selectionEnd)
        val top = textTop(scroll, editor) + layout.getLineTop(line) - scroll.scrollY
        val bottom = textTop(scroll, editor) + layout.getLineBottom(line) - scroll.scrollY
        assertTrue("Cursor line at $top..$bottom of ${scroll.height}", top >= 0 && bottom <= scroll.height)
    }

    /** Scrolls so that {@code line} ends at the bottom of the viewport. */
    private fun putAtTheBottom(scroll: NestedScrollView, editor: SimplenoteEditText, line: Int) {
        scroll.scrollTo(0, textTop(scroll, editor) + requireNotNull(editor.layout).getLineBottom(line) - scroll.height)
    }

    /** The cursor at the end of a checklist line that ends at the bottom of the viewport, with its frames drawn. */
    private fun cursorOnTheBottomLine(scroll: NestedScrollView, editor: SimplenoteEditText): Int {
        val line = BOTTOM_LINE
        editor.setSelection(requireNotNull(editor.layout).getLineEnd(line) - 1)
        settle(scroll)
        putAtTheBottom(scroll, editor, line)
        settle(scroll)
        putAtTheBottom(scroll, editor, line)
        settle(scroll)
        assertCursorInView(scroll, editor)
        return line
    }

    /** Converts after each change as the note editor's text watcher does. */
    private fun convertAsTheFragmentDoes(editor: SimplenoteEditText) {
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                editor.removeTextChangedListener(this)
                editor.processChecklists(start, count)
                editor.addTextChangedListener(this)
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun longChecklistAfterEnterNearTheEnd(): Pair<NestedScrollView, SimplenoteEditText> {
        val (scroll, editor) = focusedEditor((1..LONG_LINES).joinToString("\n") { "- [ ] item $it" })
        typeAsTheFragmentDoes(editor)
        editor.setSelection(requireNotNull(editor.layout).getLineEnd(LONG_LINES - 5) - 1)
        settle(scroll)
        requireNotNull(editor.text).insert(editor.selectionEnd, "\n")
        settle(scroll)
        assertEquals(LONG_LINES + 1, checkboxes(editor))
        assertCursorInView(scroll, editor)
        return scroll to editor
    }

    private fun checkboxes(editor: SimplenoteEditText): Int {
        val text = requireNotNull(editor.text)
        return text.getSpans(0, text.length, CheckableSpan::class.java).size
    }

    /**
     * An undo or redo replaces the whole note, so it has no icons and is shorter until the icon update runs. On a
     * device a frame is drawn before that: the scroll view clamps its scroll, and the cursor is in view there.
     */
    private fun drawTheFrameBeforeTheIconUpdate(scroll: NestedScrollView) {
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(scroll.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(scroll.height, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, scroll.measuredWidth, scroll.measuredHeight)
        scroll.viewTreeObserver.dispatchOnPreDraw()
    }

    /** Continues and converts checklists outside undo and redo, as the note editor does. */
    private fun typeAsTheFragmentDoes(editor: SimplenoteEditText) {
        editor.processChecklistsOutsideUndoHistory()
        val typing = ChecklistTyping(editor)
        editor.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) =
                typing.onTextChanged(this, start, count)

            override fun afterTextChanged(editable: Editable) = typing.afterTextChanged(editable)
        })
    }

    /** Starts the smooth scroll to a cursor moved far away, and leaves it running. */
    private fun followUnderWay(scroll: NestedScrollView, editor: SimplenoteEditText) {
        editor.setSelection(editor.length())
        scroll.viewTreeObserver.dispatchOnPreDraw()
    }

    private fun turnWheel(view: View) {
        val wheel = MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_VSCROLL, WHEEL_UP) }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(MotionEvent.PointerProperties()), arrayOf(wheel),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        view.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    private fun press(view: View, x: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, x, HEIGHT / 2f, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "windowed={0}")
        fun modes() = listOf(false, true)

        const val LINES = 90
        const val LONG_LINES = 1000
        const val WIDTH = 400
        const val HEIGHT = 300
        const val STEPS = 8
        const val FRAMES = 10
        const val BOTTOM_LINE = 21
        const val MIDDLE_LINE = 8
        const val FAR_LINE = 61
        const val SYNCED_LINES = 8
        const val WHEEL_UP = 1f
    }
}
