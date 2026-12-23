package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.Intent
import com.automattic.simplenote.utils.AuthUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.PasscodeUnlockActivity

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteAppLockTest {
    private lateinit var appLock: SimplenoteAppLock
    private lateinit var application: Application

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
    }

    @After
    fun tearDown() {
        appLock.setPassword(null)
    }

    @Test
    fun lightWidgetRecreationDoesNotLaunchAnotherUnlockAfterSuccessfulAuthentication() {
        assertWidgetRecreationDoesNotLaunchAnotherUnlock<NoteWidgetLightConfigureActivity>()
    }

    @Test
    fun darkWidgetRecreationDoesNotLaunchAnotherUnlockAfterSuccessfulAuthentication() {
        assertWidgetRecreationDoesNotLaunchAnotherUnlock<NoteWidgetDarkConfigureActivity>()
    }

    @Test
    fun signOutToResetPasscodeLogsOutAndRestartsAtNoteList() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val authUtilsStatic: MockedStatic<AuthUtils> = Mockito.mockStatic(AuthUtils::class.java)
        try {
            authUtilsStatic.`when`<Any> { AuthUtils.logOut(eq(activity), any()) }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            assertTrue(appLock.canSignOutToResetPasscode())

            appLock.signOutToResetPasscode(activity)

            authUtilsStatic.verify { AuthUtils.logOut(eq(activity), any()) }
        } finally {
            authUtilsStatic.close()
        }

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(NotesActivity::class.java.name, started.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun signOutToResetPasscodeIgnoresDuplicateTriggerWhileLogoutIsInFlight() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val authUtilsStatic: MockedStatic<AuthUtils> = Mockito.mockStatic(AuthUtils::class.java)
        var pendingCallback: Runnable? = null
        try {
            authUtilsStatic.`when`<Any> { AuthUtils.logOut(eq(activity), any()) }.thenAnswer { invocation ->
                pendingCallback = invocation.getArgument(1)
                null
            }

            appLock.signOutToResetPasscode(activity)
            appLock.signOutToResetPasscode(activity)

            authUtilsStatic.verify({ AuthUtils.logOut(eq(activity), any()) }, times(1))
            assertNull(shadowOf(activity).peekNextStartedActivity())

            pendingCallback!!.run()
        } finally {
            authUtilsStatic.close()
        }

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(NotesActivity::class.java.name, started.component?.className)
    }

    @Test
    fun signOutToResetPasscodeSkipsRestartWhenActivityIsDestroyedBeforeCallback() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val authUtilsStatic: MockedStatic<AuthUtils> = Mockito.mockStatic(AuthUtils::class.java)
        var pendingCallback: Runnable? = null
        try {
            authUtilsStatic.`when`<Any> { AuthUtils.logOut(eq(activity), any()) }.thenAnswer { invocation ->
                pendingCallback = invocation.getArgument(1)
                null
            }

            appLock.signOutToResetPasscode(activity)
            controller.destroy()
            pendingCallback!!.run()
        } finally {
            authUtilsStatic.close()
        }

        assertNull(shadowOf(activity).peekNextStartedActivity())
    }

    @Test
    fun loggingOutFromWidgetUnlockLetsTheNextWidgetLockAgain() {
        val widget = widgetActivity<NoteWidgetLightConfigureActivity>()
        appLock.onActivityResumed(widget)
        assertUnlockStarted(widget)

        val unlockScreen = Robolectric.buildActivity(Activity::class.java).create().get()
        val authUtilsStatic: MockedStatic<AuthUtils> = Mockito.mockStatic(AuthUtils::class.java)
        try {
            // Like the real log out: clearing the passcode unregisters the lifecycle callbacks, so
            // the widget's onActivityDestroyed never reaches the app lock.
            authUtilsStatic.`when`<Any> { AuthUtils.logOut(eq(unlockScreen), any()) }.thenAnswer { invocation ->
                appLock.setPassword("")
                invocation.getArgument<Runnable>(1).run()
                null
            }
            appLock.signOutToResetPasscode(unlockScreen)
        } finally {
            authUtilsStatic.close()
        }

        assertTrue(appLock.setPassword(PIN))
        val nextWidget = widgetActivity<NoteWidgetLightConfigureActivity>()
        appLock.onActivityResumed(nextWidget)
        assertUnlockStarted(nextWidget)
    }

    @Test
    fun widgetConfigurePromptKeepsMainAppLockedUntilUnlocked() {
        val configure = widgetActivity<NoteWidgetLightConfigureActivity>()
        val notes = widgetActivity<NotesActivity>()

        appLock.onActivityResumed(configure)
        assertUnlockStarted(configure)
        // Showing the unlock screen pauses the configure screen underneath it.
        appLock.onActivityPaused(configure)

        // Opening the app inside the 2 s grace period still asks for the PIN.
        appLock.onActivityResumed(notes)
        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("Main app must stay locked while the configure prompt is unanswered", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        appLock.onActivityPaused(notes)

        assertTrue(appLock.verifyPassword(PIN))
        appLock.onActivityResumed(notes)
        assertNull(shadowOf(application).peekNextStartedActivity())
    }

    private inline fun <reified T : Activity> assertWidgetRecreationDoesNotLaunchAnotherUnlock() {
        val original = widgetActivity<T>(isChangingConfigurations = true)
        val replacement = widgetActivity<T>()
        val later = widgetActivity<T>()

        appLock.onActivityResumed(original)
        assertUnlockStarted(original)
        appLock.onActivityPaused(original)
        appLock.onActivityDestroyed(original)

        assertTrue(appLock.verifyPassword(PIN))

        appLock.onActivityResumed(replacement)
        verify(replacement, never()).startActivity(any())
        assertNull(shadowOf(application).peekNextStartedActivity())

        appLock.onActivityDestroyed(replacement)

        appLock.onActivityResumed(later)
        assertUnlockStarted(later)
    }

    private inline fun <reified T : Activity> widgetActivity(isChangingConfigurations: Boolean = false): T {
        return mock {
            on { applicationContext } doReturn application
            on { getApplication() } doReturn application
            on { this.isChangingConfigurations } doReturn isChangingConfigurations
        }
    }

    private fun assertUnlockStarted(activity: Activity) {
        val intent = argumentCaptor<Intent>().run {
            verify(activity).startActivity(capture())
            firstValue
        }

        assertEquals(PasscodeUnlockActivity::class.java.name, intent.component?.className)
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private companion object {
        const val PIN = "1234"
    }
}
