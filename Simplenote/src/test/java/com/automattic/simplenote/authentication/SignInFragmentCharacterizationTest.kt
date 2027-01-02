package com.automattic.simplenote.authentication

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast

/**
 * Pins today's SignInFragment behaviour (magic-link request states, offline dialog, manual login extras and
 * the "log in manually" row) before the auth screens move to Compose.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SignInFragmentCharacterizationTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity { activity ->
            activity.setContentView(FrameLayout(activity).apply { id = R.id.fragment_container })
            activity.supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, SignInFragment(), SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
                .commitNow()
        }
        ScreenshotHarness.settle()
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun loadingStateShowsTheProgressDialogWithItsMessage() {
        setState(MagicLinkRequestUiState.Loading(R.string.magic_link_request_login_loading_message))

        scenario.onActivity { activity ->
            val dialogs = progressDialogs(activity)
            assertEquals(1, dialogs.size)
            assertEquals(
                activity.getString(R.string.magic_link_request_login_loading_message),
                dialogs.single().requireDialog().findViewById<TextView>(R.id.message).text.toString(),
            )
        }
    }

    @Test
    fun tooManyRequestsOpensManualLoginWithTheEmailAndShowsAToast() {
        typeEmail(EMAIL)
        setState(MagicLinkRequestUiState.Loading(R.string.magic_link_request_login_loading_message))

        setState(
            MagicLinkRequestUiState.Error(429, R.string.magic_link_error_too_many_requests_enter_password_message),
        )

        scenario.onActivity { activity ->
            assertTrue(progressDialogs(activity).isEmpty())
            assertManualLoginIntent(nextManualLoginIntent(activity), expectedEmail = EMAIL)
            assertEquals(
                activity.getString(R.string.magic_link_error_too_many_requests_enter_password_message),
                ShadowToast.getTextOfLatestToast(),
            )
        }
    }

    @Test
    fun otherErrorsOnlyShowAToast() {
        typeEmail(EMAIL)
        setState(MagicLinkRequestUiState.Loading(R.string.magic_link_request_login_loading_message))

        setState(MagicLinkRequestUiState.Error(500, R.string.magic_link_request_error_message))

        scenario.onActivity { activity ->
            assertTrue(progressDialogs(activity).isEmpty())
            assertNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(
                activity.getString(R.string.magic_link_request_error_message),
                ShadowToast.getTextOfLatestToast(),
            )
        }
    }

    @Test
    fun errorWithoutACodeOnlyShowsAToast() {
        setState(MagicLinkRequestUiState.Error(null, R.string.magic_link_request_error_message))

        scenario.onActivity { activity ->
            assertNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(
                activity.getString(R.string.magic_link_request_error_message),
                ShadowToast.getTextOfLatestToast(),
            )
        }
    }

    @Test
    fun successShowsTheCodeScreenWithBackNavigationAndTracksTheLinkRequest() {
        setState(MagicLinkRequestUiState.Loading(R.string.magic_link_request_login_loading_message))

        mockStatic(AnalyticsTracker::class.java).use { tracker ->
            setState(MagicLinkRequestUiState.Success(EMAIL))

            tracker.verify {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.USER_REQUESTED_LOGIN_LINK,
                    AnalyticsTracker.CATEGORY_USER,
                    "user_requested_login_link",
                )
            }
        }

        scenario.onActivity { activity ->
            val fragmentManager = activity.supportFragmentManager
            val shown = fragmentManager.findFragmentById(R.id.fragment_container)
            assertTrue(shown is MagicLinkConfirmationFragment)
            assertEquals(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG, shown!!.tag)
            assertEquals(EMAIL, shown.requireArguments().getString(MagicLinkConfirmationFragment.PARAM_USERNAME))
            assertEquals(1, fragmentManager.backStackEntryCount)
            assertTrue(progressDialogs(activity).isEmpty())
        }
    }

    @Test
    fun successResetsTheRequestStateToWaiting() {
        val viewModel = signInFragment().viewModel

        mockStatic(AnalyticsTracker::class.java).use {
            setState(MagicLinkRequestUiState.Success(EMAIL))
        }

        assertEquals(MagicLinkRequestUiState.Waiting, viewModel.magicLinkRequestUiState.value)
    }

    @Test
    fun offlineActionShowsTheNetworkDialogAndRequestsNothing() {
        setNetworkAvailable(false)
        typeEmail(EMAIL)

        composeRule.onNodeWithTag(AuthTags.ACTION).performClick()
        ScreenshotHarness.settle()

        scenario.onActivity { activity ->
            assertEquals(
                activity.getString(R.string.simperium_dialog_message_network),
                latestDialogMessage(),
            )
            assertTrue(progressDialogs(activity).isEmpty())
        }
        assertEquals(MagicLinkRequestUiState.Waiting, signInFragment().viewModel.magicLinkRequestUiState.value)
    }

    @Test
    fun manualLoginRowWithAnEmailPassesItAndHidesTheEmailField() {
        typeEmail(EMAIL)

        clickManualLogin()

        scenario.onActivity { activity ->
            assertManualLoginIntent(nextManualLoginIntent(activity), expectedEmail = EMAIL)
        }
    }

    @Test
    fun manualLoginRowWithABlankEmailOnlyMarksTheLogin() {
        typeEmail("   ")

        clickManualLogin()

        scenario.onActivity { activity ->
            assertManualLoginIntent(nextManualLoginIntent(activity), expectedEmail = null)
        }
    }

    @Test
    fun manualLoginIsAWholeRowClickWithNoLinkOfItsOwn() {
        composeRule.onNodeWithTag(AuthTags.LINK)
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(
                SemanticsMatcher("has no link annotation") { node ->
                    node.config[SemanticsProperties.Text].all { it.getLinkAnnotations(0, it.length).isEmpty() }
                },
            )
    }

    private fun signInFragment(): SignInFragment {
        lateinit var fragment: SignInFragment
        scenario.onActivity { activity ->
            fragment = activity.supportFragmentManager
                .findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG) as SignInFragment
        }
        return fragment
    }

    private fun setState(state: MagicLinkRequestUiState) {
        uiState(signInFragment().viewModel).value = state
        ScreenshotHarness.settle()
    }

    private fun typeEmail(email: String) {
        composeRule.onNodeWithTag(AuthTags.EMAIL).performTextInput(email)
        ScreenshotHarness.settle()
    }

    private fun clickManualLogin() {
        composeRule.onNodeWithTag(AuthTags.LINK).performClick()
    }

    private fun nextManualLoginIntent(activity: HiltTestActivity): Intent {
        val started = shadowOf(activity).nextStartedActivityForResult
        return started!!.intent
    }

    private fun assertManualLoginIntent(intent: Intent, expectedEmail: String?) {
        assertEquals(NewCredentialsActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra("EXTRA_IS_LOGIN", false))
        if (expectedEmail == null) {
            assertFalse(intent.hasExtra(Intent.EXTRA_EMAIL))
            assertFalse(intent.hasExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD))
        } else {
            assertEquals(expectedEmail, intent.getStringExtra(Intent.EXTRA_EMAIL))
            assertTrue(intent.getBooleanExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, false))
        }
    }

    private fun latestDialogMessage(): String =
        ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString()

    private fun progressDialogs(activity: HiltTestActivity) =
        activity.supportFragmentManager.fragments.filterIsInstance<SimplenoteProgressDialogFragment>()

    private fun setNetworkAvailable(available: Boolean) {
        scenario.onActivity { activity ->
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
    }

    @Suppress("UNCHECKED_CAST")
    private fun uiState(viewModel: RequestMagicLinkViewModel): MutableLiveData<MagicLinkRequestUiState> =
        RequestMagicLinkViewModel::class.java.getDeclaredField("_magicLinkRequestUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkRequestUiState>

    private companion object {
        const val EMAIL = "ada@example.com"
    }
}
