package com.automattic.simplenote.authentication.magiclink

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

/**
 * The progress dialog is retained across a configuration change while the recreated confirmation fragment
 * replays the view model's Loading state, so the fragment has to adopt the retained dialog instead of
 * stacking a second one that hides the first from its terminal-state dismissal.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class MagicLinkConfirmationFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity {
            it.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, MagicLinkConfirmationFragment.newInstance(EMAIL), FRAGMENT_TAG)
                .commitNow()
        }
        setState(MagicLinkUiState.Loading(R.string.magic_link_complete_login_loading_message))
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun recreationDuringLoadingKeepsASingleProgressDialog() {
        scenario.recreate()
        ScreenshotHarness.settle()

        scenario.onActivity { assertEquals(1, progressDialogs(it.supportFragmentManager).size) }
    }

    @Test
    fun errorAfterRecreationDismissesTheRetainedProgressDialog() {
        scenario.recreate()
        ScreenshotHarness.settle()

        setState(MagicLinkUiState.Error(messageRes = R.string.magic_link_general_error))

        scenario.onActivity { assertTrue(progressDialogs(it.supportFragmentManager).isEmpty()) }
    }

    @Test
    fun invalidCodeShowsInlineErrorAndKeepsUserOnScreen() {
        setState(
            MagicLinkUiState.Error(
                authError = MagicLinkAuthError.INVALID_CODE,
                messageRes = R.string.magic_link_complete_login_invalid_code_error_message,
            ),
        )

        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)
            assertNotNull(fragment)
            assertTrue(fragment!!.isAdded)
            val inputLayout = fragment.requireView().findViewById<TextInputLayout>(R.id.confirmation_code_input_layout)
            assertEquals(
                activity.getString(R.string.magic_link_complete_login_invalid_code_error_message),
                inputLayout.error?.toString(),
            )
        }
    }

    @Test
    fun editingCodeClearsInlineError() {
        setState(
            MagicLinkUiState.Error(
                authError = MagicLinkAuthError.INVALID_CODE,
                messageRes = R.string.magic_link_complete_login_invalid_code_error_message,
            ),
        )

        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val inputLayout = view.findViewById<TextInputLayout>(R.id.confirmation_code_input_layout)
            assertNotNull(inputLayout.error)

            view.findViewById<EditText>(R.id.confirmation_code_textfield).setText("123456")

            assertNull(inputLayout.error)
        }
    }

    @Test
    fun resendCodeSuccessStartsCooldownAndReenablesAfterTimer() {
        setState(MagicLinkUiState.Waiting)
        setResendState(MagicLinkRequestUiState.Success(EMAIL))

        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val resendButton = view.findViewById<Button>(R.id.resend_code_button)
            assertFalse(resendButton.isEnabled)
            assertEquals(
                activity.getString(R.string.magic_link_resend_code_success),
                ShadowToast.getTextOfLatestToast(),
            )
            assertTrue(Regex("""Resend code \(\d+s\)""").matches(resendButton.text.toString()))
        }

        shadowOf(Looper.getMainLooper()).idleFor(ResendCooldownController.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)

        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val resendButton = view.findViewById<Button>(R.id.resend_code_button)
            assertTrue(resendButton.isEnabled)
            assertEquals(activity.getString(R.string.magic_link_resend_code), resendButton.text.toString())
        }
    }

    @Test
    fun resendCodeErrorShowsToastAndLeavesButtonEnabled() {
        setState(MagicLinkUiState.Waiting)
        setResendState(MagicLinkRequestUiState.Error(500, R.string.magic_link_request_error_message))

        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val resendButton = view.findViewById<Button>(R.id.resend_code_button)
            assertTrue(resendButton.isEnabled)
            assertEquals(
                activity.getString(R.string.magic_link_request_error_message),
                ShadowToast.getTextOfLatestToast(),
            )
        }
    }

    @Test
    @Config(qualifiers = "+w640dp-h320dp-land")
    fun theLastButtonCanBeReachedOnAShortScreen() {
        setState(MagicLinkUiState.Waiting)

        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val button = view.findViewById<View>(R.id.login_with_password_button)
            button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)

            val visible = Rect()
            assertTrue(button.getGlobalVisibleRect(visible))
            assertEquals(button.height, visible.height())
        }
    }

    @Test
    fun aRefusedSignInShowsAnErrorAndKeepsTheScreen() {
        ScreenshotAccountRepository.canSignIn = false
        try {
            setState(MagicLinkUiState.Success(EMAIL, "sync-token"))

            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertEquals(activity.getString(R.string.magic_link_general_error), ShadowToast.getTextOfLatestToast())
            }
        } finally {
            ScreenshotAccountRepository.canSignIn = true
        }
    }

    private fun setState(state: MagicLinkUiState) {
        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
            val viewModel = ViewModelProvider(fragment)[CompleteMagicLinkViewModel::class.java]
            uiState(viewModel).value = state
        }
        ScreenshotHarness.settle()
    }

    private fun setResendState(state: MagicLinkRequestUiState) {
        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
            val viewModel = ViewModelProvider(fragment)[RequestMagicLinkViewModel::class.java]
            resendUiState(viewModel).value = state
        }
        ScreenshotHarness.settle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun uiState(viewModel: CompleteMagicLinkViewModel): MutableLiveData<MagicLinkUiState> =
        CompleteMagicLinkViewModel::class.java.getDeclaredField("_magicLinkUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkUiState>

    @Suppress("UNCHECKED_CAST")
    private fun resendUiState(viewModel: RequestMagicLinkViewModel): MutableLiveData<MagicLinkRequestUiState> =
        RequestMagicLinkViewModel::class.java.getDeclaredField("_magicLinkRequestUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkRequestUiState>

    private fun progressDialogs(fragmentManager: FragmentManager) =
        fragmentManager.fragments.filterIsInstance<SimplenoteProgressDialogFragment>()

    private companion object {
        const val EMAIL = "user@example.com"
        const val FRAGMENT_TAG = "magic_link_confirmation"
    }
}
