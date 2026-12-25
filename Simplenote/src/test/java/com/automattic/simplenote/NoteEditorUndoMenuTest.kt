package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.text.Layout
import android.view.Menu
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteSyncState
import com.simperium.Simperium
import com.simperium.client.User
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import kotlin.math.ceil

/**
 * The phone editor's Undo and Redo buttons follow the history and the sync chip without the menu being
 * rebuilt, which would close an open overflow menu. The production Simplenote application runs, because
 * the editor loads its note from the application's notes bucket. Robolectric's Bouncy Castle refuses
 * version 1 BKS key stores unless told otherwise, and the Simperium client loads one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    @Test
    @Config(qualifiers = "w360dp-h740dp-port-xhdpi")
    fun everySyncChipLabelFitsOnAPhoneAfterTyping() {
        assertEveryChipLabelFitsAfterTyping()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port-xhdpi")
    fun everySyncChipLabelFitsOnAPhoneWithLargerText() {
        RuntimeEnvironment.setFontScale(1.3f)
        controller.recreate()
        waitForNoteInEditor()

        assertEveryChipLabelFitsAfterTyping()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port-xhdpi")
    fun besideTheSyncChipUndoAndRedoWorkFromTheOverflow() {
        type("!")
        showChip(isOnline = false)

        assertNull(button(R.id.menu_undo))
        assertNull(button(R.id.menu_redo))
        assertTrue(toolbar().menu.performIdentifierAction(R.id.menu_undo, 0))
        idle()
        assertEquals(CONTENT, editor().text.toString())
        assertTrue(toolbar().menu.performIdentifierAction(R.id.menu_redo, 0))
        idle()
        assertTrue(editor().text.contains("!"))
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port-xhdpi")
    fun aPhoneHeldSidewaysKeepsUndoAndRedoBesideTheSyncChip() {
        type("!")
        showChip(isOnline = false)

        RuntimeEnvironment.setQualifiers("w740dp-h360dp-land-xhdpi")
        controller.configurationChange()
        idle()

        assertNotNull(button(R.id.menu_undo))
        assertNotNull(button(R.id.menu_redo))
        assertEquals(View.VISIBLE, chip().visibility)
    }

    private fun button(id: Int): View? = toolbar().findViewById(id)

    private fun assertEveryChipLabelFitsAfterTyping() {
        // Signed out, a change that is syncing reads as pending.
        ReflectionHelpers.getField<Simperium>(controller.get(), "mSimperium").user.status = User.Status.AUTHORIZED
        type("!")
        val states = mapOf<String, () -> Unit>(
            "Offline" to { showChip(isOnline = false) },
            "Syncing" to { showChip(isOnline = true, isSyncing = true) },
            "Pending sync" to { call("showPendingChip") },
            "Synced" to { call("showSyncedChip") }
        )
        for ((text, show) in states) {
            show()
            val label = controller.get().findViewById<TextView>(R.id.editor_sync_status_text)
            assertEquals(text, label.text.toString())
            assertEquals(View.VISIBLE, chip().visibility)
            val needed = ceil(Layout.getDesiredWidth(label.text, label.paint)).toInt()
            assertTrue("$text has ${label.width}px of the $needed it needs", label.width >= needed)
        }
    }

    private fun type(text: String) {
        editor().onCreateInputConnection(EditorInfo())!!.commitText(text, 1)
        idle()
    }

    private fun call(method: String) {
        ReflectionHelpers.callInstanceMethod<Unit>(controller.get(), method)
        idle()
    }

    private fun showChip(isOnline: Boolean, isSyncing: Boolean = false) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            controller.get(),
            "renderSyncStatusChip",
            ClassParameter.from(
                NoteSyncState::class.java,
                NoteSyncState(
                    NOTE_KEY,
                    isSynced = !isSyncing,
                    lastSyncTime = null,
                    isOnline = isOnline,
                    isSyncing = isSyncing
                )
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
