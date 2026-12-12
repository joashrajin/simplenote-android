package com.automattic.simplenote.upgrade

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AndroidKeyStorePasscodeKeyProvider
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodePreferenceStore
import org.wordpress.passcodelock.PasscodeUnlockActivity

/**
 * A user upgrades from upstream Simplenote 2.40 with a PIN set by the PasscodeLock library.
 * The fork must still lock on first launch, accept the same PIN and keep the fingerprint choice.
 * It must never start with no lock while an upstream PIN is on disk.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UpstreamPasscodeUpgradeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val startedLocks = mutableListOf<SimplenoteAppLock>()

    @Before
    fun setUp() {
        clearAll()
    }

    @After
    fun tearDown() {
        startedLocks.forEach { it.disable() }
        clearAll()
    }

    @Test
    fun intHashPinStillLocksOnFirstLaunchAndUnlocks() {
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .commit()

        val appLock = startApp()

        assertUnlockScreenShownOnFirstActivity()
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun md5PinStillLocksOnFirstLaunchAndUnlocks() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.OLD_MD5_PASSWORD_KEY, Upstream240.md5Verifier(PIN))
            .commit()

        val appLock = startApp()

        assertUnlockScreenShownOnFirstActivity()
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun upstreamPinKeepsWorkingAfterUnlockAndRestart() {
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .commit()
        assertTrue(startApp().verifyPassword(PIN))

        // The upstream value no longer sits in the default prefs once the fork has taken it over.
        assertFalse(Upstream240.defaultPrefs(application).contains(Upstream240.PASSWORD_KEY))

        restartProcess()
        val restarted = startApp()

        assertUnlockScreenShownOnFirstActivity()
        assertFalse(restarted.verifyPassword(WRONG_PIN))
        assertTrue(restarted.verifyPassword(PIN))
    }

    @Test
    fun fingerprintOffCarriesOverBeforeAndAfterUnlock() {
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .putBoolean(Upstream240.FINGERPRINT_KEY, false)
            .commit()

        val appLock = startApp()
        assertFalse(appLock.isFingerprintEnabled())
        assertTrue(appLock.verifyPassword(PIN))
        assertFalse(appLock.isFingerprintEnabled())

        restartProcess()
        assertFalse(startApp().isFingerprintEnabled())
    }

    @Test
    fun fingerprintOnCarriesOverBeforeAndAfterUnlock() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.OLD_MD5_PASSWORD_KEY, Upstream240.md5Verifier(PIN))
            .putBoolean(Upstream240.FINGERPRINT_KEY, true)
            .commit()

        val appLock = startApp()
        assertTrue(appLock.isFingerprintEnabled())
        assertTrue(appLock.verifyPassword(PIN))

        restartProcess()
        assertTrue(startApp().isFingerprintEnabled())
    }

    @Test
    fun missingFingerprintKeyMeansOnAsUpstream() {
        // Upstream's PasscodeLock treats an absent key as enabled.
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .commit()

        assertTrue(startApp().isFingerprintEnabled())
    }

    @Test
    fun noUpstreamPinMeansNoLock() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.SORT_ORDER, "0")
            .commit()

        val appLock = startApp()

        assertFalse(appLock.isPasswordLocked())
        Robolectric.buildActivity(Activity::class.java).setup()
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun unreadableUpstreamPinStillLocksRatherThanOpening() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.PASSWORD_KEY, "not a PasscodeLock verifier")
            .commit()

        val appLock = startApp()

        assertTrue(appLock.isPasswordLocked())
        assertUnlockScreenShownOnFirstActivity()
    }

    @Test
    fun desPinsWithAnySymmetricSaltUnlockAndAreResavedAfterUnlock() {
        // Upstream 2.40 takes the middle four characters after decrypting, so the salt doesn't matter.
        // The app's real salt was a private build value; these cover the library's published
        // example, a UUID, a short salt, no salt and the old writer's unencrypted fallback.
        val storedValues = listOf(
            Upstream240.desVerifier("11-maggio-2014-osvaldo-al-49novesimo!", PIN),
            Upstream240.desVerifier("71a6d8bd-e860-4bf8-9970-eb2d904f6bc7", PIN),
            Upstream240.desVerifier("x", PIN),
            Upstream240.desVerifier("", PIN),
            "salt" + PIN + "salt",
        )
        for (stored in storedValues) {
            clearAll()
            Upstream240.defaultPrefs(application).edit().putString(Upstream240.PASSWORD_KEY, stored).commit()

            val appLock = startApp()
            assertUnlockScreenShownOnFirstActivity()
            assertFalse(stored, appLock.verifyPassword(WRONG_PIN))
            assertTrue(stored, appLock.verifyPassword(PIN))

            // Re-saved in the fork's own scheme on that first unlock.
            val dedicated = application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            assertTrue(stored, dedicated.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "")!!.startsWith("v1:"))
            assertFalse(stored, dedicated.contains(PasscodePreferenceStore.PASSWORD_KEY))
            assertFalse(stored, Upstream240.defaultPrefs(application).contains(Upstream240.PASSWORD_KEY))

            restartProcess()
            val restarted = startApp()
            assertFalse(stored, restarted.verifyPassword(WRONG_PIN))
            assertTrue(stored, restarted.verifyPassword(PIN))
            restartProcess()
        }
    }

    /** Does what Simplenote.onCreate does with the app lock, on both upstream and the fork. */
    private fun startApp(): SimplenoteAppLock {
        val appLock = SimplenoteAppLock(application)
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        appLock.enable()
        startedLocks += appLock
        return appLock
    }

    /** Drops everything held in memory, keeping only what is on disk. */
    private fun restartProcess() {
        startedLocks.forEach { it.disable() }
        startedLocks.clear()
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        while (shadowOf(application).nextStartedActivity != null) {
            // Drain activities started before the restart.
        }
    }

    private fun assertUnlockScreenShownOnFirstActivity() {
        Robolectric.buildActivity(Activity::class.java).setup()
        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("An upstream PIN must lock the first screen", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
    }

    private fun clearAll() {
        Upstream240.defaultPrefs(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9876"
    }
}
