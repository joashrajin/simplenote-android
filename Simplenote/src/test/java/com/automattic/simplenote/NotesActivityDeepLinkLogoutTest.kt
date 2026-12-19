package com.automattic.simplenote

import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executor

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityDeepLinkLogoutTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun alreadyLoggedInDialogGuardsLogoutWhenUnsyncedNotesExist() {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn true
        }
        val activity = launchWithAlreadyLoggedInIntent(repository)

        mockStatic(AuthUtils::class.java).use { authUtils ->
            val alreadyLoggedInDialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertEquals(
                activity.getString(R.string.dialog_already_logged_in_title),
                alreadyLoggedInDialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString(),
            )

            alreadyLoggedInDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            authUtils.verify({ AuthUtils.logOut(any()) }, never())
            assertFalse(activity.isFinishing)

            val unsyncedDialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertEquals(
                activity.getString(R.string.unsynced_notes),
                unsyncedDialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString(),
            )
            assertEquals(
                activity.getString(R.string.unsynced_notes_message),
                unsyncedDialog.findViewById<TextView>(android.R.id.message)?.text?.toString(),
            )
            val logOutAnyway = unsyncedDialog.getButton(DialogInterface.BUTTON_POSITIVE)
            assertEquals(activity.getString(R.string.log_out_anyway), logOutAnyway.text.toString())
            assertEquals(activity.getColor(R.color.text_button_red), logOutAnyway.currentTextColor)
            assertEquals(
                activity.getString(R.string.export_unsynced_notes),
                unsyncedDialog.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString(),
            )
            assertEquals(
                activity.getString(R.string.cancel),
                unsyncedDialog.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString(),
            )

            logOutAnyway.performClick()
            shadowOf(Looper.getMainLooper()).idle()

            authUtils.verify { AuthUtils.logOut(activity) }
            assertTrue(activity.isFinishing)
        }
    }

    @Test
    fun alreadyLoggedInDialogLogsOutImmediatelyWhenNoUnsyncedNotesExist() {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn false
        }
        val activity = launchWithAlreadyLoggedInIntent(repository)

        mockStatic(AuthUtils::class.java).use { authUtils ->
            val alreadyLoggedInDialog = ShadowDialog.getLatestDialog() as AlertDialog
            alreadyLoggedInDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            authUtils.verify { AuthUtils.logOut(activity) }
            assertTrue(activity.isFinishing)
        }
    }

    private fun launchWithAlreadyLoggedInIntent(repository: NotesRepository): NotesActivity {
        val loggedInUser = mock<User> {
            on { email } doReturn "user@example.com"
        }
        val simperium = mock<Simperium> {
            on { needsAuthorization() } doReturn false
            on { user } doReturn loggedInUser
        }
        val intent = Intent(ApplicationProvider.getApplicationContext(), NotesActivity::class.java)
            .putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).create()
        val activity = controller.get()
        activity.mSimperium = simperium
        activity.notesRepository = repository
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }
}
