package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.widget.EditText
import android.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import java.time.Duration

/**
 * NoteEditorActivity can start in a large landscape window: a home-screen widget opens it directly, and an
 * internote link in such an editor opens another one. Only NotesActivity's two-pane layout may be treated
 * as the host there, so a synced change must not cast the editor's host to NotesActivity, and a linked
 * editor must still get its menu. The production Simplenote application runs, because the editor loads its
 * note from the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores
 * unless told otherwise, and the Simperium client loads one for its pinned certificates at startup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityLargeLandscapeTest {
    private lateinit var application: Simplenote
    private var controller: ActivityController<NoteEditorActivity>? = null

    @Before
    fun saveNote() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = SAVED
        note.save()
    }

    @After
    fun closeEditor() {
        runCatching { controller?.pause()?.stop()?.destroy() }
    }

    @Test
    fun remoteUpdateInAWidgetEditorShowsTheUpdate() {
        open(isFromWidget = true)
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE

        editorFragment().onNoteModifiedRemotely(incoming)
        idle()

        assertEquals(REMOTE, editor()!!.text.toString())
    }

    @Test
    fun remoteUpdateInALinkedEditorShowsTheUpdate() {
        open(isFromWidget = false)
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE

        editorFragment().onNoteModifiedRemotely(incoming)
        idle()

        assertEquals(REMOTE, editor()!!.text.toString())
    }

    @Test
    fun linkedEditorGetsItsMenu() {
        // SimplenoteLinkify opens a linked note without the widget flag.
        val activity = open(isFromWidget = false)
        activity.invalidateOptionsMenu()
        idle()

        // Ctrl+I needs the info item the prepared menu hands the editor.
        val ctrlI = KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_I, 0, KeyEvent.META_CTRL_ON)
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_I, ctrlI))
        idle()

        assertNotNull(activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))
    }

    @Test
    @Suppress("DEPRECATION")
    fun preparingAMenuWithoutTheEditorItemsLeavesItEmpty() {
        val activity = open(isFromWidget = true)
        val menu = PopupMenu(activity, activity.window.decorView).menu

        editorFragment().onPrepareOptionsMenu(menu)

        assertEquals(0, menu.size())
    }

    private fun open(isFromWidget: Boolean): NoteEditorActivity {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, isFromWidget)
        val opened = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        controller = opened

        // The editor loads its note on a background thread and shows it on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (editor()?.text?.toString() == SAVED) {
                return opened.get()
            }

            Thread.sleep(20)
        }

        throw AssertionError("The editor did not show the note in time")
    }

    private fun editor(): EditText? = controller!!.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller!!.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "large-landscape-editor-test-note"
        private const val SAVED = "Saved note"
        private const val REMOTE = "Edited on another device"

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
