package com.automattic.simplenote.utils

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.DeleteTagDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.NotesRepository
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
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DestructiveDialogsAndSafeLogoutTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var activity: AppCompatActivity

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(ThemeUtils.getStyle(app))
        activity = controller.setup().get()
    }

    @Test
    fun pluralizedEmptyTrashMessagesFormatSingularAndPluralCounts() {
        assertEquals(
            "Permanently delete 1 note in Trash? This action cannot be undone.",
            activity.resources.getQuantityString(R.plurals.confirm_empty_trash_notes, 1, 1)
        )
        assertEquals(
            "Permanently delete 5 notes in Trash? This action cannot be undone.",
            activity.resources.getQuantityString(R.plurals.confirm_empty_trash_notes, 5, 5)
        )
    }

    @Test
    fun pluralizedDeleteTagMessagesFormatTagNameAndCounts() {
        assertEquals(
            "Are you sure you want to delete \"work\"? It will be removed from 1 note.",
            activity.resources.getQuantityString(R.plurals.confirm_delete_tag_notes, 1, "work", 1)
        )
        assertEquals(
            "Are you sure you want to delete \"work\"? It will be removed from 3 notes.",
            activity.resources.getQuantityString(R.plurals.confirm_delete_tag_notes, 3, "work", 3)
        )
    }

    @Test
    fun deleteTagDialogDisplaysTagNameNoteCountAndDeleteCancelButtons() {
        var confirmed = 0
        var dismissed = 0
        val tagItem = TagItem(Tag("work"), 3)

        composeRule.setContent {
            SimplenoteTheme {
                DeleteTagDialog(
                    tagItem = tagItem,
                    onConfirm = { confirmed++ },
                    onDismiss = { dismissed++ },
                )
            }
        }

        composeRule.onNodeWithText(activity.getString(R.string.delete_tag)).assertIsDisplayed()
        composeRule.onNodeWithText(
            "Are you sure you want to delete \"work\"? It will be removed from 3 notes."
        ).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.delete)).performClick()
        composeRule.onNodeWithText(activity.getString(R.string.cancel)).performClick()

        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun checkUnsyncedNotesAndLogOutLogsOutImmediatelyWhenAllNotesSynced() {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn false
        }
        var loggedOut = false
        var exported = false

        LogoutSafetyUtils.checkUnsyncedNotesAndLogOut(
            context = activity,
            scope = activity.lifecycleScope,
            repository = repository,
            inFlight = null,
            onExportUnsynced = { exported = true },
            onLogOut = { loggedOut = true },
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(loggedOut)
        assertFalse(exported)
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun checkUnsyncedNotesAndLogOutShowsDestructiveWarningDialogWhenUnsyncedNotesExist() {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn true
        }
        var loggedOut = false
        var exported = false

        LogoutSafetyUtils.checkUnsyncedNotesAndLogOut(
            context = activity,
            scope = activity.lifecycleScope,
            repository = repository,
            inFlight = null,
            onExportUnsynced = { exported = true },
            onLogOut = { loggedOut = true },
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(loggedOut)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertNotNull(dialog)
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
        )
        val positiveButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        assertEquals(activity.getString(R.string.log_out_anyway), positiveButton.text.toString())
        assertEquals(activity.getColor(R.color.text_button_red), positiveButton.currentTextColor)
        assertEquals(
            activity.getString(R.string.export_unsynced_notes),
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString()
        )
        assertEquals(
            activity.getString(R.string.cancel),
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString()
        )

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(exported)
        assertFalse(loggedOut)
    }

    @Test
    fun checkUnsyncedNotesAndLogOutFailsClosedWhenRepositoryThrows() {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doThrow IllegalStateException("bucket unavailable")
        }
        var loggedOut = false

        LogoutSafetyUtils.checkUnsyncedNotesAndLogOut(
            context = activity,
            scope = activity.lifecycleScope,
            repository = repository,
            inFlight = null,
            onExportUnsynced = {},
            onLogOut = { loggedOut = true },
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(loggedOut)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
        )
    }

    @Test
    fun createExportDocumentIntentBuildsOpenableJsonCreateIntent() {
        val intent = LogoutSafetyUtils.createExportDocumentIntent(activity)

        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertTrue(intent.categories.contains(Intent.CATEGORY_OPENABLE))
        assertEquals("application/json", intent.type)
        assertEquals(activity.getString(R.string.export_file), intent.getStringExtra(Intent.EXTRA_TITLE))
    }
}
