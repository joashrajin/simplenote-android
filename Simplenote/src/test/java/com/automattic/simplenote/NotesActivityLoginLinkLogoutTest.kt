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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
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
    fun unsyncedNotesAreWarnedAboutBeforeLoggingOut() = mockAuthUtils().use { authUtils ->
        val activity = launchFromLoginLink { true }

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
        assertFalse(activity.isFinishing)
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            latestDialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
        )

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertLoggedOut(authUtils, activity)
    }

    @Test
    fun cancellingTheWarningKeepsTheAccountSignedIn() = mockAuthUtils().use { authUtils ->
        val activity = launchFromLoginLink { true }

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)
        clickLatestDialogButton(DialogInterface.BUTTON_NEGATIVE)

        authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun syncedNotesLogOutWithoutAWarning() = mockAuthUtils().use { authUtils ->
        val activity = launchFromLoginLink { false }

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertLoggedOut(authUtils, activity)
    }

    @Test
    fun theDialogStaysOpenWhileNotesAreChecked() = mockAuthUtils().use { authUtils ->
        val check = CompletableDeferred<Boolean>()
        val activity = launchFromLoginLink { check.await() }
        val dialog = latestDialog()

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        // Nothing can be written behind the dialog, and a second tap cannot start a second check.
        assertTrue(dialog.isShowing)
        assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)

        check.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(dialog.isShowing)
        assertLoggedOut(authUtils, activity)
    }

    @Test
    fun cancellingDuringTheCheckKeepsTheAccountSignedIn() = mockAuthUtils().use { authUtils ->
        val check = CompletableDeferred<Boolean>()
        val activity = launchFromLoginLink { check.await() }

        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)
        clickLatestDialogButton(DialogInterface.BUTTON_NEGATIVE)
        check.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun anImportInProgressBlocksLoggingOutWithoutAWarning() = mockAuthUtils().use { authUtils ->
        val activity = launchFromLoginLink { false }
        val import = startImport()
        try {
            clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

            assertStillSignedInWithTheImportMessage(authUtils, activity)
        } finally {
            finishImport(import)
        }
    }

    @Test
    fun anImportInProgressBlocksLogOutAnyway() = mockAuthUtils().use { authUtils ->
        val activity = launchFromLoginLink { true }
        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)
        val import = startImport()
        try {
            clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

            assertStillSignedInWithTheImportMessage(authUtils, activity)
        } finally {
            finishImport(import)
        }
    }

    @Test
    fun startLoginActivityIgnoresDuplicateTriggerWhileLogoutIsInFlightAndHandlesDestroyedActivity() =
        mockStatic(AuthUtils::class.java).use { authUtils ->
            var pendingCallback: Runnable? = null
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                pendingCallback = invocation.getArgument(1)
                null
            }
            val signedInUser = mock<User> { on { email } doReturn "user@example.com" }
            val controller = Robolectric.buildActivity(NotesActivity::class.java).create()
            val activity = controller.get()
            activity.mSimperium = mock<Simperium> {
                on { needsAuthorization() } doReturn false
                on { user } doReturn signedInUser
            }
            controller.start().resume().visible()
            shadowOf(Looper.getMainLooper()).idle()

            activity.startLoginActivity()
            activity.startLoginActivity()

            authUtils.verify({ AuthUtils.logOut(eq(activity), any()) }, times(1))
            assertEquals(null, shadowOf(activity).peekNextStartedActivityForResult())

            controller.pause().stop().destroy()
            pendingCallback!!.run()

            assertEquals(null, shadowOf(activity).peekNextStartedActivityForResult())
        }

    private fun mockAuthUtils(): MockedStatic<AuthUtils> = mockStatic(AuthUtils::class.java).apply {
        `when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
            invocation.getArgument<Runnable>(1).run()
            null
        }
    }

    private fun assertStillSignedInWithTheImportMessage(
        authUtils: MockedStatic<AuthUtils>,
        activity: NotesActivity,
    ) {
        authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.import_in_progress_log_out), ShadowToast.getTextOfLatestToast())
    }

    // An import started from Settings that is still saving notes; complete the result to end it.
    private fun startImport(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        PreferencesStreams.importNotes(scope, null, { gate.await(); 1 }, { })
        assertTrue(PreferencesStreams.isImportRunning)
        return gate
    }

    private fun finishImport(gate: CompletableDeferred<Unit>) {
        gate.complete(Unit)
        repeat(500) {
            if (!PreferencesStreams.isImportRunning) return
            Thread.sleep(10)
        }
        assertFalse(PreferencesStreams.isImportRunning)
    }

    private fun assertLoggedOut(authUtils: MockedStatic<AuthUtils>, activity: NotesActivity) {
        authUtils.verify { AuthUtils.logOut(eq(activity), any()) }
        assertTrue(activity.isFinishing)
    }

    private fun latestDialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun clickLatestDialogButton(button: Int) {
        latestDialog().getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun launchFromLoginLink(checkUnsyncedNotes: suspend () -> Boolean): NotesActivity {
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
            onBlocking { hasUnsyncedNotes() } doSuspendableAnswer { checkUnsyncedNotes() }
        }
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }
}
