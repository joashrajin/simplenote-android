package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NoteWidgetDarkConfigureActivity
import com.automattic.simplenote.NoteWidgetLightConfigureActivity
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.SimplenoteAppLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.argumentCaptor
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Characterization tests pinning passcode lock behaviour across legacy verifier formats,
 * background-to-foreground transitions, process death, widget entry, and share-flow exemption.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeLockCharacterizationTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences("passcode_lock", Application.MODE_PRIVATE).edit().clear().commit()
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @After
    fun tearDown() {
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun legacyIntHashPinUnlocksAndRejectsWrongPin() {
        PreferenceManager.getDefaultSharedPreferences(application)
            .edit()
            .putInt(LEGACY_PASSWORD_PREF_KEY, PIN.hashCode())
            .commit()

        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun legacyMd5PinUnlocksAndRejectsWrongPin() {
        val md5 = legacyMd5(PIN)
        PreferenceManager.getDefaultSharedPreferences(application)
            .edit()
            .putString(OLD_MD5_PASSWORD_PREF_KEY, md5)
            .commit()

        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun setEmptyPasswordDisablesLock() {
        val appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
        assertTrue(appLock.isPasswordLocked())

        appLock.setPassword("")
        assertFalse(appLock.isPasswordLocked())
    }

    @Test
    fun backgroundToForegroundWithinTimeoutDoesNotPromptButExpiredTimeoutDoes() {
        val appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        // Pause and immediately resume within the 2s default timeout -> no unlock screen.
        appLock.onActivityPaused(activity)
        appLock.onActivityResumed(activity)
        assertNull(shadowOf(application).nextStartedActivity)

        // When the timeout is 0s (elapsed), resuming launches PasscodeUnlockActivity with NEW_TASK.
        appLock.onActivityPaused(activity)
        appLock.setOneTimeTimeout(0)
        appLock.onActivityResumed(activity)

        val launched = shadowOf(application).nextStartedActivity
        assertNotNull(launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun extendedTimeoutDefersLockForOneResumeAndResetsToDefault() {
        val appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        appLock.onActivityPaused(activity)
        AppLockManager.getInstance().setExtendedTimeout()
        assertEquals(AbstractAppLock.EXTENDED_TIMEOUT_S, appLock.getTimeout())

        appLock.onActivityResumed(activity)
        assertNull(shadowOf(application).nextStartedActivity)
        assertEquals(AbstractAppLock.DEFAULT_TIMEOUT_S, appLock.getTimeout())
    }

    @Test
    fun processDeathWithPersistedPinLocksImmediatelyOnFirstResume() {
        val initialLock = SimplenoteAppLock(application)
        initialLock.setPassword(PIN)
        assertTrue(initialLock.verifyPassword(PIN))

        // Simulate process death by constructing a fresh SimplenoteAppLock with no in-memory state.
        val coldRestartLock = SimplenoteAppLock(application)
        AppLockManager.getInstance().setCurrentAppLock(coldRestartLock)
        assertTrue(coldRestartLock.isPasswordLocked())

        val editorActivity = mockActivity(NoteEditorActivity::class.java)
        coldRestartLock.onActivityResumed(editorActivity)

        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("Fresh process with persisted PIN must launch unlock immediately", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun widgetConfigureEntryLaunchesUnlockInSameTaskOnceUntilDestroyed() {
        val appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        val lightConfigure = mockActivity(NoteWidgetLightConfigureActivity::class.java)
        appLock.onActivityResumed(lightConfigure)

        val intentCaptor = argumentCaptor<Intent>()
        verify(lightConfigure).startActivity(intentCaptor.capture())
        assertEquals(PasscodeUnlockActivity::class.java.name, intentCaptor.firstValue.component?.className)
        assertEquals(0, intentCaptor.firstValue.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNull(shadowOf(application).nextStartedActivity)

        // Second resume of the same configure session should not launch another unlock prompt.
        appLock.onActivityResumed(lightConfigure)
        verify(lightConfigure).startActivity(intentCaptor.capture())

        // After destroy, a new dark widget configure session prompts again.
        appLock.onActivityDestroyed(lightConfigure)
        val darkConfigure = mockActivity(NoteWidgetDarkConfigureActivity::class.java)
        appLock.onActivityResumed(darkConfigure)
        verify(darkConfigure).startActivity(org.mockito.kotlin.any())
    }

    @Test
    fun shareFlowExemptActivitiesSkipUnlockUntilExemptionCleared() {
        val appLock = SimplenoteAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        // Mirror NotesActivity.java share-flow exemption setup.
        appLock.setExemptActivities(
            arrayOf(
                NotesActivity::class.java.name,
                NoteEditorActivity::class.java.name,
            ),
        )
        appLock.setOneTimeTimeout(0)

        val notesActivity = mockActivity(NotesActivity::class.java)
        val editorActivity = mockActivity(NoteEditorActivity::class.java)

        appLock.onActivityResumed(notesActivity)
        appLock.onActivityResumed(editorActivity)
        assertNull(shadowOf(application).nextStartedActivity)
        verify(notesActivity, never()).startActivity(org.mockito.kotlin.any())
        verify(editorActivity, never()).startActivity(org.mockito.kotlin.any())

        // Mirror NoteEditorActivity.onPause() clearing the exemption.
        appLock.setExemptActivities(null)
        appLock.onActivityResumed(editorActivity)

        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("Clearing share exemption must restore locking", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
    }

    private fun <T : Activity> mockActivity(clazz: Class<T>): T {
        val activity = mock(clazz)
        `when`(activity.applicationContext).thenReturn(application)
        `when`(activity.application).thenReturn(application)
        return activity
    }

    private fun legacyMd5(pin: String): String {
        val input = OLD_PASSWORD_SALT + pin + OLD_PASSWORD_SALT
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return BigInteger(1, digest).toString(16).padStart(32, '0')
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
        const val LEGACY_PASSWORD_PREF_KEY = "passcode_lock_prefs_password_key"
        const val OLD_MD5_PASSWORD_PREF_KEY = "wp_app_lock_password_key"
        const val OLD_PASSWORD_SALT = "sadasauidhsuyeuihdahdiauhs"
    }
}
