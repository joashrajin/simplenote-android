package com.automattic.simplenote

import android.content.DialogInterface
import android.view.ActionMode
import android.view.Menu
import android.widget.PopupMenu
import androidx.appcompat.app.AlertDialog
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/**
 * "Delete" removes a note for good, on every device. A note restored elsewhere since "Delete" was offered is kept: on
 * a phone, in two panes, and from a selection in the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteRestoredNoteTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun aNoteInTheTrashIsDeleted() {
        app.open(NOTE, isTrashed = true)

        chooseDelete(editorMenu())
        confirm()

        assertDeleted()
        assertTrue(app.screen.isFinishing)
    }

    @Test
    fun aNoteRestoredElsewhereWhileTheDialogIsOpenIsKept() {
        app.open(NOTE, isTrashed = true)
        chooseDelete(editorMenu())

        restoreElsewhere()
        confirm()

        assertKept()
        assertFalse(app.screen.isFinishing)
        assertTrashIsOffered(editorMenu())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesANoteInTheTrashIsDeleted() {
        app.openTrashInTwoPanes(NOTE)

        chooseDelete(activityMenu())
        confirm()

        assertDeleted()
        assertTrue(app.pane().isPlaceholderVisible())
    }

    // The pane tells the activity of the restore, so there is no "Delete" left to tap.
    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesDeleteIsNoLongerOfferedOnceARestoreHasArrived() {
        app.openTrashInTwoPanes(NOTE)
        app.controller.pause().stop()
        restoreElsewhere()
        app.settle()
        app.controller.restart().resume().visible()
        app.settle()

        assertKept()
        assertThePaneStillShowsTheNote()
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesANoteRestoredElsewhereWhileTheDialogIsOpenIsKept() {
        app.openTrashInTwoPanes(NOTE)
        chooseDelete(activityMenu())

        restoreElsewhere()
        confirm()

        assertKept()
        assertThePaneStillShowsTheNote()
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aSelectionDeletesTheOthersAndKeepsARestoredNoteInThePane() {
        app.openTrashInTwoPanes(NOTE, SECOND_KEY to "Second note", THIRD_KEY to "Third note")
        chooseDeleteForTheSelection(SyncedEditor.KEY, SECOND_KEY, THIRD_KEY)

        restoreElsewhere()
        confirm()

        assertEquals(listOf(SECOND_KEY, THIRD_KEY), app.serverRemovals().sorted())
        assertNull(app.serverContent(SECOND_KEY))
        assertEquals(1, app.notes.count())
        assertEquals(NOTE, app.storedContent())
        assertThePaneStillShowsTheNote()
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aSelectionOfOnlyARestoredNoteLeavesItInThePane() {
        app.openTrashInTwoPanes(NOTE, SECOND_KEY to "Second note")
        chooseDeleteForTheSelection(SyncedEditor.KEY)

        restoreElsewhere()
        confirm()

        assertKept()
        assertEquals("Second note", app.serverContent(SECOND_KEY))
        assertThePaneStillShowsTheNote()
    }

    private fun restoreElsewhere() {
        app.changeNoteElsewhere({ it.put("deleted", false) })
        app.waitUntilReceived()
    }

    /** The editor's items as the pane prepares them now. */
    private fun editorMenu(): Menu = PopupMenu(app.screen, app.screen.window.decorView).apply {
        menuInflater.inflate(R.menu.note_editor, menu)
        app.pane().prepareEditorMenu(menu, isPreviewMode = false)
    }.menu

    /** The activity's own menu, which it goes by in two panes. */
    private fun activityMenu(): Menu {
        app.screen.invalidateOptionsMenu()
        app.idle()
        return checkNotNull(shadowOf(app.screen).optionsMenu)
    }

    private fun chooseDelete(menu: Menu) {
        val delete = menu.findItem(R.id.menu_delete)
        assertTrue("Delete is offered", delete.isVisible)
        ShadowDialog.reset()
        if (app.screen is NotesActivity) {
            app.screen.onOptionsItemSelected(delete)
        } else {
            app.pane().handleEditorMenuItemSelected(delete)
        }
        app.idle()
    }

    private fun chooseDeleteForTheSelection(vararg keys: String) {
        val list = (app.screen as NotesActivity).getNoteListFragment()
        keys.forEachIndexed { index, key ->
            val rows = list.mNotesAdapter.currentList
            val position = rows.indexOfFirst { it.item.simperiumKey == key }
            if (index == 0) {
                assertTrue(list.onNoteLongClick(rows[position].item, position))
            } else {
                list.onNoteClick(rows[position].item, position)
            }
            app.idle()
        }
        ShadowDialog.reset()
        val selection = ReflectionHelpers.getField<ActionMode>(list, "actionMode")
        assertTrue(list.onActionItemClicked(selection, selection.menu.findItem(R.id.menu_delete)))
        app.idle()
    }

    private fun confirm() {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        app.idle()
        app.settle()
    }

    private fun assertDeleted() {
        assertNull(app.storedContent())
        assertNull(app.serverContent())
        assertEquals(listOf(SyncedEditor.KEY), app.serverRemovals())
    }

    private fun assertKept() {
        val stored = app.notes.get(SyncedEditor.KEY)
        assertEquals(NOTE, stored.content)
        assertFalse("in the trash", stored.isDeleted)
        assertEquals(NOTE, app.serverContent())
        assertEquals(false, app.isTrashedOnServer())
        assertEquals(emptyList<String>(), app.serverRemovals())
    }

    private fun assertThePaneStillShowsTheNote() {
        assertFalse("the pane is empty", app.pane().isPlaceholderVisible())
        assertEquals(NOTE, app.text())
        assertTrashIsOffered(activityMenu())
    }

    private fun assertTrashIsOffered(menu: Menu) {
        assertFalse("Delete is offered", menu.findItem(R.id.menu_delete).isVisible)
        assertEquals(app.screen.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)
    }

    companion object {
        private const val NOTE = "A note that was in the trash."
        private const val SECOND_KEY = "second-note"
        private const val THIRD_KEY = "third-note"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
