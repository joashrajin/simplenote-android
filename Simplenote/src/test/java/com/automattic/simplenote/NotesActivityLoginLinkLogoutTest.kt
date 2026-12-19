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
import org.mockito.MockedStatic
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

/** Logging out from the dialog a login link opens while an account is already signed in. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityLoginLinkLogoutTest {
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
    fun unsyncedNotesAreWarnedAboutBeforeLoggingOut() = mockStatic(AuthUtils::class.java).use { authUtils ->
        val activity = launchFromLoginLink(hasUnsyncedNotes = true)

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertFalse(activity.isFinishing)
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            latestDialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
        )

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertLoggedOut(authUtils, activity)
    }

    @Test
    fun cancellingTheWarningKeepsTheAccountSignedIn() = mockStatic(AuthUtils::class.java).use { authUtils ->
        val activity = launchFromLoginLink(hasUnsyncedNotes = true)

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)
        clickLatestDialogButton(DialogInterface.BUTTON_NEGATIVE)

        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun syncedNotesLogOutWithoutAWarning() = mockStatic(AuthUtils::class.java).use { authUtils ->
        val activity = launchFromLoginLink(hasUnsyncedNotes = false)

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertLoggedOut(authUtils, activity)
    }

    private fun assertLoggedOut(authUtils: MockedStatic<AuthUtils>, activity: NotesActivity) {
        authUtils.verify { AuthUtils.logOut(activity) }
        assertTrue(activity.isFinishing)
    }

    private fun latestDialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun clickLatestDialogButton(button: Int) {
        latestDialog().getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun launchFromLoginLink(hasUnsyncedNotes: Boolean): NotesActivity {
        val signedInUser = mock<User> { on { email } doReturn "user@example.com" }
        val intent = Intent(ApplicationProvider.getApplicationContext(), NotesActivity::class.java)
            .putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).create()
        val activity = controller.get()
        activity.mSimperium = mock<Simperium> {
            on { needsAuthorization() } doReturn false
            on { user } doReturn signedInUser
        }
        activity.notesRepository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn hasUnsyncedNotes
        }
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }
}
