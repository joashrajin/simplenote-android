package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The editor only keeps a [CenteredImageSpan] checkbox for the checklists around the visible area, so the icons of a
 * scrolled note move with the viewport while the saved markdown never changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextChecklistIconWindowTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun checklistsFarBelowTheViewportHaveNoIcon() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()

        assertTrue("Expected a note taller than the viewport", editor.height > 4 * scroll.height)
        val text = requireNotNull(editor.text)
        assertTrue(iconStarts(text).contains(firstChecklistStart(text)))
        assertFalse(iconStarts(text).contains(lastChecklistStart(text)))
    }

    @Test
    fun scrollingToTheBottomGivesEveryChecklistAnIconBack() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()

        scroll.scrollTo(0, editor.height - scroll.height)
        editor.updateChecklistIconWindow()

        val text = requireNotNull(editor.text)
        assertEquals(checklistStarts(text), iconStarts(text).sorted())
    }

    @Test
    fun movingTheIconWindowDoesNotChangeTheSavedMarkdown() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()
        val atTop = editor.plainTextContent

        scroll.scrollTo(0, editor.height - scroll.height)
        editor.updateChecklistIconWindow()

        assertEquals(atTop, editor.plainTextContent)
    }

    @Test
    fun togglingAChecklistOutsideTheWindowStillUpdatesStateAndNotifies() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()
        scroll.scrollTo(0, 0)
        editor.updateChecklistIconWindow()

        val text = requireNotNull(editor.text)
        val checkable = requireNotNull(text.getSpans(0, text.length, CheckableSpan::class.java).maxByOrNull {
            text.getSpanStart(it)
        })
        assertFalse(iconStarts(text).contains(text.getSpanStart(checkable)))

        var toggledCount = 0
        editor.setOnCheckboxToggledListener { toggledCount++ }
        checkable.onClick(editor)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, toggledCount)
        assertTrue(checkable.isChecked)
        assertTrue(editor.plainTextContent.contains("- [x] item ${CHECKLIST_COUNT - 1}"))
    }

    @Test
    fun typingInsideTheWindowAddsNoRelayoutAndKeepsTheIconSet() {
        val (_, editor) = editorInScrollView(CountingEditText(context))
        editor.processChecklists()
        idleIconWindow()

        val text = requireNotNull(editor.text)
        val iconsBefore = iconStarts(text).sorted()
        val relayoutsBeforeTyping = editor.fixLineSpacingCount
        val insertedAt = text.indexOf('\n', text.indexOf('\n') + 1)

        text.insert(insertedAt, "x")
        editor.processChecklists(insertedAt, 1)
        idleIconWindow()

        assertEquals(
            "Expected no full relayout for an edit inside the icon window",
            relayoutsBeforeTyping,
            editor.fixLineSpacingCount
        )
        assertEquals(iconsBefore.map { if (it >= insertedAt) it + 1 else it }, iconStarts(text).sorted())
    }

    @Test
    fun iconsAfterTheCursorAreExactlyTheChecklistsUpToTheWindowLimit() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()

        val text = requireNotNull(editor.text)
        val checklists = checklistStarts(text)
        val limit = iconWindowLimit(scroll, editor, text)
        editor.setSelection(checklists[2])
        editor.updateChecklistIconWindow()

        val icons = iconStarts(text).sorted()
        assertTrue("Expected the window to cut the note short", limit < checklists.last())
        assertEquals(checklists.takeWhile { it <= limit }, icons)
        assertEquals(checklists.filter { it in checklists[2]..limit }, icons.filter { it >= checklists[2] })
    }

    @Test
    fun scrollingToASavedPositionBeforeTheWindowEverRanDoesNotFail() {
        val scroll = NestedScrollView(context)
        val editor = SimplenoteEditText(context).withIconWindow()
        editor.setText(noteContent())
        scroll.addView(editor)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, HEIGHT)
        editor.processChecklists()
        assertNotNull("Expected a layout to scroll in", editor.layout)

        editor.scrollViewportTo(scroll, HEIGHT)
        editor.scrollViewportToOffset(scroll, requireNotNull(editor.text).length, false)
        idleIconWindow()

        assertTrue(requireNotNull(editor.text).getSpans(0, editor.length(), CenteredImageSpan::class.java).isNotEmpty())
    }

    @Test
    fun togglingAChecklistRunsTheIconWindowAgain() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()
        val text = requireNotNull(editor.text)
        val iconsBefore = iconStarts(text).size
        // An editor in a window would hear about this scroll, but a checklist now in view can still have no icon
        // when the window never got to run for it.
        scroll.scrollTo(0, editor.height - scroll.height)
        val checkable = requireNotNull(text.getSpans(0, text.length, CheckableSpan::class.java).minByOrNull {
            text.getSpanStart(it)
        })

        checkable.onClick(editor)
        idleIconWindow()

        assertTrue("Expected the checklists now in view to get their icons", iconStarts(text).size > iconsBefore)
    }

    @Test
    fun changingTheTextSizeRunsTheIconWindowAgain() {
        val (scroll, editor) = editorInScrollView(SimplenoteEditText(context))
        editor.processChecklists()
        idleIconWindow()
        val text = requireNotNull(editor.text)
        val iconsBefore = iconStarts(text).size
        scroll.scrollTo(0, editor.height - scroll.height)

        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        idleIconWindow()

        assertTrue("Expected the checklists now in view to get their icons", iconStarts(text).size > iconsBefore)
    }

    @Test
    fun aSmallMoveOfTheIconWindowDoesNotRebuildTheWholeLayout() {
        val (scroll, editor) = editorInScrollView(CountingEditText(context))
        editor.processChecklists()
        idleIconWindow()
        relayout(scroll)
        val layout = editor.layout
        val relayouts = editor.fixLineSpacingCount

        scroll.scrollTo(0, SMALL_MOVE)
        editor.updateChecklistIconWindow()
        scroll.scrollTo(0, 0)
        editor.updateChecklistIconWindow()

        assertEquals(relayouts, editor.fixLineSpacingCount)
        assertSame(layout, editor.layout)
    }

    @Test
    fun aBulkChangeOfIconsRebuildsTheLayoutOnce() {
        val (scroll, editor) = editorInScrollView(CountingEditText(context))
        editor.processChecklists()
        idleIconWindow()
        relayout(scroll)
        val relayouts = editor.fixLineSpacingCount
        val text = requireNotNull(editor.text)
        val iconsBefore = iconStarts(text).size

        scroll.scrollTo(0, requireNotNull(editor.layout).height)
        editor.updateChecklistIconWindow()

        assertTrue("Expected a bulk change", iconStarts(text).size - iconsBefore >= 64)
        assertEquals(relayouts + 1, editor.fixLineSpacingCount)
    }

    @Test
    fun theNoteOpeningStripsMostIconsAndRebuildsTheLayoutOnce() {
        val (_, editor) = editorInScrollView(CountingEditText(context))

        editor.processChecklists()
        idleIconWindow()

        assertEquals(1, editor.fixLineSpacingCount)
    }

    @Test
    fun openingAtASavedPositionRebuildsTheLayoutOnceAndAddsNoIconBack() {
        assertOpeningRebuildsTheLayoutOnceAndAddsNoIconBack { editor, scroll -> editor.scrollViewportTo(scroll, 0) }
    }

    @Test
    fun openingAtASearchMatchRebuildsTheLayoutOnceAndAddsNoIconBack() {
        assertOpeningRebuildsTheLayoutOnceAndAddsNoIconBack { editor, scroll ->
            editor.scrollViewportToOffset(scroll, 0, false)
        }
    }

    @Test
    fun growingTheViewportGivesTheNewlyVisibleChecklistsAnIcon() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = SimplenoteEditText(activity).withIconWindow()
        val scroll = NestedScrollView(activity)
        editor.setText(noteContent())
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, HEIGHT)
        assertTrue("Expected the editor to be attached", editor.isAttachedToWindow)
        editor.processChecklists()
        idleIconWindow()
        val text = requireNotNull(editor.text)
        val iconsBefore = iconStarts(text).size

        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4 * HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, 4 * HEIGHT)
        idleIconWindow()

        assertTrue("Expected more icons once the viewport grew", iconStarts(text).size > iconsBefore)
    }

    @Test
    fun togglingAChecklistThatLeftTheNoteDoesNotNotify() {
        val (_, editor) = editorInScrollView(SimplenoteEditText(context))
        var toggledCount = 0
        editor.setOnCheckboxToggledListener { toggledCount++ }
        val detached = CheckableSpan()

        detached.onClick(editor)
        idleIconWindow()

        assertEquals(0, toggledCount)
    }

    /** The note editor posts its scroll before it converts the checklists, so the scroll runs ahead of the update. */
    private fun assertOpeningRebuildsTheLayoutOnceAndAddsNoIconBack(
        scrollOnOpen: (SimplenoteEditText, NestedScrollView) -> Unit
    ) {
        val (scroll, editor) = editorInScrollView(CountingEditText(context))
        // Like the editor's layout. Without extra spacing fixLineSpacing() keeps the layout.
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        relayout(scroll)
        // Drop the update that building the editor queued: a note opens in an editor that is already idle.
        idleIconWindow()
        Handler(Looper.getMainLooper()).post { scrollOnOpen(editor, scroll) }
        editor.processChecklists()
        val text = requireNotNull(editor.text)
        var iconsAdded = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsAdded++
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )

        idleIconWindow()
        relayout(scroll)
        // Long enough for the hold on the icons to end.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        assertEquals("Icons added back after the scroll took them away", 0, iconsAdded)
        assertEquals(1, editor.fixLineSpacingCount)
        assertTrue("Expected the note to be cut short of its end", iconStarts(text).size < CHECKLIST_COUNT)
    }

    private fun relayout(scroll: NestedScrollView) {
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, HEIGHT)
    }

    private fun <T : SimplenoteEditText> editorInScrollView(editor: T): Pair<NestedScrollView, T> {
        val scroll = NestedScrollView(context)
        editor.withIconWindow().setText(noteContent())
        scroll.addView(editor)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, HEIGHT)
        return scroll to editor
    }

    /**
     * The editor is a direct child of the scroll view, so the offset of its top within the scroll view is zero and the
     * visible bottom is the scroll position plus the viewport height.
     */
    private fun iconWindowLimit(scroll: NestedScrollView, editor: SimplenoteEditText, text: Editable): Int {
        val viewportHeight = scroll.height
        val visibleBottom = scroll.scrollY - editor.top + viewportHeight
        return ChecklistIconWindow(editor.context)
            .limitOffset(editor.layout, visibleBottom, viewportHeight, text.length)
    }

    private fun idleIconWindow() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun noteContent(): String =
        (0 until CHECKLIST_COUNT).joinToString("\n") { "- [ ] item $it" }

    private fun iconStarts(text: Editable): List<Int> =
        text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }

    private fun checklistStarts(text: Editable): List<Int> =
        text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()

    private fun firstChecklistStart(text: Editable): Int = checklistStarts(text).first()

    private fun lastChecklistStart(text: Editable): Int = checklistStarts(text).last()

    private class CountingEditText(context: Context) : SimplenoteEditText(context) {
        var fixLineSpacingCount = 0
            private set

        override fun fixLineSpacing() {
            fixLineSpacingCount++
            super.fixLineSpacing()
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 200
        const val CHECKLIST_COUNT = 100
        const val SMALL_MOVE = 300
        const val LINE_SPACING_EXTRA = 4f
    }
}
