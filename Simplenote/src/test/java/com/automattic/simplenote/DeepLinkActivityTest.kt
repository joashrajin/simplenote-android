package com.automattic.simplenote

import android.app.Application
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class DeepLinkActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun resetSignedInState() {
        ScreenshotDataOverrides.notesRepository = null
        ScreenshotAccountRepository.loggedIn = false
        ScreenshotAccountRepository.email = null
        ScreenshotAccountRepository.tokenLogins.clear()
        LoginLinkRequests.clear(context)
        PreferenceManager.getDefaultSharedPreferences(context).edit().remove(PrefUtils.PREF_ACCOUNT_REQUIRED).commit()
    }

    @Test
    fun signedInMagicLinkForwardsAlreadyLoggedInState() {
        ScreenshotAccountRepository.loggedIn = true
        val deepLinkIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://app.simplenote.com/login?email=dGVzdEBleGFtcGxlLmNvbQ==&auth_code=code")
        )
        val activity = Robolectric.buildActivity(DeepLinkActivity::class.java, deepLinkIntent)
            .create()
            .get()

        val startedIntent = shadowOf(activity).nextStartedActivity

        assertTrue(startedIntent.getBooleanExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, false))
    }

    @Test
    fun signedInLoginLinkForThatEmailOnlyOpensTheApp() {
        ScreenshotAccountRepository.loggedIn = true
        ScreenshotAccountRepository.email = EMAIL

        val activity = launch(LOGIN_LINK)

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun loginLinkWithoutEmailOpensAppWithoutSigningIn() {
        val activity = launch("simplenote://login?token=$TOKEN")

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun loginLinkWithInvalidBase64EmailOpensAppWithoutSigningIn() {
        val activity = launch("simplenote://login?email=!!!notbase64!!!&token=$TOKEN")

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun loginLinkWithoutTokenOpensAppWithoutSigningIn() {
        val activity = launch("simplenote://login?email=$ENCODED_EMAIL")

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun loginLinkWhileRestoredNotesWaitOpensTheAppWithoutSigningIn() {
        RestoredNotes.keep(context, EMAIL)

        val activity = launch(LOGIN_LINK)

        assertOpenedAppWithoutSigningIn(activity)
        assertEquals(context.getString(R.string.restored_notes_log_in_here), ShadowToast.getTextOfLatestToast())
        RestoredNotes.forget(context)
    }

    @Test
    fun signedOutLoginLinkAsksBeforeSigningIn() {
        LoginLinkRequests.record(context, EMAIL)
        val activity = launch(LOGIN_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.login_link_confirm_message, EMAIL),
            dialog.findViewById<TextView>(android.R.id.message)?.text.toString()
        )
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun confirmingSignedOutLoginLinkSignsIn() {
        val activity = launch(LOGIN_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf<Pair<String?, String?>>(EMAIL to TOKEN), ScreenshotAccountRepository.tokenLogins)
        assertNotNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun cancellingSignedOutLoginLinkOpensAppWithoutSigningIn() {
        val activity = launch(LOGIN_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun dismissingSignedOutLoginLinkWithBackOpensAppWithoutSigningIn() {
        val activity = launch(LOGIN_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.cancel()
        shadowOf(Looper.getMainLooper()).idle()

        assertOpenedAppWithoutSigningIn(activity)
    }

    @Test
    fun destroyingActivityWhileAskingNeitherSignsInNorOpensApp() {
        val controller = Robolectric.buildActivity(DeepLinkActivity::class.java, viewIntent(LOGIN_LINK)).setup()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(dialog.isShowing)
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun signedOutAuthCodeLinkAsksBeforeStartingTheCodeLogin() {
        LoginLinkRequests.record(context, EMAIL)
        val activity = launch(AUTH_CODE_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.login_link_confirm_message, EMAIL),
            dialog.findViewById<TextView>(android.R.id.message)?.text.toString()
        )
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun signedOutAppSchemeAuthCodeLinkAsksBeforeStartingTheCodeLogin() {
        val activity = launch("simplenote://login?email=$ENCODED_EMAIL&auth_code=$AUTH_CODE")

        assertTrue((ShadowDialog.getLatestDialog() as AlertDialog).isShowing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun confirmingSignedOutAuthCodeLinkStartsTheCodeLogin() {
        val activity = launch(AUTH_CODE_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, startedIntent.component?.className)
        assertTrue(startedIntent.getBooleanExtra(SimplenoteAuthenticationActivity.KEY_IS_MAGIC_LINK, false))
        assertEquals(EMAIL, startedIntent.getStringExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_KEY))
        assertEquals(AUTH_CODE, startedIntent.getStringExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_CODE))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun cancellingSignedOutAuthCodeLinkOpensAppWithoutStartingTheCodeLogin() {
        val activity = launch(AUTH_CODE_LINK)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertNotEquals(SimplenoteAuthenticationActivity::class.java.name, startedIntent.component?.className)
        assertFalse(startedIntent.getBooleanExtra(SimplenoteAuthenticationActivity.KEY_IS_MAGIC_LINK, false))
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun loginLinkNotRequestedFromThisAppShowsTheWarning() {
        val activity = launch(LOGIN_LINK)

        assertShowsUnrequestedWarning(activity)
    }

    @Test
    fun loginLinkForADifferentEmailThanRequestedShowsTheWarning() {
        LoginLinkRequests.record(context, "someone.else@example.com")
        val activity = launch(LOGIN_LINK)

        assertShowsUnrequestedWarning(activity)
    }

    @Test
    fun loginLinkAfterTheRequestExpiredShowsTheWarning() {
        val requestedAt = System.currentTimeMillis() - LoginLinkRequests.MAX_REQUEST_AGE_MILLIS - 60_000L
        LoginLinkRequests.record(context, EMAIL, requestedAt)
        val activity = launch(LOGIN_LINK)

        assertShowsUnrequestedWarning(activity)
    }

    @Test
    fun confirmingTheUnrequestedWarningStillSignsIn() {
        val activity = launch(LOGIN_LINK)
        assertShowsUnrequestedWarning(activity)

        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf<Pair<String?, String?>>(EMAIL to TOKEN), ScreenshotAccountRepository.tokenLogins)
        assertNotNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun confirmingARequestedLoginLinkClearsTheRequest() {
        LoginLinkRequests.record(context, EMAIL)
        launch(LOGIN_LINK)

        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf<Pair<String?, String?>>(EMAIL to TOKEN), ScreenshotAccountRepository.tokenLogins)
        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL))
    }

    @Test
    fun authCodeLinkNotRequestedFromThisAppShowsTheWarning() {
        val activity = launch(AUTH_CODE_LINK)

        assertShowsUnrequestedWarning(activity)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun authCodeLinkForADifferentEmailThanRequestedShowsTheWarning() {
        LoginLinkRequests.record(context, "someone.else@example.com")
        val activity = launch(AUTH_CODE_LINK)

        assertShowsUnrequestedWarning(activity)
    }

    @Test
    fun noteLinkOpensNoteEditorOnPhoneWhenSignedIn() {
        ScreenshotAccountRepository.loggedIn = true
        val note = Note("abc-123").apply {
            isMarkdownEnabled = true
            isPreviewEnabled = true
        }
        val repository = mock<NotesRepository>()
        runBlocking {
            org.mockito.Mockito.`when`(repository.getNote("abc-123")).thenReturn(note)
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch("simplenote://note/abc-123")
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(NoteEditorActivity::class.java.name, startedIntent.component?.className)
        assertEquals("abc-123", startedIntent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(startedIntent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(startedIntent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        assertEquals(
            Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK,
            startedIntent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun noteLinkOpensNotesActivityWithNoteIdOnLargeScreenLandscapeTablet() {
        ScreenshotAccountRepository.loggedIn = true
        val note = Note("tablet-note-1").apply {
            isDeleted = true
        }
        val repository = mock<NotesRepository>()
        runBlocking {
            org.mockito.Mockito.`when`(repository.getNote("tablet-note-1")).thenReturn(note)
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch("simplenote://note/tablet-note-1")
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals("tablet-note-1", startedIntent.getStringExtra(NotesActivity.KEY_OPEN_NOTE_ID))
        assertNotEquals(NoteEditorActivity::class.java.name, startedIntent.component?.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun malformedNoteLinkShowsOpenNoteErrorAndOpensNotesActivity() {
        ScreenshotAccountRepository.loggedIn = true

        val activity = launch("simplenote://note/invalid!id")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(activity.getString(R.string.open_note_error), ShadowToast.getTextOfLatestToast())
        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertNotEquals(NoteEditorActivity::class.java.name, startedIntent.component?.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun missingNoteLinkShowsOpenNoteErrorAndOpensNotesActivity() {
        ScreenshotAccountRepository.loggedIn = true
        val repository = mock<NotesRepository>()
        runBlocking {
            org.mockito.Mockito.`when`(repository.getNote("missing-id")).thenReturn(null)
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch("simplenote://note/missing-id")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(activity.getString(R.string.open_note_error), ShadowToast.getTextOfLatestToast())
        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertNotEquals(NoteEditorActivity::class.java.name, startedIntent.component?.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun noteLinkWhileSignedOutWithAccountRequiredRoutesToNotesActivity() {
        ScreenshotAccountRepository.loggedIn = false
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
            .commit()

        val activity = launch("simplenote://note/abc-123")
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertNotEquals(NoteEditorActivity::class.java.name, startedIntent.component?.className)
        assertNull(startedIntent.getStringExtra(NotesActivity.KEY_OPEN_NOTE_ID))
        assertTrue(activity.isFinishing)
    }

    // With the default launch mode, the link that started the app's task only brings that task to the front.
    @Test
    fun aLinkIsDeliveredToTheAppsOwnTaskEvenWhenItStartedThatTask() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, DeepLinkActivity::class.java), 0)

        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
        assertEquals(context.packageName, info.taskAffinity)
        assertEquals(0, info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS)
    }

    @Test
    fun linkArrivingWhileTheLoginDialogWaitsStartsOverWithThatLink() {
        val controller = Robolectric.buildActivity(DeepLinkActivity::class.java, viewIntent(LOGIN_LINK)).setup()
        val activity = controller.get()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        controller.newIntent(viewIntent(AUTH_CODE_LINK))

        assertTrue(activity.isFinishing)
        val restarted = shadowOf(activity).nextStartedActivity
        assertEquals(Uri.parse(AUTH_CODE_LINK), restarted.data)
        assertEquals(DeepLinkActivity::class.java.name, restarted.component?.className)
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        controller.pause().stop().destroy()
        assertFalse(dialog.isShowing)
    }

    private fun dialogMessage(): String =
        (ShadowDialog.getLatestDialog() as AlertDialog).findViewById<TextView>(android.R.id.message)?.text.toString()

    private fun assertShowsUnrequestedWarning(activity: DeepLinkActivity) {
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(activity.getString(R.string.login_link_unrequested_warning_message), dialogMessage())
        assertFalse(dialogMessage().contains(EMAIL))
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        assertFalse(activity.isFinishing)
    }

    private fun launch(link: String): DeepLinkActivity =
        Robolectric.buildActivity(DeepLinkActivity::class.java, viewIntent(link)).setup().get()

    private fun viewIntent(link: String) =
        Intent(context, DeepLinkActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(link))

    private fun assertOpenedAppWithoutSigningIn(activity: DeepLinkActivity) {
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertFalse(startedIntent.getBooleanExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, false))
        assertTrue(activity.isFinishing)
    }

    private companion object {
        const val EMAIL = "test@example.com"
        const val ENCODED_EMAIL = "dGVzdEBleGFtcGxlLmNvbQ=="
        const val TOKEN = "token123"
        const val LOGIN_LINK = "simplenote://login?email=$ENCODED_EMAIL&token=$TOKEN"
        const val AUTH_CODE = "123456"
        const val AUTH_CODE_LINK = "https://app.simplenote.com/login?email=$ENCODED_EMAIL&auth_code=$AUTH_CODE"
    }
}
