package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
 * After NoteEditorActivity is recreated, search match navigation and the editor keyboard shortcuts
 * must reach the editor the pager shows, not a new one that is never attached. The production
 * Simplenote application runs, because the editor loads its note from the application's notes
 * bucket. Native graphics lay out the note's text with real line heights, so the editor can scroll.
 * Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the
 * Simperium client loads one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityRecreationTest {
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private val content = (0 until LINE_COUNT).joinToString("\n") { "Line $it" }

    @Before
    fun openNoteWithSearchMatchesAndRecreate() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.save()

        // "column token start length" for each match: one on the first line, one far below it.
        val matchOffsets = listOf(0, content.indexOf("Line $FAR_LINE\n"))
            .joinToString(" ") { start -> "0 0 $start 4" }
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsets)

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitForNoteInEditor()
        controller.recreate()
        waitForNoteInEditor()
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun nextAndPreviousScrollTheRestoredEditor() {
        val scrollView = editorFragment().requireView() as NestedScrollView
        val start = scrollView.scrollY

        controller.get().findViewById<View>(R.id.button_next).performClick()
        finishScroll(scrollView)
        val scrolledDown = scrollView.scrollY
        assertTrue(
            "Next should scroll down to the second match, scrollY went from $start to $scrolledDown",
            scrolledDown > start
        )

        controller.get().findViewById<View>(R.id.button_previous).performClick()
        finishScroll(scrollView)
        assertTrue(
            "Previous should scroll back up to the first match, scrollY was ${scrollView.scrollY}",
            scrollView.scrollY < scrolledDown
        )
    }

    @Test
    fun ctrlShiftCAddsAChecklistToTheRestoredEditor() {
        editor().setSelection(0)

        assertTrue(pressKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
        idle()

        assertTrue(editor().plainTextContent.startsWith("- [ ] Line 0\nLine 1\n"))
    }

    @Test
    fun ctrlIShowsTheRestoredNotesInformation() {
        assertTrue(pressKey(KeyEvent.KEYCODE_I, KeyEvent.META_CTRL_ON))
        idle()

        assertNotNull(controller.get().supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))
    }

    @Test
    fun ctrlSShowsTheRestoredNotesShareSheet() {
        assertTrue(pressKey(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON))
        idle()

        assertNotNull(controller.get().supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
    }

    @Test
    fun openShareSheetSurvivesRecreationAndDeliversActionToRecreatedEditor() {
        assertTrue(pressKey(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON))
        idle()
        assertNotNull(controller.get().supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))

        controller.recreate()
        waitForNoteInEditor()

        val recreatedSheet = controller.get().supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG)
            as? ShareBottomSheetDialog
        assertNotNull(recreatedSheet)
        recreatedSheet!!.dialog!!.findViewById<View>(R.id.share_collaborate_button).performClick()
        idle()

        val launched = shadowOf(controller.get()).nextStartedActivity
        assertEquals(CollaboratorsActivity::class.java.name, launched?.component?.className)
    }

    @Test
    fun aSavedStateWithoutTheEditorStillOpensTheNote() {
        controller.pause().stop().destroy()
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent)
            .create(Bundle()).start().postCreate(Bundle()).resume().visible()

        waitForNoteInEditor()
        assertEquals(NOTE_KEY, editorFragment().requireArguments().getString(NoteEditorFragment.ARG_ITEM_ID))
    }

    @Test
    fun searchOffsetsWithAPartialMatchOpenTheNoteWithoutASearchBar() {
        controller.pause().stop().destroy()
        // "column token start length" is four numbers: three cannot be read as a match.
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "0 0 5")

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()

        waitForNoteInEditor()
        assertNotEquals(View.VISIBLE, controller.get().findViewById<View>(R.id.search_match_bar).visibility)
    }

    @Test
    fun ctrlHShowsHistoryMessageWithoutCrashing() {
        assertTrue(pressKey(KeyEvent.KEYCODE_H, KeyEvent.META_CTRL_ON))
        idle()

        // A note that was never synced has no earlier versions, so the history sheet shows its empty state.
        val sheet = controller.get().supportFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG)
            as? HistoryBottomSheetDialog
        assertTrue(sheet != null && sheet.requireDialog().isShowing)
        assertEquals(View.VISIBLE, sheet!!.requireDialog().findViewById<View>(R.id.history_empty_view).visibility)
        assertEquals(null, ShadowToast.getTextOfLatestToast())
    }

    private fun pressKey(keyCode: Int, metaState: Int): Boolean {
        val activity = controller.get()
        // The editor's menu items are found when the menu is prepared, after its note loads.
        activity.invalidateOptionsMenu()
        idle()
        return activity.onKeyUp(keyCode, KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState))
    }

    private fun editor(): SimplenoteEditText = editorFragment().requireView().findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitForNoteInEditor() {
        // The editor loads its note on a background thread and shows it on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            val editor = controller.get().supportFragmentManager.fragments
                .filterIsInstance<NoteEditorFragment>()
                .singleOrNull { it.view != null }
                ?.requireView()
                ?.findViewById<EditText>(R.id.note_content)

            if (editor != null && editor.text.toString() == content && editor.layout != null) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("The editor did not show the note in time")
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
        private const val NOTE_KEY = "recreation-test-note"
        private const val LINE_COUNT = 200
        private const val FAR_LINE = 150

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
