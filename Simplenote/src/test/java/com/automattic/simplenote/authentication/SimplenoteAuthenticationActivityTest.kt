package com.automattic.simplenote.authentication

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.WordPressUtils
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Pins the observable behaviour of the Simperium-backed authentication screen: the destination and
 * flags of the notes launch shared by the magic-link and deep-link paths, the signup navigation
 * fired by both sheet buttons, and how the magic-link UI state drives the error dialog versus the
 * launch-and-finish success path.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SimplenoteAuthenticationActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun startNotesActivityWithoutAnimationLaunchesNotesWithClearAndNewTaskFlags() {
        SimplenoteAuthenticationActivity.startNotesActivity(application, false)

        val started = shadowOf(application).nextStartedActivity
        assertEquals(NotesActivity::class.java.name, started.component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK, started.flags)
    }

    @Test
    fun startNotesActivityWithAnimationAndsTheFlagsDownToZero() {
        // The animation branch ANDs FLAG_ACTIVITY_NO_ANIMATION against the task flags, which
        // cancels them out; only an Activity context can start the resulting flag-less intent.
        val activity = launchActivity()

        SimplenoteAuthenticationActivity.startNotesActivity(activity, true)

        val started = shadowOf(application).nextStartedActivity
        assertEquals(0, started.flags)
    }

    @Test
    fun loginSheetEmailClickLaunchesSignupAsLoginAndFinishes() {
        val activity = launchActivity()

        activity.onLoginSheetEmailClicked()

        val started = shadowOf(application).nextStartedActivity
        assertEquals(SimplenoteSignupActivity::class.java.name, started.component?.className)
        assertTrue(started.getBooleanExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, false))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun signupButtonClickLaunchesSignupWithoutLoginExtra() {
        val activity = launchActivity()

        activity.findViewById<View>(com.simperium.R.id.button_signup).performClick()

        val started = shadowOf(application).nextStartedActivity
        assertEquals(SimplenoteSignupActivity::class.java.name, started.component?.className)
        assertFalse(started.hasExtra(SimplenoteSignupActivity.KEY_IS_LOGIN))
        assertFalse(activity.isFinishing)
    }

    @Test
    fun magicLinkErrorStateShowsTheErrorDialogAndKeepsTheActivity() {
        val activity = launchActivity(magicLinkIntent())
        val viewModel = ViewModelProvider(activity)[CompleteMagicLinkViewModel::class.java]

        uiState(viewModel).value = MagicLinkUiState.Error(messageRes = R.string.magic_link_general_error)

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun magicLinkSuccessStateLaunchesNotesAndFinishes() {
        val activity = launchActivity(magicLinkIntent())
        val viewModel = ViewModelProvider(activity)[CompleteMagicLinkViewModel::class.java]

        uiState(viewModel).value = MagicLinkUiState.Success(LOGIN_EMAIL, "sync-token")

        val started = shadowOf(application).nextStartedActivity
        assertEquals(NotesActivity::class.java.name, started.component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK, started.flags)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun magicLinkSuccessStateClearsTheLoginLinkRequest() {
        LoginLinkRequests.record(application, LOGIN_EMAIL)
        val activity = launchActivity(magicLinkIntent())
        val viewModel = ViewModelProvider(activity)[CompleteMagicLinkViewModel::class.java]

        uiState(viewModel).value = MagicLinkUiState.Success(LOGIN_EMAIL, "sync-token")

        assertFalse(LoginLinkRequests.isRecentRequest(application, LOGIN_EMAIL))
    }

    @Test
    fun loginSheetOtherClickLaunchesWordPressAuthorizationForResult() {
        val (_, request) = startWordPressAuthorization()

        assertEquals(AUTHORIZE, request.action)
    }

    @Test
    fun wordPressAuthorizationResultWithoutDataIsIgnored() {
        val (activity, request) = startWordPressAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_CANCELED, null)
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(ShadowDialog.getLatestDialog())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun wordPressAuthorizationUnverifiedErrorShowsUnverifiedDialog() {
        val (activity, request) = startWordPressAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, authorizationError("1"))
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        assertEquals(
            activity.getString(R.string.wpcom_log_in_error_unverified),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
        )
    }

    @Test
    fun wordPressAuthorizationOtherErrorShowsGenericDialog() {
        val (activity, request) = startWordPressAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_CANCELED, authorizationError("2"))
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        assertEquals(
            activity.getString(R.string.wpcom_log_in_error_generic),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
        )
    }

    private fun startWordPressAuthorization(): Pair<SimplenoteAuthenticationActivity, Intent> {
        val activity = launchActivity()

        mockStatic(WordPressUtils::class.java).use { wordPressUtils ->
            wordPressUtils.`when`<AuthorizationRequest.Builder> {
                WordPressUtils.getWordPressAuthorizationRequestBuilder()
            }.thenAnswer {
                AuthorizationRequest.Builder(
                    AuthorizationServiceConfiguration(
                        Uri.parse("https://example.com/authorize"),
                        Uri.parse("https://example.com/token"),
                    ),
                    "client",
                    ResponseTypeValues.CODE,
                    Uri.parse("simplenote://auth"),
                )
            }

            mockConstruction(AuthorizationService::class.java) { service, _ ->
                whenever(service.getAuthorizationRequestIntent(any<AuthorizationRequest>()))
                    .thenReturn(Intent(AUTHORIZE))
            }.use {
                activity.onLoginSheetOtherClicked()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

        val request = shadowOf(activity).nextStartedActivityForResult.intent
        return activity to request
    }

    private fun authorizationError(code: String): Intent =
        AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent()
            .setData(Uri.parse("simplenote://auth?code=$code"))

    private fun launchActivity(intent: Intent = Intent()): SimplenoteAuthenticationActivity =
        Robolectric.buildActivity(SimplenoteAuthenticationActivity::class.java, intent).setup().get()

    private fun magicLinkIntent(): Intent =
        Intent(application, SimplenoteAuthenticationActivity::class.java).apply {
            putExtra(SimplenoteAuthenticationActivity.KEY_IS_MAGIC_LINK, true)
            putExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_KEY, LOGIN_EMAIL)
            putExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_CODE, "auth-code")
        }

    @Suppress("UNCHECKED_CAST")
    private fun uiState(viewModel: CompleteMagicLinkViewModel): MutableLiveData<MagicLinkUiState> =
        CompleteMagicLinkViewModel::class.java.getDeclaredField("_magicLinkUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkUiState>

    private companion object {
        const val LOGIN_EMAIL = "user@example.com"
        const val AUTHORIZE = "test.AUTHORIZE"
    }
}
