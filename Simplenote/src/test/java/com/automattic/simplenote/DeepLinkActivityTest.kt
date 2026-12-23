package com.automattic.simplenote

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.utils.LoginLinkRequests
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class DeepLinkActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun resetSignedInState() {
        ScreenshotAccountRepository.loggedIn = false
        ScreenshotAccountRepository.email = null
        ScreenshotAccountRepository.tokenLogins.clear()
        LoginLinkRequests.clear(context)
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

    private fun viewIntent(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link))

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
