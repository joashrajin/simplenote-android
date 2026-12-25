package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.Menu
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteSyncState
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/**
 * The phone editor's Undo and Redo buttons follow the history and the sync chip without the menu being
 * rebuilt, which would close an open overflow menu. The production Simplenote application runs, because
 * the editor loads its note from the application's notes bucket. Robolectric's Bouncy Castle refuses
 * version 1 BKS key stores unless told otherwise, and the Simperium client loads one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorUndoMenuTest {
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNote() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitForNoteInEditor()
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun typingEnablesUndoAndLeavesTheOverflowMenuOpen() {
        val info = menu().findItem(R.id.menu_info)
        openOverflow()

        editor().onCreateInputConnection(EditorInfo())!!.commitText("!", 1)
        idle()

        assertTrue(menu().findItem(R.id.menu_undo).isEnabled)
        assertSame(info, menu().findItem(R.id.menu_info))
        assertTrue(toolbar().isOverflowMenuShowing)
    }

    @Test
    fun theSyncChipHidesUndoAndRedoAndLeavesTheOverflowMenuOpen() {
        showChip(isOnline = true)
        val info = menu().findItem(R.id.menu_info)
        openOverflow()

        showChip(isOnline = false)

        assertEquals(View.VISIBLE, chip().visibility)
        // With no history, the chip takes the buttons' room.
        assertEquals(false, menu().findItem(R.id.menu_undo).isVisible)
        assertEquals(false, menu().findItem(R.id.menu_redo).isVisible)
        assertSame(info, menu().findItem(R.id.menu_info))
        assertTrue(toolbar().isOverflowMenuShowing)
    }

    private fun showChip(isOnline: Boolean) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            controller.get(),
            "renderSyncStatusChip",
            ClassParameter.from(
                NoteSyncState::class.java,
                NoteSyncState(NOTE_KEY, isSynced = true, lastSyncTime = null, isOnline = isOnline)
            )
        )
        idle()
    }

    private fun openOverflow() {
        toolbar().showOverflowMenu()
        idle()
        assertTrue(toolbar().isOverflowMenuShowing)
    }

    private fun toolbar(): Toolbar = controller.get().findViewById(R.id.toolbar)

    private fun menu(): Menu = toolbar().menu

    private fun chip(): View = controller.get().findViewById(R.id.editor_sync_status_chip)

    private fun editor(): EditText = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .single()
        .requireView()
        .findViewById(R.id.note_content)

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
            if (editor != null && editor.text.toString() == CONTENT) return
            Thread.sleep(20)
        }
        throw AssertionError("The editor did not show the note in time")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "undo-menu-test-note"
        private const val CONTENT = "Train notes"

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
