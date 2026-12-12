package org.wordpress.passcodelock

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeKeyLossRecoveryTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dedicatedPrefs: SharedPreferences
    private lateinit var defaultPrefs: SharedPreferences
    private val signOutCalls = mutableListOf<Boolean>()

    @Before
    fun setUp() {
        defaultPrefs = PreferenceManager.getDefaultSharedPreferences(application)
        dedicatedPrefs = application.getSharedPreferences(
            PasscodePreferenceStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        defaultPrefs.edit().clear().commit()
        dedicatedPrefs.edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @After
    fun tearDown() {
        PasscodeUnlockActivity.keyLossRecoveryOverride = null
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @Test
    fun lostKeySignsOutThenClearsPasscodeAndDeletesKeyAlias() {
        val keyProvider = NullKeyProvider()
        val appLock = createAppLockWithStoredPin(keyProvider)

        assertFalse(appLock.verifyPassword(PIN))
        assertTrue(appLock.isPasscodeKeyLost())

        assertTrue(recoveryFor(appLock).recoverIfKeyLost(application, appLock))

        // Sign-out ran once, while the passcode was still set.
        assertEquals(listOf(true), signOutCalls)
        assertFalse(appLock.isPasswordLocked())
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertEquals(1, keyProvider.deleteCount)
    }

    @Test
    fun wrongPinWithKeyPresentDoesNotSignOut() {
        val keyProvider = WorkingKeyProvider()
        val appLock = createAppLock(keyProvider)
        assertTrue(appLock.setPassword(PIN))

        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertFalse(appLock.isPasscodeKeyLost())
        assertFalse(recoveryFor(appLock).recoverIfKeyLost(application, appLock))

        assertTrue(signOutCalls.isEmpty())
        assertTrue(appLock.isPasswordLocked())
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun keystoreErrorIsNotTreatedAsLostKey() {
        val appLock = createAppLockWithStoredPin(ThrowingKeyProvider())

        assertFalse(appLock.verifyPassword(PIN))
        assertFalse(appLock.isPasscodeKeyLost())
        assertFalse(recoveryFor(appLock).recoverIfKeyLost(application, appLock))

        assertTrue(signOutCalls.isEmpty())
        assertTrue(appLock.isPasswordLocked())
    }

    @Test
    fun legacyPinNeedsNoKeySoItIsNotTreatedAsLostKey() {
        defaultPrefs.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, PIN.hashCode()).commit()
        val appLock = createAppLock(NullKeyProvider())

        assertFalse(appLock.isPasscodeKeyLost())
        assertFalse(recoveryFor(appLock).recoverIfKeyLost(application, appLock))
        assertTrue(signOutCalls.isEmpty())
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun unlockScreenWithLostKeySignsOutAndOpensSignIn() {
        val keyProvider = NullKeyProvider()
        val appLock = createAppLockWithStoredPin(keyProvider)
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = FakeBiometricGateway(available = false)
        PasscodeUnlockActivity.keyLossRecoveryOverride = recoveryFor(appLock)

        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        listOf(R.id.button1, R.id.button2, R.id.button3, R.id.button4).forEach {
            activity.findViewById<View>(it).performClick()
        }

        assertEquals(listOf(true), signOutCalls)
        assertFalse(appLock.isPasswordLocked())
        assertEquals(1, keyProvider.deleteCount)
        assertTrue(activity.isFinishing)
        assertEquals(
            application.getString(R.string.passcode_key_lost_signed_out),
            ShadowToast.getTextOfLatestToast(),
        )

        val launched = shadowOf(activity).nextStartedActivity
        assertNotNull(launched)
        assertEquals(NotesActivity::class.java.name, launched.component?.className)
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
            launched.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private fun recoveryFor(appLock: AbstractAppLock) =
        PasscodeKeyLossRecovery(signOut = { signOutCalls.add(appLock.isPasswordLocked()) })

    /** Stores an HMAC PIN made with a key that existed, then hands back a lock whose key is gone. */
    private fun createAppLockWithStoredPin(keyProvider: PasscodeKeyProvider): DefaultAppLock {
        assertTrue(createAppLock(WorkingKeyProvider()).setPassword(PIN))
        return createAppLock(keyProvider)
    }

    private fun createAppLock(keyProvider: PasscodeKeyProvider): DefaultAppLock {
        val store = PasscodePreferenceStore(dedicatedPrefs, defaultPrefs) { keyProvider.deleteKey() }
        return DefaultAppLock(
            currentApp = application,
            preferenceStore = store,
            hmacVerifier = PasscodeHmacVerifier(keyProvider),
            clockMillis = System::currentTimeMillis,
        )
    }

    private class NullKeyProvider : PasscodeKeyProvider {
        var deleteCount = 0
            private set

        override fun getOrCreateKey(): SecretKey = throw KeyStoreException("Keystore unavailable")
        override fun getKey(): SecretKey? = null
        override fun deleteKey() {
            deleteCount++
        }
    }

    private class WorkingKeyProvider : PasscodeKeyProvider {
        private var key: SecretKey? = null

        override fun getOrCreateKey(): SecretKey = key ?: generateKey().also { key = it }

        override fun getKey(): SecretKey? = key
        override fun deleteKey() {
            key = null
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance(PasscodeHmacVerifier.HMAC_ALGORITHM).run {
                init(256)
                generateKey()
            }
    }

    private class ThrowingKeyProvider : PasscodeKeyProvider {
        override fun getOrCreateKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun getKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun deleteKey() = throw KeyStoreException("Simulated Keystore failure")
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
    }
}
