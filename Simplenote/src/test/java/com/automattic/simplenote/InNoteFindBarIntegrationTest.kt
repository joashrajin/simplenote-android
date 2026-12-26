package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.text.SpannedString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.InNoteFindController
import com.automattic.simplenote.widgets.NoteEditorViewPager
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InNoteFindBarIntegrationTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private val content = buildString {
        appendLine("Quarterly Architecture Notes")
        appendLine("Find the primary roadmap milestone here.")
        for (i in 1..40) {
            appendLine("Section $i details and implementation notes.")
        }
        appendLine("Second roadmap target in the middle of the note.")
        for (i in 41..80) {
            appendLine("Appendix $i supporting notes.")
        }
        append("Final ROADMAP summary at the bottom.")
    }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.isMarkdownEnabled = true
        note.save()
        waitUntil("the note is stored") { storedContent() == content }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup()
        waitUntil("the editor shows the note") { editorText() == content && editor()?.layout != null }
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun ctrlFOpensFindBarHighlightsActiveAndSecondaryMatchesAndScrolls() {
        val activity = controller.get()
        assertEquals(View.GONE, findBar().visibility)

        assertTrue(
            activity.onKeyUp(
                KeyEvent.KEYCODE_F,
                KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F, 0, KeyEvent.META_CTRL_ON)
            )
        )
        assertEquals(View.VISIBLE, findBar().visibility)

        queryInput().setText("roadmap")
        advanceDebounce()

        assertEquals("1 of 3", matchCount().text.toString())
        val editable = editor()!!.text
        val bgSpans = editable.getSpans(0, editable.length, BackgroundColorSpan::class.java)
        assertEquals(3, bgSpans.size)
        val uniqueBgColors = bgSpans.map { it.backgroundColor }.toSet()
        assertEquals("Active match and secondary matches must use distinct highlight colors", 2, uniqueBgColors.size)

        val scrollView = editorFragment().requireView() as NestedScrollView
        val firstMatchScroll = scrollView.scrollY

        activity.findViewById<View>(R.id.button_next).performClick()
        finishScroll(scrollView)
        assertEquals("2 of 3", matchCount().text.toString())
        assertTrue(
            "Next match should scroll editor down from $firstMatchScroll to ${scrollView.scrollY}",
            scrollView.scrollY > firstMatchScroll
        )

        // Wrap around from 3rd match back to 1st via Enter key.
        activity.findViewById<View>(R.id.button_next).performClick()
        finishScroll(scrollView)
        assertEquals("3 of 3", matchCount().text.toString())

        queryInput().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        queryInput().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        finishScroll(scrollView)
        assertEquals("1 of 3", matchCount().text.toString())

        // Shift+Enter navigates backward with wrap-around.
        queryInput().dispatchKeyEvent(
            KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_SHIFT_ON)
        )
        finishScroll(scrollView)
        assertEquals("3 of 3", matchCount().text.toString())
    }

    @Test
    fun aRemoteChangeWhileTheFindFieldHasTheFocusKeepsTheCursorInPlace() {
        val editor = editor()!!
        editor.requestFocus()
        val cursor = content.indexOf("Section 3")
        editor.setSelection(cursor)
        controller.get().openInNoteFind()
        idle()
        assertTrue(queryInput().hasFocus())

        val incoming = application.mBuckets.notes.get(NOTE_KEY) as Note
        incoming.content = "Added elsewhere\n$content"
        editorFragment().onNoteModifiedRemotely(incoming)
        waitUntil("the change is shown") { editorText() == "Added elsewhere\n$content" }
        findBar().findViewById<View>(R.id.button_close_find).performClick()

        assertTrue(editor.hasFocus())
        assertEquals(cursor + "Added elsewhere\n".length, editor.selectionEnd)
    }

    @Test
    fun backClosesTheFindBarAndOnlyThenLeavesTheNote() {
        val activity = controller.get()
        activity.openInNoteFind()
        idle()

        activity.onBackPressedDispatcher.onBackPressed()
        idle()

        assertEquals(View.GONE, findBar().visibility)
        assertTrue(!activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed()
        idle()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun textCopiedWhileHighlightedHasNoFindColors() {
        controller.get().openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        val editor = editor()!!
        val start = content.indexOf("roadmap")
        editor.requestFocus()
        editor.setSelection(start, start + "roadmap".length)

        editor.onTextContextMenuItem(android.R.id.copy)

        val clipboard = controller.get().getSystemService(ClipboardManager::class.java)
        val copied = SpannedString(clipboard.primaryClip!!.getItemAt(0).text)
        assertEquals("roadmap", copied.toString())
        assertEquals(0, copied.getSpans(0, copied.length, BackgroundColorSpan::class.java).size)
        assertEquals(0, copied.getSpans(0, copied.length, ForegroundColorSpan::class.java).size)
    }

    @Test
    fun movingBetweenMatchesLeavesTheOtherHighlightsInPlace() {
        controller.get().openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        val thirdMatch = content.lastIndexOf("ROADMAP")
        fun highlightOfTheThirdMatch() =
            editor()!!.text.getSpans(thirdMatch, thirdMatch + 1, BackgroundColorSpan::class.java).single()
        val before = highlightOfTheThirdMatch()

        controller.get().findViewById<View>(R.id.button_next).performClick()

        assertEquals("2 of 3", matchCount().text.toString())
        assertSame(before, highlightOfTheThirdMatch())
    }

    @Test
    fun everyMatchIsHighlightedWhenThereAreMoreThanOneBatchAndClosingRemovesThem() {
        editor()!!.text.insert(0, "zq ".repeat(1_000))
        controller.get().openInNoteFind()

        queryInput().setText("zq")
        advanceDebounce()

        assertEquals("1 of 1000", matchCount().text.toString())
        assertEquals(1_000, highlightCount())

        controller.get().findViewById<View>(R.id.button_close_find).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, highlightCount())
    }

    private fun highlightCount() =
        editor()!!.text.getSpans(0, editor()!!.text.length, BackgroundColorSpan::class.java).size

    @Test
    fun typingAndCheckboxTogglePreserveInteractiveFindAndRematch() {
        controller.get().openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        assertEquals("1 of 3", matchCount().text.toString())

        editor()!!.text.insert(0, "Extra roadmap mention\n")
        advanceDebounce()

        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("1 of 4", matchCount().text.toString())

        editorFragment().onCheckboxToggled()
        advanceDebounce()

        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("1 of 4", matchCount().text.toString())
    }

    @Test
    fun aBarOpenedBeforeTheTypedTextIsSavedStaysOpenWithNoQuery() {
        editor()!!.text.insert(0, "a")
        controller.get().openInNoteFind()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        waitUntil("the typed text is stored") { storedContent() == "a$content" }
        RobolectricTestSync.settle(Duration.ofSeconds(1))

        assertEquals(View.VISIBLE, findBar().visibility)
    }

    @Test
    fun aRemoteChangeLeavesABarWithAnErasedQueryOpen() {
        controller.get().openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        queryInput().setText("")
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = "Changed elsewhere"

        editorFragment().onNoteModifiedRemotely(incoming)
        waitUntil("the editor shows the change") { editorText() == "Changed elsewhere" }

        assertEquals(View.VISIBLE, findBar().visibility)
    }

    @Test
    fun escapeAndCloseButtonClearHighlightsAndReturnFocus() {
        val activity = controller.get()
        activity.openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        assertEquals(3, editor()!!.text.getSpans(0, editor()!!.length(), BackgroundColorSpan::class.java).size)

        assertTrue(
            activity.onKeyUp(
                KeyEvent.KEYCODE_ESCAPE,
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)
            )
        )

        assertEquals(View.GONE, findBar().visibility)
        assertEquals(0, editor()!!.text.getSpans(0, editor()!!.length(), BackgroundColorSpan::class.java).size)
        assertTrue(editor()!!.hasFocus())
    }

    @Test
    fun recreationRestoresFindQueryAndActiveMatchIndex() {
        controller.get().openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        controller.get().findViewById<View>(R.id.button_next).performClick()
        assertEquals("2 of 3", matchCount().text.toString())

        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
            .create(savedState)
            .start()
            .restoreInstanceState(savedState)
            .postCreate(savedState)
            .resume()
            .visible()

        waitUntil("the recreated editor loads the note") { editorText() == content }
        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("roadmap", queryInput().text.toString())
        assertEquals("2 of 3", matchCount().text.toString())
    }

    @Test
    fun switchingBetweenEditAndPreviewTabsKeepsFindBarOpenAndQueryIntact() {
        val activity = controller.get()
        activity.openInNoteFind()
        queryInput().setText("roadmap")
        advanceDebounce()
        assertEquals("1 of 3", matchCount().text.toString())

        val pager = activity.findViewById<NoteEditorViewPager>(R.id.pager)
        pager.setCurrentItem(1, false)
        idle()

        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("roadmap", queryInput().text.toString())
        assertEquals(
            "Edit highlights should be cleared while in preview tab",
            0,
            editor()!!.text.getSpans(0, editor()!!.length(), BackgroundColorSpan::class.java).size
        )

        pager.setCurrentItem(0, false)
        idle()

        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("1 of 3", matchCount().text.toString())
        assertNotEquals(
            0,
            editor()!!.text.getSpans(0, editor()!!.length(), BackgroundColorSpan::class.java).size
        )
    }

    private fun editorIntent(): Intent = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)

    private fun findBar(): View = controller.get().findViewById(R.id.search_match_bar)
    private fun queryInput(): EditText = controller.get().findViewById(R.id.find_query_input)
    private fun matchCount(): TextView = controller.get().findViewById(R.id.find_match_count)

    private fun storedContent(): String? = runCatching {
        (application.mBuckets.notes.get(NOTE_KEY) as Note).content
    }.getOrNull()

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editor(): EditText? =
        controller.get().supportFragmentManager.fragments
            .filterIsInstance<NoteEditorFragment>()
            .firstOrNull()
            ?.view
            ?.findViewById(R.id.note_content)

    private fun editorText(): String? = editor()?.text?.toString()

    private fun advanceDebounce() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(InNoteFindController.DEFAULT_DEBOUNCE_MILLIS + 100L))
    }

    private fun finishScroll(scrollView: NestedScrollView) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        scrollView.computeScroll()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + WAIT_TIMEOUT.toNanos()
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.nanoTime() < deadline)
            idle()
            Thread.sleep(10)
        }
    }

    companion object {
        private const val NOTE_KEY = "in-note-find-test-note"
        private val WAIT_TIMEOUT: Duration = Duration.ofSeconds(10)
        private const val ALLOW_BKS_V1 = "org.bouncycastle.bks.enable_v1"
        private var previousBksSetting: String? = null

        @BeforeClass
        @JvmStatic
        fun allowBksV1() {
            previousBksSetting = System.getProperty(ALLOW_BKS_V1)
            System.setProperty(ALLOW_BKS_V1, "true")
        }

        @AfterClass
        @JvmStatic
        fun restoreBksV1() {
            previousBksSetting?.let { System.setProperty(ALLOW_BKS_V1, it) }
                ?: System.clearProperty(ALLOW_BKS_V1)
        }
    }
}
