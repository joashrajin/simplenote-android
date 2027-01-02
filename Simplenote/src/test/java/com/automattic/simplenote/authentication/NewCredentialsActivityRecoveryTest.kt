package com.automattic.simplenote.authentication

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AccountVerificationEmailHandler
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NewCredentialsActivityRecoveryTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun forgotPasswordFooterUrlContainsEncodedEmailWithoutArrayArtifact() {
        val activity = launchLogin(EMAIL_WITH_PLUS)
        registerFakeBrowser(activity)

        composeRule.onNodeWithTag(AuthTags.LINK).performScrollTo().performClick()
        composeRule.waitForIdle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        val url = startedIntent.dataString!!
        assertFalse(url.contains("[Ljava.lang.Object;@"))
        assertEquals("https://app.simplenote.com/forgot/?email=user%2Btag%40example.com", url)
    }

    @Test
    fun loginResetDialogUrlContainsEncodedEmailWithoutArrayArtifact() {
        val activity = launchLogin(EMAIL_WITH_PLUS)
        registerFakeBrowser(activity)

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showDialogErrorLoginReset")
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        val url = startedIntent.dataString!!
        assertFalse(url.contains("[Ljava.lang.Object;@"))
        assertEquals(
            "https://app.simplenote.com/reset/?redirect=simplenote://launch&email=user%2Btag%40example.com",
            url,
        )
    }

    @Test
    fun compromisedPasswordDialogUrlContainsEncodedEmailWithoutArrayArtifact() {
        val activity = launchLogin(EMAIL_WITH_PLUS)
        registerFakeBrowser(activity)

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showCompromisedPasswordDialog")
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        val url = startedIntent.dataString!!
        assertFalse(url.contains("[Ljava.lang.Object;@"))
        assertEquals(
            "https://app.simplenote.com/reset/?redirect=simplenote://launch&email=user%2Btag%40example.com",
            url,
        )
    }

    @Test
    fun loginResetDialogClearsPasswordOnlyWhenBrowserIsInstalled() {
        val activity = launchLogin(EMAIL)
        val password = activity.form.password
        password.setTextAndPlaceCursorAtEnd(PASSWORD)

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showDialogErrorLoginReset")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(PASSWORD, password.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
        val fallbackDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(
            activity.getString(R.string.simperium_error_browser),
            fallbackDialog.findViewById<TextView>(android.R.id.message)?.text.toString(),
        )

        registerFakeBrowser(activity)
        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showDialogErrorLoginReset")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("", password.text.toString())
        assertNotNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun compromisedPasswordDialogClearsPasswordOnlyWhenBrowserIsInstalled() {
        val activity = launchLogin(EMAIL)
        val password = activity.form.password
        password.setTextAndPlaceCursorAtEnd(PASSWORD)

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showCompromisedPasswordDialog")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(PASSWORD, password.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
        val fallbackDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(
            activity.getString(R.string.simperium_error_browser),
            fallbackDialog.findViewById<TextView>(android.R.id.message)?.text.toString(),
        )

        registerFakeBrowser(activity)
        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showCompromisedPasswordDialog")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("", password.text.toString())
        assertNotNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun hiddenEmailMessageDisplaysEmailTextCleanly() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
            .putExtra(Intent.EXTRA_EMAIL, EMAIL)
            .putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
        Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()

        composeRule.onNodeWithTag(AuthTags.ACCOUNT_MESSAGE).assertTextContains(EMAIL, substring = true)
    }

    @Test
    fun unverifiedAccountDialogResendShowsProgressAndToastOnSuccess() {
        val activity = launchLogin(EMAIL)
        setNetworkAvailable(activity, true)
        var capturedHandler: AccountVerificationEmailHandler? = null

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandler = invocation.getArgument(1)
                    Unit
                }

            activity.showUnverifiedAccountDialog()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertEquals(
                activity.getString(R.string.simperium_resend_verification_email),
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString(),
            )

            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            assertNotNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            assertNotNull(capturedHandler)

            capturedHandler!!.onSuccess("https://app.simplenote.com/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            assertEquals(activity.getString(R.string.toast_email_sent), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun unverifiedAccountDialogResendShowsRetryableErrorOnFailure() {
        val activity = launchLogin(EMAIL)
        setNetworkAvailable(activity, true)
        val capturedHandlers = mutableListOf<AccountVerificationEmailHandler>()

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandlers.add(invocation.getArgument(1))
                    Unit
                }

            activity.showUnverifiedAccountDialog()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            capturedHandlers.first().onFailure(RuntimeException("500"), "https://app.simplenote.com/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            val errorDialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(errorDialog.isShowing)
            assertEquals(
                activity.getString(R.string.verification_email_send_error),
                errorDialog.findViewById<TextView>(android.R.id.message)?.text.toString(),
            )
            assertEquals(
                activity.getString(R.string.retry),
                errorDialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString(),
            )

            errorDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, capturedHandlers.size)
        }
    }

    @Test
    fun resendResultAfterRecreationClosesTheRetainedProgressDialog() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val controller = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()
        controller.get().form.email.setTextAndPlaceCursorAtEnd(EMAIL)
        setNetworkAvailable(controller.get(), true)
        var capturedHandler: AccountVerificationEmailHandler? = null

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandler = invocation.getArgument(1)
                    Unit
                }

            controller.get().showUnverifiedAccountDialog()
            (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            controller.recreate()
            capturedHandler!!.onSuccess("https://app.simplenote.com/account/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()
            val activity = controller.get()
            activity.supportFragmentManager.executePendingTransactions()

            assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            assertEquals(activity.getString(R.string.toast_email_sent), ShadowToast.getTextOfLatestToast())
        }
    }

    private fun launchLogin(email: String): NewCredentialsActivity {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val activity = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup().get()
        activity.form.email.setTextAndPlaceCursorAtEnd(email)
        return activity
    }

    private fun registerFakeBrowser(activity: NewCredentialsActivity) {
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url)))
        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.browser"
                name = "com.example.browser.BrowserActivity"
            }
        }
        shadowOf(activity.packageManager).addResolveInfoForIntent(browserIntent, resolveInfo)
    }

    private fun setNetworkAvailable(activity: NewCredentialsActivity, available: Boolean) {
        val connectivityManager = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        if (available) {
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(connectivityManager).setNetworkCapabilities(network, capabilities)
        } else {
            shadowOf(connectivityManager).setNetworkCapabilities(network, null)
        }
    }

    private companion object {
        const val EMAIL = "user@example.com"
        const val EMAIL_WITH_PLUS = "user+tag@example.com"
        const val PASSWORD = "secret-password"
    }
}
