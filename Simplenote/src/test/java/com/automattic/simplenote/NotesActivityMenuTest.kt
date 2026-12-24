package com.automattic.simplenote

import android.app.Dialog
import android.content.Intent
import android.view.MenuItem
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Pins how NotesActivity routes overflow menu selections: which items it consumes, which side
 * effects each routing triggers (hiding the note list, toggling the preview flag, showing the
 * delete and empty-trash dialogs), and that unknown items fall through to the default handling.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityMenuTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun sidebarMenuItemHidesTheNoteListAndConsumesTheItem() {
        val activity = create()
        activity.supportFragmentManager.executePendingTransactions()
        val item = menuItem(R.id.menu_sidebar)

        assertTrue(activity.onOptionsItemSelected(item))
        assertTrue(activity.getNoteListFragment().isHidden)
    }

    @Test
    fun markdownPreviewMenuItemEnablesThePreviewOnTheCurrentNoteAndConsumesTheItem() {
        val activity = create()
        val note = Note("note-key")
        activity.setCurrentNote(note)
        val item = menuItem(R.id.menu_markdown_preview)

        assertTrue(activity.onOptionsItemSelected(item))
        assertTrue(note.isPreviewEnabled)
    }

    @Test
    fun deleteMenuItemShowsTheDeletePermanentlyDialogAndConsumesTheItem() {
        val activity = create()
        val item = menuItem(R.id.menu_delete)

        assertTrue(activity.onOptionsItemSelected(item))

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertEquals(activity.getString(R.string.delete_dialog_message), dialogMessage(dialog))
    }

    @Test
    fun emptyTrashMenuItemShowsTheConfirmationDialogAndConsumesTheItem() {
        val activity = create()
        val item = menuItem(R.id.menu_empty_trash)

        assertTrue(activity.onOptionsItemSelected(item))

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertEquals(activity.getString(R.string.confirm_empty_trash), dialogMessage(dialog))
    }

    @Test
    fun trashMenuItemConsumesTheItemWithoutShowingADialogWhenNoEditorIsOpen() {
        val activity = create()
        activity.setCurrentNote(Note("note-key"))
        val item = menuItem(R.id.menu_trash)

        assertTrue(activity.onOptionsItemSelected(item))
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun homeMenuItemIsConsumedByTheDrawerToggle() {
        val activity = create()
        val item = menuItem(android.R.id.home)

        assertTrue(activity.onOptionsItemSelected(item))
    }

    @Test
    fun unknownMenuItemFallsThroughToTheDefaultHandling() {
        val activity = create()
        val item = menuItem(UNKNOWN_MENU_ITEM_ID)

        assertFalse(activity.onOptionsItemSelected(item))
    }

    private fun create(): NotesActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NotesActivity::class.java)
        return Robolectric.buildActivity(NotesActivity::class.java, intent).create().get()
    }

    private fun menuItem(itemId: Int): MenuItem =
        mock { on { this.itemId } doReturn itemId }

    private fun dialogMessage(dialog: Dialog?): CharSequence? =
        dialog?.findViewById<TextView>(android.R.id.message)?.text

    private companion object {
        const val UNKNOWN_MENU_ITEM_ID = 99_999
    }
}