package com.automattic.simplenote

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.text.style.BackgroundColorSpan
import android.view.KeyEvent
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.InNoteFindController
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.PreviewFindViewport
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InNoteFindTwoPaneTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private val content = "Tablet Launch Plan\nFirst milestone item\nSecond MILESTONE item"

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.save()
        waitUntil("the note is stored") { storedContent() == content }

        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the two-pane editor shows the note") { editorText() == content }
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun ctrlFAndEscapeControlRightPaneFindBarInTwoPaneMode() {
        val activity = controller.get()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        val queryInput = findBar.findViewById<EditText>(R.id.find_query_input)
        val matchCount = findBar.findViewById<TextView>(R.id.find_match_count)

        assertEquals(View.GONE, findBar.visibility)

        assertTrue(
            activity.onKeyUp(
                KeyEvent.KEYCODE_F,
                KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F, 0, KeyEvent.META_CTRL_ON)
            )
        )
        assertEquals(View.VISIBLE, findBar.visibility)

        queryInput.setText("milestone")
        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(InNoteFindController.DEFAULT_DEBOUNCE_MILLIS + 100L)
        )
        assertEquals("1 of 2", matchCount.text.toString())

        findBar.findViewById<View>(R.id.button_next).performClick()
        assertEquals("2 of 2", matchCount.text.toString())

        assertTrue(
            activity.onKeyUp(
                KeyEvent.KEYCODE_ESCAPE,
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)
            )
        )
        assertEquals(View.GONE, findBar.visibility)
    }

    @Test
    fun aBarWithNoQueryClosesWhenThePaneShowsAnotherNote() {
        val other: Note = application.mBuckets.notes.newObject("another-note")
        other.content = "Another note"
        other.creationDate = Calendar.getInstance()
        other.modificationDate = other.creationDate
        other.save()
        waitUntil("the other note is stored") {
            runCatching { application.mBuckets.notes.get("another-note") }.isSuccess
        }
        editorFragment().setNote(NOTE_KEY, null)
        waitUntil("the pane shows the first note") { editorText() == content }
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        assertEquals(View.VISIBLE, findBar.visibility)

        editorFragment().setNote("another-note", null)
        waitUntil("the pane shows the other note") { editorText() == "Another note" }

        assertEquals(View.GONE, findBar.visibility)
    }

    @Test
    fun escapeFromTheListSearchBoxLeavesTheFocusThere() {
        val activity = controller.get()
        editorFragment().setNote(NOTE_KEY, SEARCH_MATCHES)
        waitUntil("the pane shows the note") { editorText() == content }
        val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        activity.onKeyUp(
            KeyEvent.KEYCODE_S,
            KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_S, 0, ctrlShift)
        )
        idle()
        val searchView = activity.findViewById<View>(androidx.appcompat.R.id.search_src_text)
        assertTrue(searchView.requestFocus())

        activity.onKeyUp(KeyEvent.KEYCODE_ESCAPE, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        idle()

        assertTrue(searchView.hasFocus())
    }

    @Test
    fun anOpenQueryShowsTheFirstMatchOfTheNextNoteNotItsSavedPosition() {
        val other = storeLongNote()
        val scrollPositions = application.getSharedPreferences(
            Simplenote.SCROLL_POSITION_PREFERENCES,
            Context.MODE_PRIVATE
        )
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        findBar.findViewById<EditText>(R.id.find_query_input).setText("milestone")
        finishScroll()
        findBar.findViewById<View>(R.id.button_next).performClick()
        finishScroll()
        scrollPositions.edit().putInt(LONG_NOTE_KEY, 100_000).commit()

        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()

        assertEquals("1 of 2", findBar.findViewById<TextView>(R.id.find_match_count).text.toString())
        assertEquals(lineTop(other.indexOf("milestone")), scrollView().scrollY)
    }

    @Test
    fun aConfigurationChangeKeepsTheViewAtTheCurrentSearchMatch() {
        val other = storeLongNote()
        val matches = "1 0 ${other.indexOf("milestone")} 9 1 0 ${other.lastIndexOf("milestone")} 9"
        editorFragment().setNote(LONG_NOTE_KEY, matches)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()
        editorFragment().requireView().findViewById<View>(R.id.button_next).performClick()
        finishScroll()
        val atSecondMatch = scrollView().scrollY

        editorFragment().onConfigurationChanged(Configuration(application.resources.configuration))
        editorFragment().requireView().viewTreeObserver.dispatchOnPreDraw()
        finishScroll()

        assertTrue(atSecondMatch > lineTop(other.indexOf("milestone")))
        assertEquals(atSecondMatch, scrollView().scrollY)
    }

    @Test
    fun aConfigurationChangeKeepsATypedFindsCurrentMatchInView() {
        val other = storeLongNote()
        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        findBar.findViewById<EditText>(R.id.find_query_input).setText("milestone")
        finishScroll()
        findBar.findViewById<View>(R.id.button_next).performClick()
        finishScroll()
        scrollView().scrollTo(0, 0)

        editorFragment().onConfigurationChanged(Configuration(application.resources.configuration))
        editorFragment().requireView().viewTreeObserver.dispatchOnPreDraw()
        finishScroll()

        assertEquals(lineTop(other.lastIndexOf("milestone")), scrollView().scrollY)
    }

    @Test
    fun clearingThePreviewForAnotherNoteEndsTheFindsHoldOnThePage() {
        // The pane has no preview for this note, so it is handed one.
        val activity = controller.get()
        val page = WebView(activity).apply { layoutParams = FrameLayout.LayoutParams(1, 1) }
        val find = PreviewFindViewport(page, NestedScrollView(activity), {})
        ReflectionHelpers.setField(editorFragment(), "mFindViewport", find)
        find.onFindResult(0, 1)
        assertTrue(find.isOn)

        editorFragment().clearMarkdown()

        assertTrue(!find.isOn)
    }

    @Test
    fun aConfigurationChangeWhileTypingDoesNotGoBackToTheFindsMatch() {
        val other = storeLongNote()
        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        findBar.findViewById<EditText>(R.id.find_query_input).setText("milestone")
        finishScroll()
        assertTrue(editorFragment().requireView().findViewById<EditText>(R.id.note_content).requestFocus())
        scrollView().scrollTo(0, 0)

        editorFragment().onConfigurationChanged(Configuration(application.resources.configuration))
        editorFragment().requireView().viewTreeObserver.dispatchOnPreDraw()
        finishScroll()

        assertEquals(0, scrollView().scrollY)
    }

    @Test
    fun theLastNotesPageAnsweringAFindDoesNotTakeThePositionOver() {
        val activity = controller.get()
        var listener: WebView.FindListener? = null
        val page = object : WebView(activity) {
            override fun setFindListener(findListener: WebView.FindListener?) {
                listener = findListener
            }

            override fun findAllAsync(find: String) = Unit
        }
        page.layoutParams = FrameLayout.LayoutParams(1, 1)
        val find = PreviewFindViewport(page, NestedScrollView(activity), {})
        ReflectionHelpers.setField(editorFragment(), "mMarkdown", page)
        ReflectionHelpers.setField(editorFragment(), "mFindViewport", find)
        editorFragment().clearMarkdown()

        editorFragment().findAllInPreview("milestone") { _, _ -> }
        listener!!.onFindResultReceived(0, 3, true)

        assertTrue(!find.isOn)
    }

    @Test
    fun aSavedPositionTheContentCannotReachYetIsNotOverwritten() {
        val other = storeLongNote()
        val scrollPositions = application.getSharedPreferences(
            Simplenote.SCROLL_POSITION_PREFERENCES,
            Context.MODE_PRIVATE
        )
        scrollPositions.edit().putInt(LONG_NOTE_KEY, 100_000).commit()

        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()

        assertTrue(scrollView().scrollY > 0)
        assertEquals(100_000, scrollPositions.getInt(LONG_NOTE_KEY, 0))
    }

    @Test
    fun aPositionPastTheTextsEndIsNotChasedInAShorterWindow() {
        val other = storeLongNote()
        val scrollPositions = application.getSharedPreferences(
            Simplenote.SCROLL_POSITION_PREFERENCES,
            Context.MODE_PRIVATE
        )
        scrollPositions.edit().putInt(LONG_NOTE_KEY, 100_000).commit()
        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()
        val atEnd = scrollView().scrollY

        // As when the keyboard opens: a shorter window over the same text.
        val view = scrollView()
        view.layout(view.left, view.top, view.right, view.top + view.height / 2)
        view.viewTreeObserver.dispatchOnPreDraw()
        finishScroll()
        assertEquals(atEnd, view.scrollY)
    }

    @Test
    fun anUpdateLeavesTheTextWhereItWasNotWhereThePreferenceSays() {
        showLongNote()
        scrollView().scrollTo(0, 100)
        // As after a clamp that was not saved, or a scroll of the Preview tab.
        scrollPositions().edit().putInt(LONG_NOTE_KEY, 3000).commit()

        updateNote()

        assertEquals(100, scrollView().scrollY)
    }

    @Test
    fun anUpdateLeavesALongChecklistNearItsEndWhereItWas() {
        showLongNote((1..600).joinToString("\n") { "- [ ] item $it" })
        scrollView().scrollTo(0, 1_000_000)
        finishScroll()
        val atEnd = scrollView().scrollY

        updateNote()

        assertTrue(atEnd > 1000)
        assertEquals(atEnd, scrollView().scrollY)
    }

    @Test
    fun aNoteOpenedFromASearchSavesWhereItIsScrolledTo() {
        val other = storeLongNote()
        editorFragment().removeScrollListener()
        editorFragment().setNote(LONG_NOTE_KEY, "1 0 ${other.indexOf("milestone")} 9")
        waitUntil("the pane shows the long note") { editorText() == other }
        finishScroll()

        scrollView().scrollTo(0, 500)

        assertEquals(500, scrollPositions().getInt(LONG_NOTE_KEY, 0))
    }

    @Test
    fun aRunningFlingEndsWhenThePaneLeavesTheNote() {
        showLongNote()
        scrollView().fling(20_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        scrollView().computeScroll()

        editorFragment().removeScrollListener()
        val left = scrollView().scrollY
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        scrollView().computeScroll()

        assertEquals(left, scrollView().scrollY)
    }

    private fun showLongNote(text: String? = null) {
        val other = storeLongNote(text)
        editorFragment().setNote(LONG_NOTE_KEY, null)
        waitUntil("the pane shows the long note") { editorPlainText() == other }
        finishScroll()
    }

    private fun updateNote() {
        ReflectionHelpers.callInstanceMethod<Unit>(
            editorFragment(),
            "refreshContent",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false)
        )
        finishScroll()
    }

    private fun scrollPositions() = application.getSharedPreferences(
        Simplenote.SCROLL_POSITION_PREFERENCES,
        Context.MODE_PRIVATE
    )

    private fun editorPlainText(): String? = editorFragment().view
        ?.findViewById<SimplenoteEditText>(R.id.note_content)?.plainTextContent

    private fun storeLongNote(given: String? = null): String {
        val text = given
            ?: (1..400).joinToString("\n") { if (it == 150 || it == 250) "milestone $it" else "Line $it" }
        val note: Note = application.mBuckets.notes.newObject(LONG_NOTE_KEY)
        note.content = text
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.save()
        waitUntil("the long note is stored") {
            runCatching { (application.mBuckets.notes.get(LONG_NOTE_KEY) as Note).content }.getOrNull() == text
        }
        return text
    }

    private fun scrollView(): NestedScrollView = ReflectionHelpers.getField(editorFragment(), "mScrollView")

    private fun lineTop(offset: Int): Int {
        val layout = editorFragment().requireView().findViewById<EditText>(R.id.note_content).layout
        return layout.getLineTop(layout.getLineForOffset(offset))
    }

    private fun finishScroll() {
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofSeconds(1))
        scrollView().computeScroll()
        main.idleFor(Duration.ofSeconds(1))
    }

    @Test
    fun aNoteListSearchReplacesAnOpenQueryAndCloseRemovesAllHighlights() {
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        val queryInput = findBar.findViewById<EditText>(R.id.find_query_input)
        queryInput.setText("milestone")
        finishScroll()

        editorFragment().setNote(NOTE_KEY, "1 0 ${content.indexOf("item")} 4 1 0 ${content.lastIndexOf("item")} 4")
        waitUntil("the pane has loaded the note") {
            !ReflectionHelpers.getField<Boolean>(editorFragment(), "mIsLoadingNote")
        }
        finishScroll()

        assertEquals("", queryInput.text.toString())
        assertEquals("1 of 2", findBar.findViewById<TextView>(R.id.find_match_count).text.toString())
        assertEquals(listOf(content.indexOf("item"), content.lastIndexOf("item")), highlightStarts())

        findBar.findViewById<View>(R.id.button_close_find).performClick()
        finishScroll()

        assertEquals(emptyList<Int>(), highlightStarts())
    }

    @Test
    fun backClosesAFindBarTheUserOpenedAndKeepsTheList() {
        val activity = controller.get()
        editorFragment().openInNoteFind()
        val findBar = editorFragment().requireView().findViewById<View>(R.id.search_match_bar)
        idle()

        activity.onBackPressedDispatcher.onBackPressed()
        idle()

        assertEquals(View.GONE, findBar.visibility)
        assertTrue(!activity.isFinishing)
        assertTrue(!activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    private fun highlightStarts(): List<Int> {
        val text = editorFragment().requireView().findViewById<EditText>(R.id.note_content).text
        return text.getSpans(0, text.length, BackgroundColorSpan::class.java).map { text.getSpanStart(it) }.sorted()
    }

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR) as NoteEditorFragment

    private fun editorText(): String? =
        editorFragment().view?.findViewById<EditText>(R.id.note_content)?.text?.toString()

    private fun storedContent(): String? = runCatching {
        (application.mBuckets.notes.get(NOTE_KEY) as Note).content
    }.getOrNull()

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
        private const val NOTE_KEY = "two-pane-find-test-note"
        private const val LONG_NOTE_KEY = "two-pane-find-long-note"

        // Both "milestone"s, as the note list's search reports them.
        private const val SEARCH_MATCHES = "1 0 25 9 1 0 47 9"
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
