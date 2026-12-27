package com.automattic.simplenote.authentication

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel
import com.google.android.material.textfield.TextInputLayout
import com.simperium.client.AuthProvider
import com.simperium.client.AuthResponseListener
import com.simperium.client.User
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Simperium answers a password log-in on a background thread, possibly after the screen was recreated. The
 * answer has to be handled by the screen that is showing, not by the destroyed one that started the request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NewCredentialsActivityRecreationTest {
    private lateinit var accountStreams: MockedStatic<AccountStreams>

    @Before
    fun allowSignIn() {
        // A sign-in finds nothing left of an earlier logout.
        accountStreams = mockStatic(AccountStreams::class.java)
        accountStreams.`when`<Boolean> { AccountStreams.prepareSignIn(anyOrNull(), anyOrNull()) }.thenReturn(true)
    }

    @After
    fun closeAccountStreams() = accountStreams.close()

    @Test
    fun loginSuccessAfterRecreationFinishesTheRecreatedScreenWithOk() {
        val controller = launchLogin()
        val original = controller.get()
        val listener = startLogin(controller)

        controller.recreate()
        val user = user()
        val provider = mock<AuthProvider>()
        listener.onSuccess(user, USER_ID, TOKEN, provider)
        shadowOf(Looper.getMainLooper()).idle()

        val recreated = controller.get()
        recreated.supportFragmentManager.executePendingTransactions()
        assertNotSame(original, recreated)
        verify(provider).saveUser(user)
        assertNull(recreated.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        assertTrue(recreated.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreated).resultCode)
    }

    @Test
    fun loginSuccessWhileStoppedIsHandledWhenTheScreenStartsAgain() {
        val controller = launchLogin()
        val listener = startLogin(controller)
        controller.pause().stop()

        val provider = mock<AuthProvider>()
        listener.onSuccess(user(), USER_ID, TOKEN, provider)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.get().isFinishing)

        controller.restart().start().resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(controller.get().isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(controller.get()).resultCode)
    }

    private fun launchLogin(): ActivityController<NewCredentialsActivity> {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val controller = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()
        val activity = controller.get()
        activity.findViewById<TextInputLayout>(R.id.input_email).editText!!.setText(EMAIL)
        activity.findViewById<TextInputLayout>(R.id.input_password).editText!!.setText(PASSWORD)
        return controller
    }

    /** Does what tapping Log In does, without a Simperium request, and returns the listener it would get. */
    private fun startLogin(controller: ActivityController<NewCredentialsActivity>): AuthResponseListener {
        val activity = controller.get()
        ReflectionHelpers.setField(activity, "simperium", null)
        ReflectionHelpers.callInstanceMethod<Any?>(activity, "startLogin")
        activity.supportFragmentManager.executePendingTransactions()
        assertNotNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        return ViewModelProvider(activity)[NewCredentialsViewModel::class.java].authListener
    }

    private fun user(): User = mock {
        on { email } doReturn EMAIL
        on { password } doReturn PASSWORD
    }

    private companion object {
        const val EMAIL = "user@example.com"
        const val PASSWORD = "correct-horse-battery"
        const val USER_ID = "user-id"
        const val TOKEN = "token"
    }
}
