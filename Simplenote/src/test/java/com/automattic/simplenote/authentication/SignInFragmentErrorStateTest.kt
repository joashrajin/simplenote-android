package com.automattic.simplenote.authentication

import android.content.Intent
import android.os.Looper
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

/**
 * The login-code request's view model outlives a configuration change, so an error it reported must be
 * consumed: otherwise the recreated sign-in view replays it, reopening the password screen after a 429
 * and repeating the error toast.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SignInFragmentErrorStateTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun rateLimitErrorOpensThePasswordScreenOnlyOnceAcrossRecreation() {
        val controller = launchSignIn()
        setState(controller, MagicLinkRequestUiState.Error(429, TOO_MANY_REQUESTS))

        val started = shadowOf(controller.get()).nextStartedActivity
        assertEquals(NewCredentialsActivity::class.java.name, started?.component?.className)

        recreate(controller)

        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun rateLimitErrorTakesTheAddressToThePasswordScreenWithoutItsSpaces() {
        val controller = launchSignIn()
        ReflectionHelpers.getField<TextFieldState>(signInFragment(controller), "emailState")
            .setTextAndPlaceCursorAtEnd(" ada@example.com ")

        setState(controller, MagicLinkRequestUiState.Error(429, TOO_MANY_REQUESTS))

        val started = shadowOf(controller.get()).nextStartedActivity
        assertEquals("ada@example.com", started?.getStringExtra(Intent.EXTRA_EMAIL))
    }

    @Test
    fun otherErrorShowsItsToastOnlyOnceAcrossRecreation() {
        val controller = launchSignIn()
        setState(controller, MagicLinkRequestUiState.Error(500, REQUEST_ERROR))
        assertEquals(1, ShadowToast.shownToastCount())

        recreate(controller)

        assertEquals(1, ShadowToast.shownToastCount())
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun requestErrorCopyUsesPlainLanguageWithoutMagicLinkJargon() {
        val controller = launchSignIn()
        val message = controller.get().getString(REQUEST_ERROR)

        assertEquals(false, message.contains("magic link", ignoreCase = true))
    }

    private fun launchSignIn(): ActivityController<SimplenoteSignupActivity> {
        val intent = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
        intent.putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java, intent).setup()
        controller.get().supportFragmentManager.executePendingTransactions()
        return controller
    }

    private fun setState(controller: ActivityController<SimplenoteSignupActivity>, state: MagicLinkRequestUiState) {
        uiState(signInFragment(controller).viewModel).value = state
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun recreate(controller: ActivityController<SimplenoteSignupActivity>) {
        controller.recreate()
        controller.get().supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun signInFragment(controller: ActivityController<SimplenoteSignupActivity>): SignInFragment =
        controller.get().supportFragmentManager
            .findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG) as SignInFragment

    @Suppress("UNCHECKED_CAST")
    private fun uiState(viewModel: RequestMagicLinkViewModel): MutableLiveData<MagicLinkRequestUiState> =
        RequestMagicLinkViewModel::class.java.getDeclaredField("_magicLinkRequestUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkRequestUiState>

    private companion object {
        val TOO_MANY_REQUESTS = R.string.magic_link_error_too_many_requests_enter_password_message
        val REQUEST_ERROR = R.string.magic_link_request_error_message
    }
}
