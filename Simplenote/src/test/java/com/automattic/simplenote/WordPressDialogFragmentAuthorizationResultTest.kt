package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.WordPressUtils
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** The Connect button starts the WordPress.com authorization for a result, and the result comes back to the dialog. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentAuthorizationResultTest {
    private lateinit var wordPressUtils: MockedStatic<WordPressUtils>

    // Unit-test builds carry no WordPress.com client ID, so the request is built from a test configuration.
    @Before
    fun setUp() {
        wordPressUtils = mockStatic(WordPressUtils::class.java, CALLS_REAL_METHODS)
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(false)
        wordPressUtils.`when`<AuthorizationRequest.Builder> { WordPressUtils.getWordPressAuthorizationRequestBuilder() }
            .thenAnswer {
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
    }

    @After
    fun tearDown() {
        wordPressUtils.close()
    }

    @Test
    fun unverifiedAccountErrorIsReported() {
        val (activity, request) = startAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, authorizationError("1"))
        idle()

        assertEquals(activity.getString(R.string.wpcom_log_in_error_unverified), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun otherAuthorizationErrorsAreReportedAsGeneric() {
        val (activity, request) = startAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_CANCELED, authorizationError("2"))
        idle()

        assertEquals(activity.getString(R.string.wpcom_log_in_error_generic), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun resultWithoutDataIsIgnored() {
        val (activity, request) = startAuthorization()

        shadowOf(activity).receiveResult(request, Activity.RESULT_CANCELED, null)
        idle()

        assertNull(ShadowToast.getLatestToast())
    }

    private fun startAuthorization(): Pair<AppCompatActivity, Intent> {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        val fragment = WordPressDialogFragment().apply { setNote(Note("note")) }
        fragment.show(activity.supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activity.supportFragmentManager.executePendingTransactions()
        idle()

        // AppAuth needs a real browser to build its intent; the routing under test only needs an intent to launch.
        mockConstruction(AuthorizationService::class.java) { service, _ ->
            whenever(service.getAuthorizationRequestIntent(any<AuthorizationRequest>())).thenReturn(Intent(AUTHORIZE))
        }.use {
            (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
            idle()
        }

        val request = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(AUTHORIZE, request.action)
        return activity to request
    }

    private fun authorizationError(code: String) =
        AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent()
            .setData(Uri.parse("simplenote://auth?code=$code"))

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val AUTHORIZE = "test.AUTHORIZE"
    }
}
