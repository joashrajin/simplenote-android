package com.automattic.simplenote.authentication

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.os.bundleOf
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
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
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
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
        assertEquals(false, logInArgs.getBoolean("IS_SIGNUP_KEY"))
    }

    @Test
    fun signUpShowsTheEmailConfirmationCopyWithTheEmailInBold() {
        attach(ConfirmationFragment.newInstance(EMAIL, true))

        assertMessage(R.string.email_confirmation_text, EMAIL)
    }

    @Test
    fun logInShowsTheMagicLinkCopyWithTheEmailInBold() {
        attach(ConfirmationFragment.newInstance(EMAIL, false))

        assertMessage(R.string.magic_link_request_login_dialog, EMAIL)
    }

    @Test
    fun missingSignUpFlagFallsBackToTheSignUpCopy() {
        attach(ConfirmationFragment().apply { arguments = bundleOf("CONFIRMATION_EMAIL_KEY" to EMAIL) })

        assertMessage(R.string.email_confirmation_text, EMAIL)
    }

    @Test
    fun supportLineLinksTheSupportEmailAndOpensAMailToIt() {
        val activity = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val text = shownText(AuthTags.SENT_SUPPORT)

        assertEquals(String.format(context.getString(R.string.support_text), SUPPORT_EMAIL), text.text)
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals("mailto:$SUPPORT_EMAIL", (link.item as LinkAnnotation.Url).url)
        assertEquals(SUPPORT_EMAIL, text.text.substring(link.start, link.end))
        // A hardware keyboard has to show where it is.
        val focused = (link.item as LinkAnnotation.Url).styles?.focusedStyle
        assertTrue(focused != null && focused.background != Color.Unspecified)

        node(AuthTags.SENT_SUPPORT).performFirstLinkClick()
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("mailto:$SUPPORT_EMAIL", started.dataString)
    }

    @Test
    fun theSupportLinkDoesNothingWithoutAMailApp() {
        val activity = attach(ConfirmationFragment.newInstance(EMAIL, true))
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).checkActivities(true)

        node(AuthTags.SENT_SUPPORT).performFirstLinkClick()

        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun nullEmailIsRenderedAsEmptyStringInsteadOfLiteralNull() {
        attach(ConfirmationFragment.newInstance(null, true))

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, shownText(AuthTags.SENT_MESSAGE).text)
    }

    @Test
    fun htmlCharactersInEmailAreEscapedAndRenderedLiterallyInBold() {
        val htmlEmail = "a&<b>@example.com"
        attach(ConfirmationFragment.newInstance(htmlEmail, true))

        assertMessage(R.string.email_confirmation_text, htmlEmail)
    }

    @Test
    fun missingArgumentsDoNotCrashOrRenderLiteralNull() {
        attach(ConfirmationFragment())

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, shownText(AuthTags.SENT_MESSAGE).text)
    }

    @Test
    fun mailIconIsNotReadOut() {
        attach(ConfirmationFragment.newInstance(EMAIL, true))

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true)
            .assertCountEquals(0)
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
        ScreenshotHarness.settle()

        node(AuthTags.SENT_CHANGE).performClick()
        composeRule.waitForIdle()
        activity.supportFragmentManager.executePendingTransactions()

        assertTrue(
            activity.supportFragmentManager
                .findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG) is SignupFragment,
        )
    }

    @Test
    fun resendWithoutNetworkShowsNetworkErrorToastAndKeepsButtonEnabled() {
        val activity = attach(ConfirmationFragment.newInstance(EMAIL, true))
        setNetworkAvailable(activity, false)

        clickResend()

        node(AuthTags.SENT_RESEND).assertIsEnabled()
        assertEquals(
            context.getString(R.string.simperium_dialog_message_network),
            ShadowToast.getTextOfLatestToast(),
        )
        assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun resendRemembersTheRequestAndShowsThatItIsSigningUp() = withStalledNetwork {
        LoginLinkRequests.clear(context)
        val activity = attach(ConfirmationFragment.newInstance(EMAIL, true))
        setNetworkAvailable(activity, true)

        clickResend()

        assertTrue(LoginLinkRequests.isRecentRequest(context, EMAIL))
        val progress = activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
        assertEquals(
            context.getString(R.string.simperium_dialog_progress_signing_up),
            progress?.requireArguments()?.getString("KEY_MESSAGE"),
        )
        resendIsDisabledBehindTheDialog()
    }

    @Test
    fun resendSuccessStartsCooldownReenablesAfterTimerAndPersistsAcrossRotation() {
        val scenario = launchInScenario()
        try {
            setSignupState(scenario, SignupUiState.Success(EMAIL))

            node(AuthTags.SENT_RESEND).assertIsNotEnabled()
            assertEquals(
                context.getString(R.string.confirmation_resend_email_success, EMAIL),
                ShadowToast.getTextOfLatestToast(),
            )
            assertTrue(Regex("""Resend email \(\d+s\)""").matches(shownText(AuthTags.SENT_RESEND).text))

            scenario.recreate()
            ScreenshotHarness.settle()

            node(AuthTags.SENT_RESEND).assertIsNotEnabled()
            assertTrue(Regex("""Resend email \(\d+s\)""").matches(shownText(AuthTags.SENT_RESEND).text))

            shadowOf(Looper.getMainLooper())
                .idleFor(ResendCooldownController.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)

            node(AuthTags.SENT_RESEND).assertIsEnabled()
                .assertTextEquals(context.getString(R.string.confirmation_resend_email))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendErrorShowsToastAndLeavesButtonEnabled() {
        val scenario = launchInScenario()
        try {
            setSignupState(scenario, SignupUiState.Error)

            node(AuthTags.SENT_RESEND).assertIsEnabled()
            assertEquals(
                context.getString(R.string.dialog_message_signup_error),
                ShadowToast.getTextOfLatestToast(),
            )
            scenario.onActivity {
                assertNull(it.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun resendStaysDisabledThroughRecreationUntilTheResult() = withStalledNetwork {
        val scenario = launchInScenario()
        try {
            scenario.onActivity { setNetworkAvailable(it, true) }
            clickResend()
            resendIsDisabledBehindTheDialog()

            scenario.recreate()
            ScreenshotHarness.settle()

            resendIsDisabledBehindTheDialog()

            setSignupState(scenario, SignupUiState.Error)

            node(AuthTags.SENT_RESEND).assertIsEnabled()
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
        ScreenshotHarness.settle()
        setNetworkAvailable(first.get(), true)
        clickResend()
        resendIsDisabledBehindTheDialog()
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()

        // A new activity given only the saved state has no ViewModel left, as after process death.
        Robolectric.buildActivity(HiltTestActivity::class.java).setup(state)
        ScreenshotHarness.settle()

        node(AuthTags.SENT_RESEND).assertIsEnabled()
    }

    private fun node(tag: String) = composeRule.onNodeWithTag(tag)

    private fun shownText(tag: String): AnnotatedString =
        node(tag).fetchSemanticsNode().config[SemanticsProperties.Text].single()

    private fun clickResend() {
        node(AuthTags.SENT_RESEND).performClick()
        composeRule.waitForIdle()
    }

    // The progress dialog is its own window, so the screen behind it is still there to ask.
    private fun resendIsDisabledBehindTheDialog() {
        node(AuthTags.SENT_RESEND).assertIsNotEnabled()
    }

    private fun assertMessage(stringRes: Int, email: String) {
        val text = shownText(AuthTags.SENT_MESSAGE)
        assertEquals(String.format(context.getString(stringRes), email), text.text)
        val bold = text.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals(email, text.text.substring(bold.start, bold.end))
    }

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
        ScreenshotHarness.settle()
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
        ScreenshotHarness.settle()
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

    private fun attach(fragment: ConfirmationFragment): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        ScreenshotHarness.settle()
        return activity
    }

    private companion object {
        const val EMAIL = "alice@example.com"
        const val SUPPORT_EMAIL = "support@simplenote.com"
        const val FRAGMENT_TAG = "confirmation_fragment"
    }
}
