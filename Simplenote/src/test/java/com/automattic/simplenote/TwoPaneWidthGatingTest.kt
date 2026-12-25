package com.automattic.simplenote

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TwoPaneWidthGatingTest {
    private lateinit var application: Simplenote
    private var notesController: ActivityController<NotesActivity>? = null
    private var editorController: ActivityController<NoteEditorActivity>? = null

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = INITIAL_CONTENT
        note.isMarkdownEnabled = true
        note.save()
        waitUntil("note is stored") { application.mBuckets.notes.count() >= 1 }
    }

    @After
    fun tearDown() {
        runCatching { notesController?.pause()?.stop()?.destroy() }
        runCatching { editorController?.pause()?.stop()?.destroy() }
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-port")
    fun portraitTabletActivatesTwoPaneWith3070SplitDividerAndMarkdownWebView() {
        val activity = launchNotesActivity()

        assertTrue(DisplayUtils.isTwoPane(activity))
        val listFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_LIST)
        val editorFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)
        assertNotNull(listFragment)
        assertNotNull(editorFragment)

        val listParams = listFragment!!.requireView().layoutParams as LinearLayout.LayoutParams
        val editorParams = editorFragment!!.requireView().layoutParams as LinearLayout.LayoutParams
        assertEquals(0, listParams.width)
        assertEquals(3f, listParams.weight, 0f)
        assertEquals(0, editorParams.width)
        assertEquals(7f, editorParams.weight, 0f)

        val container = activity.findViewById<LinearLayout>(R.id.note_fragment_container)
        assertTrue(container.weightSum < 0f)

        val divider = listFragment.requireView().findViewById<View>(R.id.divider_line)
        assertEquals(View.VISIBLE, divider.visibility)

        // Markdown WebView or error stub is inflated in two-pane portrait without crashing.
        val editorRoot = editorFragment.requireView()
        assertTrue(editorRoot.findViewById<View>(R.id.editor_content).isFocusableInTouchMode)
        assertTrue(
            editorRoot.findViewById<View>(R.id.markdown) != null ||
                editorRoot.findViewById<View>(R.id.error) != null
        )
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land")
    fun rotatingBetweenWideLandscapeAndWidePortraitKeepsEditorAndBottomSheetAlive() {
        val activity = launchNotesActivity()
        val editorBefore = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)
            as NoteEditorFragment
        val note = application.mBuckets.notes.get(NOTE_KEY)
        activity.onNoteSelected(note.simperiumKey, null, note.isMarkdownEnabled, false)
        idle()

        val infoSheet = InfoBottomSheetDialog()
        infoSheet.show(activity.supportFragmentManager, note)
        idle()
        assertNotNull(activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))

        RuntimeEnvironment.setQualifiers("w720dp-h960dp-port")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        idle()

        val editorAfter = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)
        assertSame(editorBefore, editorAfter)
        assertNotNull(activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    @Config(qualifiers = "w800dp-h600dp-land")
    fun shrinkingBelow600dpSavesEditsRemovesEditorPaneAndOpensNoteEditorActivity() {
        val activity = launchNotesActivity()
        val note = application.mBuckets.notes.get(NOTE_KEY)
        activity.onNoteSelected(note.simperiumKey, null, note.isMarkdownEnabled, false)
        idle()

        val editorFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)
            as NoteEditorFragment
        val contentField = editorFragment.requireView().findViewById<EditText>(R.id.note_content)
        contentField.setText(EDITED_CONTENT)
        idle()

        RuntimeEnvironment.setQualifiers("w480dp-h800dp-port")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        idle()

        assertNull(activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR))

        val listFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_LIST)!!
        val listParams = listFragment.requireView().layoutParams as LinearLayout.LayoutParams
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, listParams.width)
        assertEquals(0f, listParams.weight, 0f)

        val started = shadowOf(activity).nextStartedActivityForResult
        assertNotNull(started)
        assertEquals(NoteEditorActivity::class.java.name, started.intent.component?.className)
        assertEquals(NOTE_KEY, started.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))

        val savedNote: Note = application.mBuckets.notes.get(NOTE_KEY)
        assertEquals(EDITED_CONTENT, savedNote.content)
    }

    @Test
    @Config(qualifiers = "w480dp-h800dp-port")
    fun expandingPast600dpAttachesEditorPaneWith3070Split() {
        val activity = launchNotesActivity()
        assertNull(activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR))

        val listFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_LIST)!!
        val narrowParams = listFragment.requireView().layoutParams as LinearLayout.LayoutParams
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, narrowParams.width)
        assertEquals(0f, narrowParams.weight, 0f)

        RuntimeEnvironment.setQualifiers("w600dp-h800dp-port")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        idle()

        val editorFragment = activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)
        assertNotNull(editorFragment)
        val wideListParams = listFragment.requireView().layoutParams as LinearLayout.LayoutParams
        val wideEditorParams = editorFragment!!.requireView().layoutParams as LinearLayout.LayoutParams
        assertEquals(0, wideListParams.width)
        assertEquals(3f, wideListParams.weight, 0f)
        assertEquals(0, wideEditorParams.width)
        assertEquals(7f, wideEditorParams.weight, 0f)
    }

    @Test
    @Config(qualifiers = "w480dp-h800dp-port")
    fun noteEditorActivityResizedTo600dpPortraitReturnsActiveNoteState() {
        val note = application.mBuckets.notes.get(NOTE_KEY)
        note.isPreviewEnabled = true
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create()
        editorController = controller
        val activity = controller.get()

        RuntimeEnvironment.setQualifiers("w600dp-h900dp-port")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))

        val shadow = shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals(NOTE_KEY, shadow.resultIntent.getStringExtra(Simplenote.SELECTED_NOTE_ID))
        assertTrue(shadow.resultIntent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(shadow.resultIntent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-normal-port")
    fun aPhoneTurnedSidewaysKeepsOneListPane() {
        val activity = launchNotesActivity()

        RuntimeEnvironment.setQualifiers("w780dp-h360dp-normal-land")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        idle()

        assertNull(activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR))
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-normal-port")
    fun aPhoneTurnedSidewaysKeepsTheEditorOpen() {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create()
        editorController = controller
        val activity = controller.get()

        RuntimeEnvironment.setQualifiers("w780dp-h360dp-normal-land")
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))

        assertFalse(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-port")
    fun thePaneNoteIsOpenedAgainAfterARebuildInANarrowWindow() {
        val activity = rebuildNarrowWithANoteInThePane()

        waitUntil("the note is opened") { shadowOf(activity).peekNextStartedActivity() != null }

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(NoteEditorActivity::class.java.name, started.component?.className)
        assertEquals(NOTE_KEY, started.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-port")
    fun thePaneNoteWaitsForThePasscodeAfterARebuildInANarrowWindow() {
        val previousLock = AppLockManager.getInstance().getAppLock()
        val lock = PendingAppLock()
        try {
            val activity = rebuildNarrowWithANoteInThePane { AppLockManager.getInstance().setCurrentAppLock(lock) }
            idle()

            assertNull(shadowOf(activity).peekNextStartedActivity())

            lock.isPending = false
            notesController!!.pause().resume()
            waitUntil("the note is opened") { shadowOf(activity).peekNextStartedActivity() != null }

            val started = shadowOf(activity).nextStartedActivity
            assertEquals(NOTE_KEY, started.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        } finally {
            AppLockManager.getInstance().setCurrentAppLock(previousLock)
        }
    }

    private fun rebuildNarrowWithANoteInThePane(beforeRebuild: () -> Unit = {}): NotesActivity {
        val wide = launchNotesActivity()
        val note = application.mBuckets.notes.get(NOTE_KEY)
        wide.onNoteSelected(note.simperiumKey, null, false, false)
        val pane = wide.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR) as NoteEditorFragment
        waitUntil("the pane shows the note") {
            pane.requireView().findViewById<EditText>(R.id.note_content).text.toString() == INITIAL_CONTENT
        }
        val state = Bundle()
        notesController!!.pause().stop().saveInstanceState(state).destroy()

        beforeRebuild()
        RuntimeEnvironment.setQualifiers("w360dp-h780dp-normal-port")
        val rebuilt = Robolectric.buildActivity(NotesActivity::class.java).setup(state)
        notesController = rebuilt
        return rebuilt.get()
    }

    /** A passcode that is being asked for. The real one needs a Keystore key. */
    private class PendingAppLock : DefaultAppLock(ApplicationProvider.getApplicationContext()) {
        var isPending = true

        override fun isPasswordLocked(): Boolean = true

        override fun isUnlockPending(): Boolean = isPending
    }

    private fun launchNotesActivity(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        notesController = controller
        idle()
        return controller.get()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!condition()) {
            assertTrue("Timed out waiting until $description", System.nanoTime() < deadline)
            idle()
            Thread.sleep(10)
        }
    }

    companion object {
        private const val NOTE_KEY = "two-pane-width-gating-note"
        private const val INITIAL_CONTENT = "# Heading\n\nOriginal text"
        private const val EDITED_CONTENT = "# Heading\n\nUpdated before resize"
        private const val BOUNCY_CASTLE_BKS_V1 = "org.bouncycastle.bks.enable_v1"
        private var previousBksV1: String? = null

        @JvmStatic
        @BeforeClass
        fun enableBksV1() {
            previousBksV1 = System.getProperty(BOUNCY_CASTLE_BKS_V1)
            System.setProperty(BOUNCY_CASTLE_BKS_V1, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreBksV1() {
            if (previousBksV1 == null) {
                System.clearProperty(BOUNCY_CASTLE_BKS_V1)
            } else {
                System.setProperty(BOUNCY_CASTLE_BKS_V1, previousBksV1!!)
            }
        }
    }
}
