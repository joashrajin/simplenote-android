package com.automattic.simplenote

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.InNoteFindController
import com.automattic.simplenote.utils.PrefUtils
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
