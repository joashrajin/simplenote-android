package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NotesActivity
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
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Once the unlock screen is shown, the lock stays pending until a successful unlock: the pause of the
 * activity underneath the unlock screen must not open a new grace window for another screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodePendingUnlockTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var nowMillis = START_MILLIS
    private lateinit var appLock: DefaultAppLock
    private lateinit var notesActivity: NotesActivity
    private lateinit var editorActivity: NoteEditorActivity

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        AppLockManager.getInstance().setCurrentAppLock(null)

        appLock = DefaultAppLock(
            currentApp = application,
            preferenceStore = PasscodePreferenceStore.from(application),
            hmacVerifier = PasscodeHmacVerifier(),
            clockMillis = { nowMillis },
        )
        assertTrue(appLock.setPassword(PIN))
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        notesActivity = mockActivity(NotesActivity::class.java)
        editorActivity = mockActivity(NoteEditorActivity::class.java)
    }

    @After
    fun tearDown() {
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    @Test
    fun pauseBehindUnlockScreenDoesNotOpenGraceWindowForAnotherScreen() {
        showUnlockScreenOver(notesActivity)

        // Home, then a widget tap resumes the editor well inside the 2 s grace period.
        nowMillis += 500L
        appLock.onActivityResumed(editorActivity)

        assertUnlockStarted()
    }

    @Test
    fun lockStaysPendingAcrossResumesAndWrongPinUntilCorrectPin() {
        showUnlockScreenOver(notesActivity)

        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(notesActivity)

        assertFalse(appLock.verifyPassword(WRONG_PIN))
        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(notesActivity)

        assertTrue(appLock.verifyPassword(PIN))
        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertNoUnlockStarted()

        // After a real unlock, normal in-app transitions get the usual grace period again.
        appLock.onActivityPaused(notesActivity)
        nowMillis += 1_000L
        appLock.onActivityResumed(editorActivity)
        assertNoUnlockStarted()
    }

    @Test
    fun biometricUnlockClearsPendingLock() {
        showUnlockScreenOver(notesActivity)

        nowMillis += 500L
        appLock.onActivityResumed(editorActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(editorActivity)

        appLock.unlockWithBiometric()
        nowMillis += 100L
        appLock.onActivityResumed(editorActivity)
        assertNoUnlockStarted()
    }

    @Test
    fun forcedLockIsNotUndoneByLaterPause() {
        assertTrue(appLock.verifyPassword(PIN))

        // Back on the unlock screen forces the lock; a pause afterwards must not start a grace period.
        appLock.forcePasswordLock()
        appLock.onActivityPaused(notesActivity)
        nowMillis += 500L
        appLock.onActivityResumed(editorActivity)

        assertUnlockStarted()
    }

    @Test
    fun clearingPasscodeClearsPendingLock() {
        showUnlockScreenOver(notesActivity)

        // Log out clears the passcode with an empty string; a new passcode starts unlocked.
        assertTrue(appLock.setPassword(""))
        assertTrue(appLock.setPassword(PIN))
        appLock.onActivityPaused(notesActivity)
        nowMillis += 500L
        appLock.onActivityResumed(editorActivity)

        assertNoUnlockStarted()
    }

    @Test
    fun aShareInOneTaskAsksOnceWhenItIsLeft() {
        val shared = arrayOf(NotesActivity::class.java.name, NoteEditorActivity::class.java.name)
        appLock.setExemptActivities(shared, notesActivity.taskId)
        appLock.setOneTimeTimeout(0)
        appLock.onActivityResumed(notesActivity)
        appLock.onActivityPaused(notesActivity)
        appLock.onActivityResumed(editorActivity)
        assertNoUnlockStarted()

        appLock.onActivityPaused(editorActivity)
        appLock.clearExemption(editorActivity.taskId)
        appLock.onActivityResumed(notesActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(notesActivity)

        assertTrue(appLock.verifyPassword(PIN))
        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertNoUnlockStarted()
    }

    @Test
    fun anExemptionEndsForItsOwnTaskOrAScreenWithoutOne() {
        val shared = arrayOf(NoteEditorActivity::class.java.name)

        appLock.setExemptActivities(shared, 1)
        appLock.clearExemption(2)
        assertEquals(1, appLock.getExemptActivities().size)
        appLock.clearExemption(1)
        assertEquals(0, appLock.getExemptActivities().size)

        appLock.setExemptActivities(shared, 1)
        appLock.clearExemption(-1)
        assertEquals(0, appLock.getExemptActivities().size)
    }

    @Test
    fun exemptScreensStillSkipUnlockWhileLockIsPending() {
        showUnlockScreenOver(notesActivity)

        // Mirrors the share-flow exemption set in NotesActivity.
        appLock.setExemptActivities(arrayOf(NotesActivity::class.java.name, NoteEditorActivity::class.java.name))
        nowMillis += 500L
        appLock.onActivityResumed(editorActivity)
        assertNoUnlockStarted()

        appLock.setExemptActivities(null)
        appLock.onActivityResumed(editorActivity)
        assertUnlockStarted()
    }

    @Test
    fun oneTimeTimeoutSetWhileLockIsPendingIsConsumedByTheUnlockPrompt() {
        showUnlockScreenOver(notesActivity)

        // A share arrives while the lock is pending: NotesActivity exempts the share screens with a 0 s timeout.
        appLock.setExemptActivities(arrayOf(NotesActivity::class.java.name, NoteEditorActivity::class.java.name))
        appLock.setOneTimeTimeout(0)
        nowMillis += 100L
        appLock.onActivityResumed(editorActivity)
        assertNoUnlockStarted()
        appLock.onActivityPaused(editorActivity)
        // NoteEditorActivity.onPause() restores the exemptions.
        appLock.setExemptActivities(null)

        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(notesActivity)

        assertTrue(appLock.verifyPassword(PIN))
        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertNoUnlockStarted()
    }

    @Test
    fun oneTimeTimeoutIsConsumedByTheFirstUnlockPromptAfterLaunch() {
        // Cold start through the share flow: no grace period has been recorded yet.
        appLock.setOneTimeTimeout(0)
        appLock.onActivityResumed(notesActivity)
        assertUnlockStarted()
        appLock.onActivityPaused(notesActivity)

        assertTrue(appLock.verifyPassword(PIN))
        nowMillis += 100L
        appLock.onActivityResumed(notesActivity)
        assertNoUnlockStarted()
    }

    /** Backgrounded long ago, the app comes back, the unlock screen starts and pauses [activity]. */
    private fun showUnlockScreenOver(activity: Activity) {
        appLock.onActivityPaused(activity)
        nowMillis += 10_000L
        appLock.onActivityResumed(activity)
        assertUnlockStarted()
        appLock.onActivityPaused(activity)
    }

    private fun assertUnlockStarted() {
        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("Expected PasscodeUnlockActivity to start", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    private fun assertNoUnlockStarted() {
        assertNull(shadowOf(application).nextStartedActivity)
    }

    private fun <T : Activity> mockActivity(clazz: Class<T>): T {
        val activity = mock(clazz)
        `when`(activity.applicationContext).thenReturn(application)
        `when`(activity.application).thenReturn(application)
        return activity
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
        const val START_MILLIS = 1_000_000L
    }
}
