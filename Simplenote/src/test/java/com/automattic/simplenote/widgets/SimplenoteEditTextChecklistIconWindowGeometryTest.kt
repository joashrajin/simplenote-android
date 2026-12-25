package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * A checkbox icon is taller than the text line it replaces. The icon window takes the icons of the checklists below the
 * visible area away, so the layout of a note is the one a scroll position was measured in only while the checklists
 * above that position have their icons. Scrolling to a position computed before the window caught up lands on other
 * content, which is why the editor scrolls itself: it gives the checklists above the target their icons first.
 *
 * The editor sits in a window here, so the layout passes run when the main looper does, the way they do in the app.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextChecklistIconWindowGeometryTest {
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun withoutTheIconsAScrollTargetMeasuredAtTheTopMovesWhenTheyArrive() {
        val (scroll, editor) = attachedEditor()
        val target = checklist(editor, TARGET)

        val before = lineTop(editor, target)
        scroll.scrollTo(0, before)
        editor.updateChecklistIconWindow()
        relayoutAndIdle()

        assertNotEquals("Expected the icons arriving above the target to move it", before, lineTop(editor, target))
    }

    @Test
    fun scrollingToAnOffsetLandsOnTheLineItHasWithEveryIconEvenBeforeALayoutPass() {
        val (scroll, editor) = attachedEditor()
        val target = checklist(editor, TARGET)
        val withEveryIcon = withEveryIcon()

        editor.scrollViewportToOffset(scroll, target, false)
        scroll.scrollTo(0, withEveryIcon)
        assertTrue("Expected the scroll view to clamp what it has not laid out", scroll.scrollY < withEveryIcon)
        relayoutAndIdle()

        assertEquals(withEveryIcon, scroll.scrollY)
        assertEquals(withEveryIcon, lineTop(editor, target))
    }

    @Test
    fun scrollingToAnOffsetLandsOnItWhenAFewIconsWrapTheLinesAboveDifferently() {
        assertLandsOnAnItemBelowRewrappedLines(NEAR_ITEM)
    }

    @Test
    fun scrollingToAnOffsetLandsOnItWhenABulkOfIconsWrapsTheLinesAboveDifferently() {
        assertLandsOnAnItemBelowRewrappedLines(FAR_ITEM)
    }

    @Test
    fun scrollingToAnOffsetLandsOnItWhenTheWindowHasJustDroppedTheLayout() {
        val (scroll, editor) = attachedEditorWithADroppedLayoutAtTheTop()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)

        editor.scrollViewportToOffset(scroll, target, false)
        val last = checklist(editor, CHECKLIST_COUNT - 1)
        assertFalse("Expected no icon past the target, to be taken away again", iconStarts(text).contains(last))
        // A window update before the scroll gets there, as the scroll listener reports during a smooth scroll.
        layOut(scroll)
        editor.updateChecklistIconWindow()
        assertTrue("Expected the hold to last until the scroll", iconStarts(text).contains(target))
        relayoutAndIdle()

        assertEquals(lineTop(editor, target), scroll.scrollY)
    }

    @Test
    fun scrollingBackToAnOffsetWithoutALayoutLandsOnItAndKeepsTheIconsOnScreen() {
        val (scroll, editor) = attachedEditor()
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        relayoutAndIdle()
        scroll.scrollTo(0, requireNotNull(editor.layout).height)
        editor.updateChecklistIconWindow()
        relayoutAndIdle()
        val text = requireNotNull(editor.text)
        val onScreen = checklist(editor, CHECKLIST_COUNT - 1)
        val target = checklist(editor, EARLY_TARGET)
        editor.fixLineSpacing()
        assertNull("Expected no layout", editor.layout)

        editor.scrollViewportToOffset(scroll, target, false)
        assertTrue("Expected the icons on screen to stay until the scroll", iconStarts(text).contains(onScreen))
        relayoutAndIdle()

        assertEquals(lineTop(editor, target), scroll.scrollY)
    }

    @Test
    fun aTapWhileTheLayoutIsDroppedPlacesTheCursorWhereItLands() {
        val (_, editor) = attachedEditorWithADroppedLayoutAtTheTop()
        editor.setSelection(editor.length())

        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val event = MotionEvent.obtain(now, now, action, editor.width / 2f, editor.compoundPaddingTop + 1f, 0)
            editor.dispatchTouchEvent(event)
            event.recycle()
        }

        val firstLineEnd = editor.text.toString().indexOf('\n')
        assertTrue("The cursor is at ${editor.selectionEnd}", editor.selectionEnd in 0..firstLineEnd)
    }

    /** At the top of a long note, just after the window has taken the icons below it away and rebuilt the layout. */
    private fun attachedEditorWithADroppedLayoutAtTheTop(): Pair<NestedScrollView, SimplenoteEditText> {
        val (scroll, editor) = attachedEditor()
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        relayoutAndIdle()
        scroll.scrollTo(0, requireNotNull(editor.layout).height)
        editor.updateChecklistIconWindow()
        relayoutAndIdle()
        scroll.scrollTo(0, 0)
        editor.updateChecklistIconWindow()
        assertNull("Expected the bulk change to have dropped the layout", editor.layout)
        return scroll to editor
    }

    private fun layOut(scroll: NestedScrollView) {
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(scroll.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(scroll.height, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(scroll.left, scroll.top, scroll.right, scroll.bottom)
    }

    @Test
    fun scrollingToASavedPositionLandsOnItEvenBeforeALayoutPass() {
        val (scroll, editor) = attachedEditor()
        val withEveryIcon = withEveryIcon()

        editor.scrollViewportTo(scroll, withEveryIcon)
        relayoutAndIdle()

        assertEquals(withEveryIcon, scroll.scrollY)
        assertEquals(withEveryIcon, lineTop(editor, checklist(editor, TARGET)))
    }

    @Test
    fun theHoldEndsWhenTheWindowGetsToTheTarget() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)

        editor.scrollViewportToOffset(scroll, target, false)
        relayoutAndIdle(Duration.ofMillis(200))
        assertEquals(lineTop(editor, target), scroll.scrollY)
        editor.updateChecklistIconWindow() // the scroll listener, which a unit test window never reports
        assertTrue(iconStarts(text).contains(target))
        scroll.scrollTo(0, 0)
        editor.updateChecklistIconWindow()

        assertFalse("Expected the hold to end with the scroll", iconStarts(text).contains(target))
    }

    @Test
    fun theHoldEndsAfterASecondWhenTheScrollIsInterrupted() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)

        editor.scrollViewportToOffset(scroll, target, false)
        scrollBackToTheTopRightAfterTheScroll(scroll)
        relayoutAndIdle(Duration.ofMillis(300))
        assertEquals(0, scroll.scrollY)
        assertTrue("Expected the hold to keep the icons", iconStarts(text).contains(target))
        relayoutAndIdle(Duration.ofMillis(1_000))

        assertFalse(iconStarts(text).contains(target))
    }

    @Test
    fun aSavedPositionHoldEndsAfterASecondWhenTheWindowNeverReachesIt() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)

        editor.scrollViewportTo(scroll, withEveryIcon())
        relayoutAndIdle(Duration.ofMillis(60))
        scroll.scrollTo(0, 0)
        relayoutAndIdle(Duration.ofMillis(300))
        assertTrue("Expected the hold to keep the icons", iconStarts(text).contains(target))
        relayoutAndIdle(Duration.ofMillis(1_000))

        assertFalse(iconStarts(text).contains(target))
    }

    @Test
    fun theHoldStillCoversAScrollThatStartsLaterThanTheHoldLasts() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)

        editor.scrollViewportToOffset(scroll, target, true)
        // The main thread is busy for longer than the hold before the scroll gets its turn.
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
        relayoutAndIdle()
        assertEquals("A smooth scroll does not move on its own in a unit test", 0, scroll.scrollY)
        editor.updateChecklistIconWindow()

        assertTrue("Expected the hold to last while the scroll is on its way", iconStarts(text).contains(target))
    }

    @Test
    fun theHoldStartsOnceItsIconsAreThereHoweverLongThatTakes() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)
        var slow = true
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    if (slow && what is CenteredImageSpan) {
                        slow = false
                        ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
                    }
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )

        editor.scrollViewportToOffset(scroll, target, true)
        assertFalse("Expected the hold to have added icons", slow)
        relayoutAndIdle()
        editor.updateChecklistIconWindow()

        assertTrue("Expected the hold to last while the scroll is on its way", iconStarts(text).contains(target))
    }

    @Test
    fun typingEndsTheHold() {
        val (scroll, editor) = attachedEditor()
        val text = requireNotNull(editor.text)
        val target = checklist(editor, TARGET)
        editor.scrollViewportToOffset(scroll, target, false)
        scrollBackToTheTopRightAfterTheScroll(scroll)
        relayoutAndIdle(Duration.ofMillis(100))
        assertTrue(iconStarts(text).contains(target))

        text.insert(0, "x")
        editor.processChecklists(0, 1)
        relayoutAndIdle(Duration.ofMillis(100))

        assertFalse(iconStarts(text).contains(target + 1))
    }

    /** The user taking the scroll away before the window had a chance to see it arrive. */
    private fun scrollBackToTheTopRightAfterTheScroll(scroll: NestedScrollView) {
        scroll.post { scroll.scrollTo(0, 0) }
    }

    /** Without a scrolling ancestor every checklist keeps its icon, which is the layout a position is judged by. */
    private fun withEveryIcon(): Int {
        val context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
        val editor = SimplenoteEditText(context)
        editor.layoutParams = ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT)
        editor.setText(noteContent())
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        editor.layout(0, 0, WIDTH, editor.measuredHeight)
        editor.processChecklists()
        shadowOf(Looper.getMainLooper()).idle()
        return lineTop(editor, checklist(editor, TARGET))
    }

    // Up to Android 8.1 a partial reflow drops the line spacing of its last line, so only a fresh layout can be read.
    @Test
    @Config(sdk = [27])
    fun scrollingToAnOffsetLandsOnItAfterAFewIconsOnAndroid81() {
        assertLandsOnAnItemBelowRewrappedLines(NEAR_ITEM)
    }

    @Test
    @Config(sdk = [27])
    fun scrollingToAnOffsetLandsOnItAfterABulkOfIconsOnAndroid81() {
        assertLandsOnAnItemBelowRewrappedLines(FAR_ITEM)
    }

    /** Some items of a note with many item lengths take one line more with their icon than without it. */
    private fun assertLandsOnAnItemBelowRewrappedLines(item: Int) {
        val (scroll, editor) = attachedEditor(variedNoteContent(), WRAPPING_WIDTH)
        // As in the editor's layout: with extra line spacing a bulk change of icons drops the layout.
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        relayoutAndIdle()
        val target = checklist(editor, item)
        val lineBefore = requireNotNull(editor.layout).getLineForOffset(target)

        editor.scrollViewportToOffset(scroll, target, false)
        relayoutAndIdle()

        val lineAfter = requireNotNull(editor.layout).getLineForOffset(target)
        assertNotEquals("Expected the icons to wrap the lines above the target differently", lineBefore, lineAfter)
        assertEquals(lineTop(editor, target), scroll.scrollY)
    }

    private fun attachedEditor(
        content: String = noteContent(),
        width: Int = WIDTH
    ): Pair<NestedScrollView, SimplenoteEditText> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val scroll = NestedScrollView(activity)
        val editor = SimplenoteEditText(activity)
        editor.setText(content)
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(width, HEIGHT))
        editor.processChecklists()
        relayoutAndIdle()
        assertTrue("Expected the editor to be attached", editor.isAttachedToWindow)
        return scroll to editor
    }

    private fun relayoutAndIdle(time: Duration = Duration.ofMillis(100)) {
        shadowOf(Looper.getMainLooper()).idleFor(time)
    }

    private fun noteContent(): String = (0 until CHECKLIST_COUNT).joinToString("\n") { "- [ ] item $it" }

    private fun variedNoteContent(): String = (0 until VARIED_COUNT).joinToString("\n") { item ->
        val length = 3 + item * 7 % WORDS.size
        "- [ ] " + (0 until length).joinToString(" ") { WORDS[(item + it * 5) % WORDS.size] }
    }

    private fun checklist(editor: SimplenoteEditText, index: Int): Int {
        val text: Editable = requireNotNull(editor.text)
        return text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()[index]
    }

    private fun lineTop(editor: SimplenoteEditText, offset: Int): Int {
        val layout = requireNotNull(editor.layout)
        return layout.getLineTop(layout.getLineForOffset(offset))
    }

    private fun iconStarts(text: Editable): List<Int> =
        text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }

    private companion object {
        const val WIDTH = 300
        const val HEIGHT = 200
        const val CHECKLIST_COUNT = 100
        const val TARGET = 92
        const val EARLY_TARGET = 10
        const val WRAPPING_WIDTH = 360
        const val VARIED_COUNT = 200
        const val NEAR_ITEM = 40
        const val FAR_ITEM = 150
        const val LINE_SPACING_EXTRA = 2f
        val WORDS = listOf("buy", "milk", "and", "call", "the", "plumber", "about", "a", "leak", "today", "please")
    }
}
