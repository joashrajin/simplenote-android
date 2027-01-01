package com.automattic.simplenote.authentication

import android.content.Context
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ConfirmationFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @Test
    fun newInstanceWritesTheEmailAndSignUpFlagUnderFixedKeys() {
        val signUp = ConfirmationFragment.newInstance(EMAIL, true)
        val signUpArgs = signUp.requireArguments()
        assertEquals(setOf("CONFIRMATION_EMAIL_KEY", "IS_SIGNUP_KEY"), signUpArgs.keySet())
        assertEquals(EMAIL, signUpArgs.getString("CONFIRMATION_EMAIL_KEY"))
        assertTrue(signUpArgs.getBoolean("IS_SIGNUP_KEY"))

        val logIn = ConfirmationFragment.newInstance(EMAIL, false)
        val logInArgs = logIn.requireArguments()
        assertEquals(EMAIL, logInArgs.getString("CONFIRMATION_EMAIL_KEY"))
        assertFalse(logInArgs.getBoolean("IS_SIGNUP_KEY"))
    }

    @Test
    fun signUpShowsTheEmailConfirmationCopyWithTheEmailInBold() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun logInShowsTheMagicLinkCopyWithTheEmailInBold() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, false))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.magic_link_request_login_dialog), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun missingSignUpFlagFallsBackToTheSignUpCopy() {
        val fragment = ConfirmationFragment().apply {
            arguments = bundleOf("CONFIRMATION_EMAIL_KEY" to EMAIL)
        }
        val attached = attach(fragment)
        val emailView = attached.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun supportLineLinksTheSupportEmailAndIsClickable() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val supportView = fragment.requireView().findViewById<TextView>(R.id.support_text)

        assertTrue(supportView.movementMethod is LinkMovementMethod)
        val spanned = supportView.text as Spanned
        assertEquals(
            String.format(context.getString(R.string.support_text), SUPPORT_EMAIL),
            spanned.toString(),
        )
        val links = spanned.getSpans(0, spanned.length, URLSpan::class.java)
        assertEquals(1, links.size)
        assertEquals("mailto:$SUPPORT_EMAIL", links[0].url)
        assertEquals(
            SUPPORT_EMAIL,
            spanned.subSequence(spanned.getSpanStart(links[0]), spanned.getSpanEnd(links[0])).toString(),
        )
    }

    @Test
    fun nullEmailIsRenderedAsEmptyStringInsteadOfLiteralNull() {
        val fragment = attach(ConfirmationFragment.newInstance(null, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, emailView.text.toString())
        assertFalse(emailView.text.toString().contains("null"))
    }

    @Test
    fun htmlCharactersInEmailAreEscapedAndRenderedLiterallyInBold() {
        val htmlEmail = "a&<b>@example.com"
        val fragment = attach(ConfirmationFragment.newInstance(htmlEmail, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), htmlEmail),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, htmlEmail)
    }

    @Test
    fun missingArgumentsDoNotCrashOrRenderLiteralNull() {
        val fragment = attach(ConfirmationFragment())
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, emailView.text.toString())
        assertFalse(emailView.text.toString().contains("null"))
    }

    @Test
    fun mailIconIsMarkedNotImportantForAccessibility() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val icon = fragment.requireView().findViewById<View>(R.id.confirmation_mail_icon)

        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)
    }

    @Test
    fun changeEmailButtonPopsBackToSignupFragment() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java)
        val activity = controller.setup().get()
        activity.supportFragmentManager.executePendingTransactions()

        activity.supportFragmentManager.beginTransaction()
            .replace(
                R.id.fragment_container,
                ConfirmationFragment.newInstance(EMAIL, true),
                SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG,
            )
            .addToBackStack(null)
            .commit()
        activity.supportFragmentManager.executePendingTransactions()

        val confirmation = activity.supportFragmentManager
            .findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG) as ConfirmationFragment
        confirmation.requireView().findViewById<Button>(R.id.change_email_button).performClick()
        activity.supportFragmentManager.executePendingTransactions()

        assertTrue(
            activity.supportFragmentManager
                .findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG) is SignupFragment,
        )
    }

    @Test
    fun resendWithoutNetworkShowsNetworkErrorToastAndKeepsButtonEnabled() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        setNetworkAvailable(fragment.requireContext(), false)

        val resendButton = fragment.requireView().findViewById<Button>(R.id.resend_email_button)
        resendButton.performClick()

        assertTrue(resendButton.isEnabled)
        assertEquals(
            context.getString(R.string.simperium_dialog_message_network),
            ShadowToast.getTextOfLatestToast(),
        )
        assertNull(fragment.parentFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun resendRemembersTheRequestAndShowsThatItIsSigningUp() = withStalledNetwork {
        LoginLinkRequests.clear(context)
        val scenario = launchInScenario()
        try {
            scenario.onActivity {
                setNetworkAvailable(it, true)
                resendButtonOf(it).performClick()
                it.supportFragmentManager.executePendingTransactions()

                assertFalse(resendButtonOf(it).isEnabled)
                assertTrue(LoginLinkRequests.isRecentRequest(context, EMAIL))
                val progress = it.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
                assertEquals(
                    context.getString(R.string.simperium_dialog_progress_signing_up),
                    progress?.requireArguments()?.getString("KEY_MESSAGE"),
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendSuccessStartsCooldownReenablesAfterTimerAndPersistsAcrossRotation() {
        val scenario = launchInScenario()
        try {
            setSignupState(scenario, SignupUiState.Success(EMAIL))

            scenario.onActivity { activity ->
                val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
                val resendButton = view.findViewById<Button>(R.id.resend_email_button)
                assertFalse(resendButton.isEnabled)
                assertEquals(
                    activity.getString(R.string.confirmation_resend_email_success, EMAIL),
                    ShadowToast.getTextOfLatestToast(),
                )
                assertTrue(Regex("""Resend email \(\d+s\)""").matches(resendButton.text.toString()))
            }

            scenario.recreate()
            ScreenshotHarness.settle()

            scenario.onActivity { activity ->
                val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
                val resendButton = view.findViewById<Button>(R.id.resend_email_button)
                assertFalse(resendButton.isEnabled)
                assertTrue(Regex("""Resend email \(\d+s\)""").matches(resendButton.text.toString()))
            }

            shadowOf(Looper.getMainLooper())
                .idleFor(ConfirmationFragment.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)

            scenario.onActivity { activity ->
                val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
                val resendButton = view.findViewById<Button>(R.id.resend_email_button)
                assertTrue(resendButton.isEnabled)
                assertEquals(
                    activity.getString(R.string.confirmation_resend_email),
                    resendButton.text.toString(),
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendErrorShowsToastAndLeavesButtonEnabled() {
        val scenario = launchInScenario()
        try {
            setSignupState(scenario, SignupUiState.Error)

            scenario.onActivity { activity ->
                val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
                val resendButton = view.findViewById<Button>(R.id.resend_email_button)
                assertTrue(resendButton.isEnabled)
                assertEquals(
                    activity.getString(R.string.dialog_message_signup_error),
                    ShadowToast.getTextOfLatestToast(),
                )
                assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendStaysDisabledThroughRecreationUntilTheResult() = withStalledNetwork {
        val scenario = launchInScenario()
        try {
            scenario.onActivity {
                setNetworkAvailable(it, true)
                resendButtonOf(it).performClick()
                assertFalse(resendButtonOf(it).isEnabled)
            }

            scenario.recreate()
            ScreenshotHarness.settle()

            scenario.onActivity { assertFalse(resendButtonOf(it).isEnabled) }

            setSignupState(scenario, SignupUiState.Error)

            scenario.onActivity { assertTrue(resendButtonOf(it).isEnabled) }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendIsEnabledAfterTheProcessDiesDuringTheRequest() = withStalledNetwork {
        val first = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        first.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, ConfirmationFragment.newInstance(EMAIL, true), FRAGMENT_TAG)
            .commitNow()
        setNetworkAvailable(first.get(), true)
        resendButtonOf(first.get()).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(resendButtonOf(first.get()).isEnabled)
        val state = Bundle()
        first.saveInstanceState(state)

        // A new activity given only the saved state has no ViewModel left, as after process death.
        val restored = Robolectric.buildActivity(HiltTestActivity::class.java).setup(state)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(resendButtonOf(restored.get()).isEnabled)
    }

    private fun resendButtonOf(activity: AppCompatActivity): Button =
        activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
            .requireView()
            .findViewById(R.id.resend_email_button)

    // Requests go to a local proxy that never answers, so none leaves the machine or finishes.
    private fun withStalledNetwork(block: () -> Unit) {
        val previous = ProxySelector.getDefault()
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(server.inetAddress, server.localPort))
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI) = listOf(proxy)
                override fun connectFailed(uri: URI, address: SocketAddress, e: IOException) = Unit
            })
            try {
                block()
            } finally {
                ProxySelector.setDefault(previous)
            }
        }
    }

    private fun launchInScenario(): ActivityScenario<HiltTestActivity> {
        val scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity {
            it.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, ConfirmationFragment.newInstance(EMAIL, true), FRAGMENT_TAG)
                .commitNow()
        }
        return scenario
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSignupState(scenario: ActivityScenario<HiltTestActivity>, state: SignupUiState) {
        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
            val viewModel = ViewModelProvider(fragment)[SignupViewModel::class.java]
            val liveData = SignupViewModel::class.java.getDeclaredField("_signupUiState")
                .apply { isAccessible = true }
                .get(viewModel) as MutableLiveData<SignupUiState>
            liveData.value = state
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setNetworkAvailable(context: Context, available: Boolean) {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        if (available) {
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(connectivityManager).setNetworkCapabilities(network, capabilities)
        } else {
            shadowOf(connectivityManager).setNetworkCapabilities(network, null)
        }
    }

    private fun attach(fragment: ConfirmationFragment): ConfirmationFragment {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    private fun assertSingleBoldSpan(spanned: Spanned, expectedText: String) {
        val spans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
            .filter { it.style == Typeface.BOLD }
        assertEquals(1, spans.size)
        val span = spans[0]
        assertEquals(
            expectedText,
            spanned.subSequence(spanned.getSpanStart(span), spanned.getSpanEnd(span)).toString(),
        )
    }

    private companion object {
        const val EMAIL = "alice@example.com"
        const val SUPPORT_EMAIL = "support@simplenote.com"
        const val FRAGMENT_TAG = "confirmation_fragment"
    }
}
