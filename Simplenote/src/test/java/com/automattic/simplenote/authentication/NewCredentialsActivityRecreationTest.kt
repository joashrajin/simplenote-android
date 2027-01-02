package com.automattic.simplenote.authentication

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.autofill.AutofillManager
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel
import com.simperium.client.AuthProvider
import com.simperium.client.AuthResponseListener
import com.simperium.client.User
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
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

    // The old views saved some of this for themselves. The screen now saves all of it.
    @Test
    fun theFieldsAndHowTheyAreShownComeBackAfterTheProcessIsGone() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
            .putExtra(Intent.EXTRA_EMAIL, EMAIL)
            .putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
        val first = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()
        first.get().form.apply {
            isEmailRevealed = true
            email.edit {
                replace(0, length, "other@example")
                selection = TextRange(2)
            }
            password.edit {
                replace(0, length, "abc")
                selection = TextRange(1, 2)
            }
            isEmailMarked = true
            isPasswordMarked = true
            isPasswordShown = true
        }
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()

        val form = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup(state).get().form

        assertEquals("other@example", form.email.text.toString())
        assertEquals(TextRange(2), form.email.selection)
        assertEquals("abc", form.password.text.toString())
        assertEquals(TextRange(1, 2), form.password.selection)
        assertTrue(form.isEmailRevealed)
        assertTrue(form.isEmailMarked)
        assertTrue(form.isPasswordMarked)
        assertTrue(form.isPasswordShown)
    }

    // Compose ends the autofill session, with its offer to save, once no field is left on screen. Recreating the
    // screen to turn it would do that before anything was sent.
    @Test
    @Config(shadows = [CommitCountingAutofillManager::class])
    fun turningTheScreenDoesNotOfferToSaveThePassword() {
        CommitCountingAutofillManager.commits = 0
        val controller = launchLogin()
        shadowOf(Looper.getMainLooper()).idle()
        val shown = controller.get()

        RuntimeEnvironment.setQualifiers("+land")
        controller.configurationChange()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, CommitCountingAutofillManager.commits)
        assertSame(shown, controller.get())
        assertEquals(PASSWORD, shown.form.password.text.toString())

        // Leaving the screen still ends the session.
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(CommitCountingAutofillManager.commits > 0)
    }

    private fun launchLogin(): ActivityController<NewCredentialsActivity> {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val controller = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()
        val activity = controller.get()
        activity.form.email.setTextAndPlaceCursorAtEnd(EMAIL)
        activity.form.password.setTextAndPlaceCursorAtEnd(PASSWORD)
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

@Implements(AutofillManager::class)
class CommitCountingAutofillManager {
    @Implementation
    fun commit() {
        commits++
    }

    companion object {
        var commits = 0
    }
}
