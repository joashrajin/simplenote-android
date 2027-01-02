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
import org.robolectric.annotation.GraphicsMode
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
        val editor = SimplenoteEditText(context)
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
    fun theNoteOpeningAttachesOnlyInitialViewportIconsAndRebuildsTheLayoutOnce() {
        val (scroll, editor) = editorInScrollView(CountingEditText(context))
        val text = requireNotNull(editor.text)
        var iconsRemoved = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsRemoved++
                }

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )

        editor.processChecklists()
        idleIconWindow()

        assertEquals("Expected zero off-screen icon removals on open", 0, iconsRemoved)
        assertEquals(1, editor.fixLineSpacingCount)
        val limit = iconWindowLimit(scroll, editor, text)
        assertEquals(checklistStarts(text).takeWhile { it <= limit }, iconStarts(text).sorted())
        assertTrue("Expected off-screen checklists to stay without icons", iconStarts(text).size < CHECKLIST_COUNT)
    }

    @Test
    fun openingBeforeFirstLayoutGivesTheFirstScreenItsIconsAndTrimsThemOnceLaidOut() {
        val scroll = NestedScrollView(context)
        val editor = CountingEditText(context)
        editor.setText(noteContent())
        scroll.addView(editor)
        val text = requireNotNull(editor.text)
        var iconsRemoved = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsRemoved++
                }

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )

        editor.processChecklistsOutsideUndoHistory()
        idleIconWindow()
        assertEquals("Every checklist is converted", CHECKLIST_COUNT, checklistStarts(text).size)
        val before = iconStarts(text).sorted()
        val screenLines = context.resources.displayMetrics.heightPixels / editor.lineHeight
        assertTrue("Expected icons for a whole display of lines, got ${before.size}", before.size > screenLines)
        assertTrue("Expected no icons far past the display", before.size < CHECKLIST_COUNT)
        assertEquals(checklistStarts(text).take(before.size), before)

        relayout(scroll)
        idleIconWindow()

        val limit = iconWindowLimit(scroll, editor, text)
        assertEquals(checklistStarts(text).takeWhile { it <= limit }, iconStarts(text).sorted())
        assertEquals("Expected only the surplus to be taken away", before.size - iconStarts(text).size, iconsRemoved)
        assertEquals(0, editor.fixLineSpacingCount)
        assertTrue("Expected visible icons after layout", iconStarts(text).isNotEmpty())
        assertTrue("Expected off-screen checklists to stay without icons", iconStarts(text).size < CHECKLIST_COUNT)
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
    fun openingAtANonZeroSavedPositionLandsOnTheTargetWithoutAddingIconsBackAfterScroll() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = CountingEditText(activity)
        val scroll = NestedScrollView(activity)
        editor.setText(noteContent())
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        relayout(scroll)
        idleIconWindow()
        val targetScrollY = HEIGHT * 2
        Handler(Looper.getMainLooper()).post { editor.scrollViewportTo(scroll, targetScrollY) }
        editor.processChecklists()

        idleIconWindow()
        relayout(scroll)
        val text = requireNotNull(editor.text)
        var iconsAddedAfterScroll = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsAddedAfterScroll++
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        assertEquals(targetScrollY, scroll.scrollY)
        assertEquals("Icons added back after the saved-position scroll", 0, iconsAddedAfterScroll)
        assertTrue(
            "Expected off-screen checklists below viewport to stay without icons",
            iconStarts(text).size < CHECKLIST_COUNT
        )
        controller.pause().stop().destroy()
        idleIconWindow()
    }

    @Test
    fun openingAtANonZeroSearchMatchLandsOnTheTargetLineWithoutAddingIconsBackAfterScroll() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = CountingEditText(activity)
        val scroll = NestedScrollView(activity)
        editor.setText(noteContent())
        editor.setLineSpacing(LINE_SPACING_EXTRA, 1f)
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        relayout(scroll)
        idleIconWindow()
        var targetOffset = 0
        Handler(Looper.getMainLooper()).post {
            targetOffset = checklistStarts(requireNotNull(editor.text))[40]
            editor.scrollViewportToOffset(scroll, targetOffset, false)
        }
        editor.processChecklists()

        idleIconWindow()
        relayout(scroll)
        editor.updateChecklistIconWindow()
        val text = requireNotNull(editor.text)
        var iconsAddedAfterScroll = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsAddedAfterScroll++
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

                override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        val layout = requireNotNull(editor.layout)
        val expectedTop = layout.getLineTop(layout.getLineForOffset(targetOffset))
        assertEquals(expectedTop, scroll.scrollY)
        assertEquals("Icons added back after the search-match scroll", 0, iconsAddedAfterScroll)
        assertTrue("Expected icons up to the target offset", iconStarts(text).contains(targetOffset))
        assertTrue(
            "Expected off-screen checklists below viewport to stay without icons",
            iconStarts(text).size < CHECKLIST_COUNT
        )
        controller.pause().stop().destroy()
        idleIconWindow()
    }

    @Test
    fun typingOneChecklistUnderALayoutDoesNotRebuildIt() {
        val (_, editor) = editorInScrollView(CountingEditText(context), "first\nsecond")

        requireNotNull(editor.text).insert(0, "- [ ] ")
        editor.processChecklists()
        idleIconWindow()

        assertEquals(1, iconStarts(requireNotNull(editor.text)).size)
        assertEquals(0, editor.fixLineSpacingCount)
    }

    /** Native graphics, for lines that are lower than an icon. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun restoringASavedPositionBeforeTheFirstIconUpdateDoesNotJumpToTheCursor() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = SimplenoteEditText(activity)
        val scroll = NestedScrollView(activity)
        // Lines lower than an icon, so that giving icons and taking them away changes the height of the layout.
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, LOWER_THAN_AN_ICON_SP)
        editor.setText((0 until 2 * CHECKLIST_COUNT).joinToString("\n") { "- [ ] item $it" })
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        editor.processChecklistsOutsideUndoHistory()
        assertTrue(editor.requestFocus())
        editor.setSelection(checklistStarts(requireNotNull(editor.text))[85] + 2)
        val target = HEIGHT * 16
        // The first layout and draw scroll to the cursor. The restoring scroll then runs ahead of the icon update
        // that the layout asked for, and the next layout ahead of that scroll.
        relayout(scroll)
        editor.viewTreeObserver.dispatchOnPreDraw()
        editor.scrollViewportTo(scroll, target)
        relayout(scroll)
        idleIconWindow()
        relayout(scroll)
        // The hold ends and the surplus icons go. A scroll to the cursor is a smooth one, which frames compute.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        relayout(scroll)
        editor.viewTreeObserver.dispatchOnPreDraw()
        repeat(FRAMES) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            scroll.computeScroll()
        }

        assertEquals(target, scroll.scrollY)
        controller.pause().stop().destroy()
        idleIconWindow()
    }

    @Test
    fun growingTheViewportGivesTheNewlyVisibleChecklistsAnIcon() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = SimplenoteEditText(activity)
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

    @Test
    fun benchmarkOpeningLargeChecklistNote() {
        val content = (0 until BENCHMARK_CHECKLIST_COUNT).joinToString("\n") { "- [ ] item $it" }

        // Warmup
        repeat(2) {
            val (_, warmupEditor) = editorInScrollView(CountingEditText(context), content)
            warmupEditor.processChecklistsOutsideUndoHistory()
            idleIconWindow()
        }

        val iterations = 5
        var totalElapsedMs = 0.0
        var lastCreated = 0
        var lastRemoved = 0
        var lastFixLineSpacing = 0
        var lastFinalIcons = 0

        repeat(iterations) {
            val (_, editor) = editorInScrollView(CountingEditText(context), content)
            val text = requireNotNull(editor.text)
            var created = 0
            var removed = 0
            text.setSpan(
                object : SpanWatcher {
                    override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                        if (what is CenteredImageSpan) created++
                    }

                    override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                        if (what is CenteredImageSpan) removed++
                    }

                    override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
                },
                0,
                text.length,
                Spanned.SPAN_INCLUSIVE_INCLUSIVE
            )

            val startNs = System.nanoTime()
            editor.processChecklistsOutsideUndoHistory()
            idleIconWindow()
            totalElapsedMs += (System.nanoTime() - startNs) / 1_000_000.0

            lastCreated = created
            lastRemoved = removed
            lastFixLineSpacing = editor.fixLineSpacingCount
            lastFinalIcons = iconStarts(text).size
        }

        println(
            "Checklist note open benchmark ($BENCHMARK_CHECKLIST_COUNT items, $iterations iters): " +
                "avg=${"%.2f".format(totalElapsedMs / iterations)}ms, " +
                "createdIcons=$lastCreated, removedIcons=$lastRemoved, " +
                "finalIcons=$lastFinalIcons, fixLineSpacing=$lastFixLineSpacing"
        )
        assertEquals("Expected zero off-screen icon removals on open", 0, lastRemoved)
        assertEquals("Expected one fixLineSpacing rebuild on open", 1, lastFixLineSpacing)
        assertEquals("Expected created icons to equal final visible icons", lastFinalIcons, lastCreated)
        assertTrue("Expected far fewer icons than checklists", lastFinalIcons < BENCHMARK_CHECKLIST_COUNT)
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
        var iconsRemoved = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsAdded++
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                    if (what is CenteredImageSpan) iconsRemoved++
                }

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
        assertEquals("Icons removed after initial viewport attachment", 0, iconsRemoved)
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

    private fun <T : SimplenoteEditText> editorInScrollView(
        editor: T,
        content: String = noteContent()
    ): Pair<NestedScrollView, T> {
        val scroll = NestedScrollView(context)
        editor.setText(content)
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
        const val BENCHMARK_CHECKLIST_COUNT = 500
        const val SMALL_MOVE = 300
        const val LINE_SPACING_EXTRA = 4f
        const val LOWER_THAN_AN_ICON_SP = 14f
        const val FRAMES = 10
    }
}
