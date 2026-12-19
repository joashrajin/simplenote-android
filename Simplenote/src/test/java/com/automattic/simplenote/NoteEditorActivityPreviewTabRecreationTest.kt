package com.automattic.simplenote

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.google.android.material.tabs.TabLayout
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * After NoteEditorActivity is recreated (a theme, locale or font change, or process death), the Edit and
 * Preview tabs must still save the note's preview setting and keep the activity's own preview flag in step,
 * as they do on a first launch. The production Simplenote application runs, as in
 * [NoteEditorActivityRecreationTest], because the editor loads its note from the application's notes bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityPreviewTabRecreationTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openMarkdownNoteOnEditAndRecreate() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.isMarkdownEnabled = true
        note.isPreviewEnabled = false
        note.save()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)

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
    fun selectingPreviewAfterRecreationSavesTheNotesPreviewFlag() {
        selectTab(TAB_PREVIEW)

        waitUntil("the note's preview flag was not saved") {
            application.mBuckets.notes.get(NOTE_KEY).isPreviewEnabled
        }
    }

    @Test
    fun selectingPreviewAfterRecreationIsWhatTheEditorSavesForNextTime() {
        selectTab(TAB_PREVIEW)
        val outState = Bundle()

        controller.saveInstanceState(outState)

        assertTrue(outState.getBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED))
    }

    @Test
    fun ctrlShiftPAfterRecreationLeavesThePreviewTabTheUserSelected() {
        selectTab(TAB_PREVIEW)
        waitUntil("the editor's note never showed preview enabled") { editorNote()?.isPreviewEnabled == true }

        val activity = controller.get()
        val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        val event = KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_P, 0, ctrlShift)
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_P, event))
        idle()

        assertEquals(TAB_EDIT, activity.findViewById<ViewPager2>(R.id.pager).currentItem)
    }

    @Test
    fun ctrlShiftPWhenTheNotesFlagAndTheTabDisagreeSwitchesTheVisibleTab() {
        waitUntil("the editor's note was not loaded") { editorNote() != null }
        // The note says Preview while the pager shows Edit, as when another device turned preview on.
        val note = editorNote()!!
        note.isPreviewEnabled = true
        val activity = controller.get()
        assertEquals(TAB_EDIT, activity.findViewById<ViewPager2>(R.id.pager).currentItem)

        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_P, ctrlShiftP()))
        idle()

        assertEquals(TAB_PREVIEW, activity.findViewById<ViewPager2>(R.id.pager).currentItem)
        waitUntil("the note's preview flag does not match the Preview tab now shown") {
            application.mBuckets.notes.get(NOTE_KEY).isPreviewEnabled
        }
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun searchMatchLaunchHandsTheEditTabItShowsToTheTwoPaneLayout() {
        controller.pause().stop().destroy()
        val note = application.mBuckets.notes.get(NOTE_KEY)
        note.isPreviewEnabled = true
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7")
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitForNoteInEditor()
        val activity = controller.get()
        assertEquals(TAB_EDIT, activity.findViewById<ViewPager2>(R.id.pager).currentItem)

        activity.onConfigurationChanged(
            Configuration(activity.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
        )

        val result = shadowOf(activity).resultIntent
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertFalse(result.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
    }

    @Test
    fun openingPreviewEnabledNotePreservesStoredPreviewFlag() {
        controller.pause().stop().destroy()
        val note = application.mBuckets.notes.get(NOTE_KEY)
        note.isPreviewEnabled = true
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitForNoteInEditor()
        idle()

        assertEquals(TAB_PREVIEW, controller.get().findViewById<ViewPager2>(R.id.pager).currentItem)
        assertTrue(application.mBuckets.notes.get(NOTE_KEY).isPreviewEnabled)
    }

    private fun ctrlShiftP(): KeyEvent =
        KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_P, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)

    private fun selectTab(index: Int) {
        controller.get().findViewById<TabLayout>(R.id.tabs).getTabAt(index)!!.select()
        idle()
        assertEquals(index, controller.get().findViewById<ViewPager2>(R.id.pager).currentItem)
    }

    // The note the activity's keyboard shortcuts read, refreshed when a tab change is saved.
    private fun editorNote(): Note? {
        val field = NoteEditorActivity::class.java.getDeclaredField("mNote")
        field.isAccessible = true
        return field.get(controller.get()) as Note?
    }

    private fun waitForNoteInEditor() {
        waitUntil("The editor did not show the note in time") {
            val editor = controller.get().supportFragmentManager.fragments
                .filterIsInstance<NoteEditorFragment>()
                .singleOrNull { it.view != null }
                ?.requireView()
                ?.findViewById<EditText>(R.id.note_content)
            editor != null && editor.text.toString() == CONTENT
        }
    }

    // The editor reads and writes its note on a background thread and hands the result to the main thread.
    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError(message)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "preview-tab-recreation-test-note"
        private const val CONTENT = "Preview tab\n\n**Markdown** body"
        private const val TAB_EDIT = 0
        private const val TAB_PREVIEW = 1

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
