package org.wordpress.passcodelock

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Base64
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteWidgetLightConfigureActivity
import com.automattic.simplenote.SimplenoteAppLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyStoreException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeHmacAndMigrationTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dedicatedPrefs: android.content.SharedPreferences
    private lateinit var defaultPrefs: android.content.SharedPreferences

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
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    @Test
    fun setPasswordStoresHmacInDedicatedPrefsAndNeverPlaintextOrHashCode() {
        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)

        assertTrue(appLock.setPassword(PIN))
        assertTrue(appLock.isPasswordLocked())

        val storedHmac = dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)
        assertNotNull(storedHmac)
        assertTrue(storedHmac!!.startsWith("v1:"))
        assertFalse(storedHmac.contains(PIN))
        assertFalse(storedHmac.contains(PIN.hashCode().toString()))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))

        assertTrue(appLock.verifyPassword(PIN))
        assertFalse(appLock.verifyPassword(WRONG_PIN))
    }

    @Test
    fun twoSetPasswordsForSamePinProduceDistinctSalts() {
        val verifier = PasscodeHmacVerifier(InMemoryKeyProvider())
        val first = verifier.createVerifier(PIN)
        val second = verifier.createVerifier(PIN)

        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)
        assertTrue(verifier.verify(PIN, first!!))
        assertTrue(verifier.verify(PIN, second!!))
    }

    @Test
    fun hmacVerifierFailsClosedOnMalformedMissingRotatedOrErrorKey() {
        val keyProvider = InMemoryKeyProvider()
        val verifier = PasscodeHmacVerifier(keyProvider)
        val encoded = verifier.createVerifier(PIN)!!

        assertFalse(verifier.verify(PIN, ""))
        assertFalse(verifier.verify(PIN, "v1:not-enough-parts"))
        assertFalse(verifier.verify(PIN, "v2:aaaa:bbbb"))
        assertFalse(verifier.verify(PIN, "v1:!!!:!!!"))

        // Key rotation invalidates existing HMACs cleanly without throwing.
        keyProvider.rotateKey()
        assertFalse(verifier.verify(PIN, encoded))

        // Deleted key fails closed without generating a new key.
        keyProvider.deleteKey()
        assertFalse(verifier.verify(PIN, encoded))
        assertNull(keyProvider.getKey())

        // Keystore exception fails closed on both create and verify.
        val failingVerifier = PasscodeHmacVerifier(FailingKeyProvider())
        assertNull(failingVerifier.createVerifier(PIN))
        assertFalse(failingVerifier.verify(PIN, encoded))
    }

    @Test
    fun legacyIntHashPinUnlocksAndMigratesToKeystoreHmac() {
        defaultPrefs.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, PIN.hashCode())
            .commit()

        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)

        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))

        // Migrated to HMAC in dedicated prefs; legacy int hash removed everywhere.
        val migrated = dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)
        assertNotNull(migrated)
        assertTrue(migrated!!.startsWith("v1:"))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))

        // Subsequent unlock uses the new HMAC verifier.
        assertTrue(appLock.verifyPassword(PIN))
        assertFalse(appLock.verifyPassword(WRONG_PIN))
    }

    @Test
    fun legacyMd5PinUnlocksAndMigratesToKeystoreHmac() {
        defaultPrefs.edit()
            .putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, legacyMd5(PIN))
            .commit()

        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)

        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))

        val migrated = dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)
        assertNotNull(migrated)
        assertTrue(migrated!!.startsWith("v1:"))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))

        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun legacyUnlockStillSucceedsIfOpportunisticHmacMigrationFails() {
        defaultPrefs.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, PIN.hashCode())
            .commit()

        val appLock = createAppLock(keyProvider = FailingKeyProvider())

        assertTrue("Existing user must never be locked out if Keystore write fails", appLock.verifyPassword(PIN))
        // Legacy verifier remains intact so a later unlock can retry migration.
        assertTrue(appLock.isPasswordLocked())
        assertTrue(appLock.verifyPassword(PIN))
    }

    @Test
    fun setPasswordFailureDoesNotEraseExistingPin() {
        val workingProvider = InMemoryKeyProvider()
        val workingLock = createAppLock(keyProvider = workingProvider)
        assertTrue(workingLock.setPassword(PIN))

        val failingLock = createAppLock(keyProvider = FailingKeyProvider())
        assertFalse(failingLock.setPassword("5678"))

        // Original PIN is still intact and unlocks cleanly.
        assertTrue(workingLock.isPasswordLocked())
        assertTrue(workingLock.verifyPassword(PIN))
    }

    @Test
    fun legacyDesPinUnlocksOnceAndMigratesToKeystoreHmac() {
        val legacyDesCiphertext = legacyDesEncrypt(PIN)
        defaultPrefs.edit()
            .putString(PasscodePreferenceStore.PASSWORD_KEY, legacyDesCiphertext)
            .commit()

        val keyProvider = InMemoryKeyProvider()
        val store = PasscodePreferenceStore(dedicatedPrefs, defaultPrefs) { keyProvider.deleteKey() }
        val appLock = DefaultAppLock(
            currentApp = application,
            preferenceStore = store,
            hmacVerifier = PasscodeHmacVerifier(keyProvider),
            clockMillis = System::currentTimeMillis,
        )

        assertTrue(appLock.isPasswordLocked())
        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyDes(legacyDesCiphertext), store.getPassword())

        // Wrong PIN fails and leaves the legacy DES entry intact (no migration).
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyDes(legacyDesCiphertext), store.getPassword())
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))

        // Correct PIN unlocks once, writes the HMAC verifier, and deletes the legacy DES value.
        assertTrue(appLock.verifyPassword(PIN))
        val migrated = dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)
        assertNotNull(migrated)
        assertTrue(migrated!!.startsWith("v1:"))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertTrue(store.getPassword() is PasscodePreferenceStore.StoredPassword.HmacV1)

        // Subsequent unlocks use the HMAC verifier; wrong PIN still fails.
        assertTrue(appLock.verifyPassword(PIN))
        assertFalse(appLock.verifyPassword(WRONG_PIN))
    }

    @Test
    fun anOlderFormatPinUnlocksWhateverSurroundsIt() {
        assertStoredPinUnlocks(legacyDesEncryptRaw("another-salt$PIN" + "another-salt"))
    }

    @Test
    fun anOlderFormatPinWithNothingAroundItUnlocks() {
        assertStoredPinUnlocks(legacyDesEncryptRaw(PIN))
    }

    @Test
    fun aStoredStringThatDoesNotDecryptIsReadAsItIs() {
        assertStoredPinUnlocks("ab" + PIN + "cd")
    }

    @Test
    fun aStoredStringTooShortToHoldAPinStaysLocked() {
        defaultPrefs.edit().putString(PasscodePreferenceStore.PASSWORD_KEY, "123").commit()

        val appLock = createAppLock()
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(PIN))
        assertFalse(appLock.verifyPassword("123"))
    }

    private fun assertStoredPinUnlocks(storedValue: String) {
        defaultPrefs.edit().putString(PasscodePreferenceStore.PASSWORD_KEY, storedValue).commit()

        val appLock = createAppLock()
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))
        assertTrue(dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)!!.startsWith("v1:"))
    }

    @Test
    fun aPinSetBy240AfterTheMoveReplacesTheMovedOne() {
        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)
        assertTrue(appLock.setPassword(PIN))

        // 2.40 knows only the default preferences.
        defaultPrefs.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, NEW_PIN.hashCode()).commit()

        val updated = createAppLock(keyProvider = keyProvider)
        assertFalse(updated.verifyPassword(PIN))
        assertTrue(updated.verifyPassword(NEW_PIN))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertTrue(dedicatedPrefs.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null)!!.startsWith("v1:"))
    }

    @Test
    fun aPinSetBy240AfterThePasscodeWasTurnedOffLocksAgain() {
        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)
        assertTrue(appLock.setPassword(PIN))
        assertTrue(appLock.setPassword(""))

        defaultPrefs.edit().putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, legacyMd5(NEW_PIN)).commit()

        val updated = createAppLock(keyProvider = keyProvider)
        assertTrue(updated.isPasswordLocked())
        assertTrue(updated.verifyPassword(NEW_PIN))
    }

    @Test
    fun aFingerprintTurnedOffStaysOffWhen240SetsAPin() {
        val keyProvider = InMemoryKeyProvider()
        val appLock = createAppLock(keyProvider = keyProvider)
        assertTrue(appLock.setPassword(PIN))
        assertTrue(appLock.disableFingerprint())

        defaultPrefs.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, NEW_PIN.hashCode()).commit()

        val updated = createAppLock(keyProvider = keyProvider)
        assertTrue(updated.verifyPassword(NEW_PIN))
        assertFalse(updated.isFingerprintEnabled())
    }

    @Test
    fun anOldCopyThatCouldNotBeDeletedDoesNotBringBackItsPin() {
        val keyProvider = InMemoryKeyProvider()
        defaultPrefs.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, PIN.hashCode()).commit()
        val store = PasscodePreferenceStore(dedicatedPrefs, failingToCommit(defaultPrefs)) {}
        val appLock = DefaultAppLock(application, store, PasscodeHmacVerifier(keyProvider), System::currentTimeMillis)
        assertTrue(appLock.verifyPassword(PIN))
        assertTrue(appLock.setPassword(NEW_PIN))
        assertTrue(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))

        // A new process no longer knows that the deletion failed.
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        val restarted = createAppLock(keyProvider = keyProvider)

        assertFalse(restarted.verifyPassword(PIN))
        assertTrue(restarted.verifyPassword(NEW_PIN))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.SUPERSEDED_PIN_KEY))
    }

    private fun failingToCommit(delegate: SharedPreferences) = object : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor {
            val editor = mock(SharedPreferences.Editor::class.java)
            `when`(editor.remove(org.mockito.kotlin.any())).thenReturn(editor)
            return editor
        }
    }

    @Test
    fun deterministicClockControlsDefaultAndExtendedTimeouts() {
        var nowMillis = 10_000L
        val appLock = createAppLock(clockMillis = { nowMillis })
        assertTrue(appLock.setPassword(PIN))

        val activity = Robolectric.buildActivity(android.app.Activity::class.java).create().get()
        appLock.onActivityPaused(activity)

        // 1.999s elapsed (< 2s default timeout) -> no unlock screen.
        nowMillis += 1_999L
        appLock.onActivityResumed(activity)
        assertNull(shadowOf(application).nextStartedActivity)

        // 2.000s elapsed (>= 2s default timeout) -> launches PasscodeUnlockActivity.
        appLock.onActivityPaused(activity)
        nowMillis += 2_000L
        appLock.onActivityResumed(activity)
        val launched = shadowOf(application).nextStartedActivity
        assertNotNull(launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)

        // Unlock via biometric, pause, set one-time timeout (60s): 59s stays unlocked, 60s locks.
        val oneTimeTimeoutSeconds = 60
        appLock.unlockWithBiometric()
        appLock.onActivityPaused(activity)
        appLock.setOneTimeTimeout(oneTimeTimeoutSeconds)
        nowMillis += 59_000L
        appLock.onActivityResumed(activity)
        assertNull(shadowOf(application).nextStartedActivity)

        // Extended timeout was one-time, so next pause uses default 2s timeout.
        appLock.onActivityPaused(activity)
        nowMillis += 2_000L
        appLock.onActivityResumed(activity)
        assertNotNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun widgetConfigureRotationDoesNotResetLockStateAndDoublePrompt() {
        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.setPassword(PIN))

        val rotatingConfigure = mock(NoteWidgetLightConfigureActivity::class.java)
        `when`(rotatingConfigure.applicationContext).thenReturn(application)
        `when`(rotatingConfigure.application).thenReturn(application)
        `when`(rotatingConfigure.isChangingConfigurations).thenReturn(true)

        appLock.onActivityResumed(rotatingConfigure)
        verify(rotatingConfigure, times(1)).startActivity(org.mockito.kotlin.any<Intent>())

        // Destroy due to configuration change keeps isAlreadyLocked = true.
        appLock.onActivityDestroyed(rotatingConfigure)
        appLock.onActivityResumed(rotatingConfigure)
        verify(rotatingConfigure, times(1)).startActivity(org.mockito.kotlin.any<Intent>())

        // Real finish (not changing configurations) resets lock state for the next configure flow.
        `when`(rotatingConfigure.isChangingConfigurations).thenReturn(false)
        appLock.onActivityDestroyed(rotatingConfigure)
        appLock.onActivityResumed(rotatingConfigure)
        verify(rotatingConfigure, times(2)).startActivity(org.mockito.kotlin.any<Intent>())
    }

    private fun createAppLock(
        keyProvider: PasscodeKeyProvider = InMemoryKeyProvider(),
        clockMillis: () -> Long = System::currentTimeMillis,
    ): DefaultAppLock {
        val store = PasscodePreferenceStore(dedicatedPrefs, defaultPrefs) { keyProvider.deleteKey() }
        return DefaultAppLock(
            currentApp = application,
            preferenceStore = store,
            hmacVerifier = PasscodeHmacVerifier(keyProvider),
            clockMillis = clockMillis,
        )
    }

    private fun legacyMd5(pin: String): String {
        val input = OLD_PASSWORD_SALT + pin + OLD_PASSWORD_SALT
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return BigInteger(1, digest).toString(16).padStart(32, '0')
    }

    private fun legacyDesEncrypt(pin: String): String =
        legacyDesEncryptRaw(LEGACY_DES_SALT + pin + LEGACY_DES_SALT)

    private fun legacyDesEncryptRaw(clearText: String): String {
        val keySpec = DESKeySpec(LEGACY_DES_SECRET.toByteArray(StandardCharsets.UTF_8))
        val key = SecretKeyFactory.getInstance("DES").generateSecret(keySpec)
        val cipher = Cipher.getInstance("DES")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return Base64.encodeToString(cipher.doFinal(clearText.toByteArray(StandardCharsets.UTF_8)), Base64.DEFAULT)
    }

    private class InMemoryKeyProvider : PasscodeKeyProvider {
        private var key: SecretKey? = null

        override fun getOrCreateKey(): SecretKey = key ?: generateKey().also { key = it }

        override fun getKey(): SecretKey? = key

        override fun deleteKey() {
            key = null
        }

        fun rotateKey() {
            key = generateKey()
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance(PasscodeHmacVerifier.HMAC_ALGORITHM).run {
                init(256)
                generateKey()
            }
    }

    private class FailingKeyProvider : PasscodeKeyProvider {
        override fun getOrCreateKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun getKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun deleteKey() = throw KeyStoreException("Simulated Keystore failure")
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
        const val NEW_PIN = "5678"
        const val OLD_PASSWORD_SALT = "sadasauidhsuyeuihdahdiauhs"
        const val LEGACY_DES_SECRET = "5-maggio-2002-Karel-Poborsky"
        const val LEGACY_DES_SALT = "71a6d8bd-e860-4bf8-9970-eb2d904f6bc7"
    }
}
