package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/**
 * A note opened from a search shows the search match bar. Typing or ticking a checkbox clears the highlights and
 * hides the bar. When the process is then killed in the background, the system rebuilds NoteEditorActivity from its
 * saved state and the launch intent, which still holds the search offsets. The bar must stay hidden, since the editor
 * has no matches to scroll to. Without clearing, the bar comes back and Next and Previous still scroll the editor.
 * The production Simplenote application runs, because the editor loads its note from the application's notes bucket.
 * Native graphics lay out the note's text with real line heights, so the editor can scroll. Robolectric's Bouncy
 * Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned
 * certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivitySearchMatchesClearedTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private val content = (0 until LINE_COUNT).joinToString("\n") { "Line $it" }

    @Before
    fun openNoteFromASearch() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.save()
        waitUntil("the note is stored") { storedContent() == content }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, searchIntent()).setup()
        waitUntil("the editor shows the note") { editorText() == content }
        assertEquals(View.VISIBLE, searchMatchBar().visibility)
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    // An editor made in a window with room for two panes, e.g. rebuilt after a foldable was opened, stays.
    @Test
    @Config(qualifiers = "w673dp-h841dp")
    fun typingHidesTheMatchBarAlsoInAWindowWithRoomForTwoPanes() {
        editor()!!.text.insert(0, TYPED)
        idle()

        assertNotEquals(View.VISIBLE, searchMatchBar().visibility)
    }

    @Test
    fun matchesClearedByTypingStayHiddenAfterProcessDeath() {
        editor()!!.text.insert(0, TYPED)
        idle()
        assertNotEquals(View.VISIBLE, searchMatchBar().visibility)

        returnAfterProcessDeath()
        waitUntil("the editor shows the typed text") { editorText() == TYPED + content }

        assertNotEquals(View.VISIBLE, searchMatchBar().visibility)
    }

    @Test
    fun matchesClearedByTickingACheckboxStayHiddenAfterProcessDeath() {
        editorFragment().onCheckboxToggled()
        idle()
        assertNotEquals(View.VISIBLE, searchMatchBar().visibility)

        returnAfterProcessDeath()
        waitUntil("the editor shows the note") { editorText() == content }

        assertNotEquals(View.VISIBLE, searchMatchBar().visibility)
    }

    @Test
    fun matchesNotClearedKeepAWorkingBarAfterProcessDeath() {
        returnAfterProcessDeath()
        waitUntil("the editor shows the note") { editorText() == content && editor()!!.layout != null }

        assertEquals(View.VISIBLE, searchMatchBar().visibility)
        val scrollView = editorFragment().requireView() as NestedScrollView
        val start = scrollView.scrollY

        controller.get().findViewById<View>(R.id.button_next).performClick()
        finishScroll(scrollView)
        val scrolledDown = scrollView.scrollY
        assertTrue("Next should scroll down, scrollY went from $start to $scrolledDown", scrolledDown > start)
        assertEquals("2 of 2", controller.get().findViewById<TextView>(R.id.find_match_count).text.toString())

        controller.get().findViewById<View>(R.id.button_previous).performClick()
        finishScroll(scrollView)
        assertTrue(
            "Previous should scroll back up, scrollY was ${scrollView.scrollY}",
            scrollView.scrollY < scrolledDown
        )
        assertEquals("1 of 2", controller.get().findViewById<TextView>(R.id.find_match_count).text.toString())
    }

    @Test
    fun theEditorClosesWhenItsNoteWasDeletedSinceItWasTapped() {
        controller.pause().stop().destroy()
        (application.mBuckets.notes.get(NOTE_KEY) as Note).delete()
        waitUntil("the note is deleted") { storedContent() == null }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, searchIntent()).setup()
        waitUntil("the editor closes") { controller.get().isFinishing }

        assertEquals(application.getString(R.string.open_note_error), ShadowToast.getTextOfLatestToast())
    }

    // The system saves the activity's state when it stops, kills the process in the background, and later rebuilds
    // the activity from that state and the intent that launched it, search offsets included.
    private fun returnAfterProcessDeath() {
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, searchIntent())
            .create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
    }

    private fun searchIntent(): Intent {
        // "column token start length" for each match: one on the first line, one far below it.
        val matchOffsets = listOf(0, content.indexOf("Line $FAR_LINE\n"))
            .joinToString(" ") { start -> "0 0 $start 4" }
        return Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsets)
    }

    private fun searchMatchBar(): View = controller.get().findViewById(R.id.search_match_bar)

    // Null until the bucket's background store has written the note.
    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull()

    private fun editorText(): String? = editor()?.text?.toString()

    private fun editor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        // The editor loads and saves its note on a background thread and reports back on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    private fun finishScroll(scrollView: NestedScrollView) {
        // The editor scrolls smoothly. Step the animation clock until the scroll comes to rest.
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            scrollView.computeScroll()
        }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "search-matches-cleared-test-note"
        private const val LINE_COUNT = 200
        private const val FAR_LINE = 150
        private const val TYPED = "Typed "

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
