package com.automattic.simplenote.authentication

import android.os.Looper
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.IOException

/**
 * The sign-up result has to reach the screen that is showing when it arrives: after a configuration change
 * the fragment that started the request is gone, and while the app is in the background the fragment
 * manager can't commit the confirmation screen.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SignupFragmentLifecycleTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun responseAfterRecreationDismissesTheRetainedDialogAndShowsTheConfirmation() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        val callback = startSignup(controller)

        controller.recreate()
        callback.onResponse(mock<Call>(), response())
        settle(controller)

        val fragmentManager = controller.get().supportFragmentManager
        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        assertTrue(fragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is ConfirmationFragment)
    }

    @Test
    fun failureAfterRecreationDismissesTheRetainedDialogAndShowsTheError() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        val callback = startSignup(controller)

        controller.recreate()
        callback.onFailure(mock<Call>(), IOException("timeout"))
        settle(controller)

        val activity = controller.get()
        assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.dialog_message_signup_error),
            dialog.findViewById<TextView>(android.R.id.message).text.toString()
        )
    }

    @Test
    fun responseWhileStoppedIsAppliedWhenTheScreenStartsAgain() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        val callback = startSignup(controller)
        controller.pause().stop()

        callback.onResponse(mock<Call>(), response())
        shadowOf(Looper.getMainLooper()).idle()

        val fragmentManager = controller.get().supportFragmentManager
        assertTrue(fragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is SignupFragment)

        controller.restart().start().resume()
        settle(controller)

        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        assertTrue(fragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is ConfirmationFragment)
    }

    @Test
    fun nonSuccessfulResponseShowsErrorDialogInsteadOfConfirmation() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        val callback = startSignup(controller)

        callback.onResponse(mock<Call>(), response(code = 500))
        settle(controller)

        val activity = controller.get()
        val fragmentManager = activity.supportFragmentManager
        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        assertTrue(fragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is SignupFragment)
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.dialog_message_signup_error),
            dialog.findViewById<TextView>(android.R.id.message).text.toString()
        )
    }

    /** Does what tapping Sign up does, minus the network call, and returns that call's callback. */
    private fun startSignup(controller: ActivityController<SimplenoteSignupActivity>): Callback {
        val fragmentManager = controller.get().supportFragmentManager
        fragmentManager.executePendingTransactions()
        val fragment = fragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) as SignupFragment
        ReflectionHelpers.callInstanceMethod<Any?>(fragment, "showProgressDialog")
        fragmentManager.executePendingTransactions()
        assertNotNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        return ViewModelProvider(fragment)[SignupViewModel::class.java].buildCallback(EMAIL)
    }

    private fun settle(controller: ActivityController<SimplenoteSignupActivity>) {
        shadowOf(Looper.getMainLooper()).idle()
        controller.get().supportFragmentManager.executePendingTransactions()
    }

    private fun response(code: Int = 200): Response = Response.Builder()
        .request(Request.Builder().url("https://app.simplenote.com/account/request-signup").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Response $code")
        .body(mock<ResponseBody>())
        .build()

    private companion object {
        const val SIGNUP_FRAGMENT_TAG = SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG
        const val EMAIL = "test@example.com"
    }
}
