package org.wordpress.passcodelock

import android.app.Application
import android.content.SharedPreferences
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodePreferenceStoreStateTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dedicated: SharedPreferences
    private lateinit var legacy: SharedPreferences
    private var keystoreClears = 0

    @Before
    fun setUp() {
        dedicated = application.getSharedPreferences("store_test_dedicated", 0)
        legacy = application.getSharedPreferences("store_test_legacy", 0)
        dedicated.edit().clear().commit()
        legacy.edit().clear().commit()
        keystoreClears = 0
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @After
    fun tearDown() {
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    private fun store(
        dedicatedPrefs: SharedPreferences = dedicated,
        legacyPrefs: SharedPreferences = legacy,
    ) = PasscodePreferenceStore(dedicatedPrefs, legacyPrefs) { keystoreClears++ }

    private fun markMigrated() {
        dedicated.edit().putBoolean(PasscodePreferenceStore.MIGRATION_COMPLETE_KEY, true).commit()
    }

    @Test
    fun getPasswordIsNullWhenNothingStored() {
        assertNull(store().getPassword())
    }

    @Test
    fun getPasswordReturnsHmacV1FromDedicatedStore() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "v1:salt:mac").commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.HmacV1("v1:salt:mac"), store().getPassword())
    }

    @Test
    fun hmacTakesPrecedenceOverLegacyMd5AndHashCode() {
        markMigrated()
        dedicated.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac")
            .putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "md5")
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, 1)
            .commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.HmacV1("hmac"), store().getPassword())
    }

    @Test
    fun getPasswordReturnsLegacyMd5() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "abcd").commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyMd5("abcd"), store().getPassword())
    }

    @Test
    fun getPasswordReturnsLegacyHashCode() {
        markMigrated()
        dedicated.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 1234).commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyHashCode(1234), store().getPassword())
    }

    @Test
    fun getPasswordReturnsLegacyDesForDecryptableCiphertext() {
        markMigrated()
        val ciphertext = desEncrypt(DES_SALT + "1234" + DES_SALT)
        dedicated.edit().putString(PasscodePreferenceStore.PASSWORD_KEY, ciphertext).commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyDes(ciphertext), store().getPassword())
    }

    @Test
    fun getPasswordReturnsInvalidForUndecryptableDesString() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.PASSWORD_KEY, "not-des").commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.Invalid, store().getPassword())
    }

    @Test
    fun getPasswordReturnsInvalidForWrongTypes() {
        markMigrated()
        dedicated.edit().putInt(PasscodePreferenceStore.HMAC_PASSWORD_KEY, 5).commit()
        assertEquals(PasscodePreferenceStore.StoredPassword.Invalid, store().getPassword())

        dedicated.edit().remove(PasscodePreferenceStore.HMAC_PASSWORD_KEY)
            .putBoolean(PasscodePreferenceStore.OLD_PASSWORD_KEY, true).commit()
        assertEquals(PasscodePreferenceStore.StoredPassword.Invalid, store().getPassword())

        dedicated.edit().remove(PasscodePreferenceStore.OLD_PASSWORD_KEY)
            .putBoolean(PasscodePreferenceStore.PASSWORD_KEY, true).commit()
        assertEquals(PasscodePreferenceStore.StoredPassword.Invalid, store().getPassword())
    }

    @Test
    fun getPasswordMigratesLegacyValuesIntoDedicatedStoreAndRemovesThem() {
        legacy.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, 42)
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, false)
            .commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyHashCode(42), store().getPassword())

        assertEquals(42, dedicated.getInt(PasscodePreferenceStore.PASSWORD_KEY, -1))
        assertFalse(dedicated.getBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true))
        assertTrue(dedicated.getBoolean(PasscodePreferenceStore.MIGRATION_COMPLETE_KEY, false))
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(legacy.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
    }

    @Test
    fun migrationPrefersDedicatedValuesAndFallsBackToLegacyPerKey() {
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "dedicated-hmac").commit()
        legacy.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "legacy-hmac")
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, false)
            .commit()

        val store = store()

        assertEquals(PasscodePreferenceStore.StoredPassword.HmacV1("dedicated-hmac"), store.getPassword())
        assertFalse(store.isFingerprintEnabled())
    }

    @Test
    fun invalidTypesAreNotMigratedAndLegacyIsKept() {
        legacy.edit().putBoolean(PasscodePreferenceStore.HMAC_PASSWORD_KEY, true).commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.Invalid, store().getPassword())

        assertFalse(dedicated.getBoolean(PasscodePreferenceStore.MIGRATION_COMPLETE_KEY, false))
        assertTrue(legacy.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun migratedStoreStillCleansUpLeftoverLegacyValues() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 7).commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.HmacV1("hmac"), store().getPassword())

        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertEquals("hmac", dedicated.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null))
    }

    @Test
    fun failedLegacyRemovalIsRetriedOnNextRead() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 7).commit()
        val failing = FailingCommits(legacy)
        failing.failing = true
        val store = store(legacyPrefs = failing.prefs)

        store.getPassword()
        assertTrue(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))

        failing.failing = false
        store.getPassword()
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun setPasswordHmacReplacesLegacyPasswordsAndKeepsValidFingerprint() {
        markMigrated()
        dedicated.edit()
            .putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "md5")
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, 9)
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, false)
            .commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 9).commit()

        assertTrue(store().setPasswordHmac("v1:new"))

        assertEquals("v1:new", dedicated.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null))
        assertFalse(dedicated.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
        assertFalse(dedicated.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(dedicated.getBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true))
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun setPasswordHmacDropsMalformedFingerprint() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.FINGERPRINT_KEY, "yes").commit()

        assertTrue(store().setPasswordHmac("v1:new"))
        assertFalse(dedicated.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
        assertEquals("v1:new", dedicated.getString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, null))
    }

    @Test
    fun setPasswordHmacReturnsFalseAndLeavesStateWhenCommitFails() {
        markMigrated()
        val failing = FailingCommits(dedicated)
        failing.failing = true

        assertFalse(store(dedicatedPrefs = failing.prefs).setPasswordHmac("v1:new"))
        assertFalse(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun clearPasswordRemovesPasscodeAndFingerprintFromBothStores() {
        markMigrated()
        dedicated.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac")
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true)
            .commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 1).commit()

        assertTrue(store().clearPassword())

        assertNull(store().getPassword())
        assertFalse(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(dedicated.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertEquals(0, keystoreClears)
    }

    @Test
    fun clearPasswordReturnsFalseWhenCommitFails() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        val failing = FailingCommits(dedicated)
        failing.failing = true

        assertFalse(store(dedicatedPrefs = failing.prefs).clearPassword())
        assertTrue(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun fingerprintDefaultsToEnabledWhenNotStored() {
        assertTrue(store().isFingerprintEnabled())
    }

    @Test
    fun setFingerprintEnabledPersistsBothValues() {
        val store = store()

        assertTrue(store.setFingerprintEnabled(false))
        assertFalse(store.isFingerprintEnabled())
        assertFalse(dedicated.getBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true))

        assertTrue(store.setFingerprintEnabled(true))
        assertTrue(store.isFingerprintEnabled())
    }

    @Test
    fun setFingerprintEnabledReturnsFalseWhenCommitFails() {
        val failing = FailingCommits(dedicated)
        failing.failing = true

        assertFalse(store(dedicatedPrefs = failing.prefs).setFingerprintEnabled(false))
        assertFalse(dedicated.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
    }

    @Test
    fun malformedFingerprintValueReadsAsDisabled() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.FINGERPRINT_KEY, "yes").commit()

        assertFalse(store().isFingerprintEnabled())
    }

    @Test
    fun prepareForBackupMigratesLegacyAndRemovesIt() {
        legacy.edit().putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "md5").commit()

        assertTrue(store().prepareForBackup())

        assertEquals("md5", dedicated.getString(PasscodePreferenceStore.OLD_PASSWORD_KEY, null))
        assertTrue(dedicated.getBoolean(PasscodePreferenceStore.MIGRATION_COMPLETE_KEY, false))
        assertFalse(legacy.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
    }

    @Test
    fun prepareForBackupSucceedsWithoutWritesWhenAlreadyMigratedAndClean() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        val failing = FailingCommits(dedicated)
        failing.failing = true

        assertTrue(store(dedicatedPrefs = failing.prefs).prepareForBackup())
    }

    @Test
    fun prepareForBackupFailsWhenStateHasInvalidTypes() {
        legacy.edit().putBoolean(PasscodePreferenceStore.OLD_PASSWORD_KEY, true).commit()

        assertFalse(store().prepareForBackup())
        assertTrue(legacy.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
        assertFalse(dedicated.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
    }

    @Test
    fun prepareForBackupFailsWhenLegacyRemovalFailsThenRetriesCleanup() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 3).commit()
        val failing = FailingCommits(legacy)
        failing.failing = true
        val store = store(legacyPrefs = failing.prefs)

        assertFalse(store.prepareForBackup())
        assertTrue(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))

        failing.failing = false
        assertTrue(store.prepareForBackup())
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun clearPasscodeWithRetryClearsStoresAndKeystore() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 3).commit()

        assertTrue(store().clearPasscodeWithRetry())

        assertEquals(1, keystoreClears)
        assertFalse(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun clearPasscodeWithRetrySkipsKeystoreWhenBothAttemptsFail() {
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        val failing = FailingCommits(dedicated)
        failing.failing = true

        assertFalse(store(dedicatedPrefs = failing.prefs).clearPasscodeWithRetry())

        assertEquals(0, keystoreClears)
        assertEquals(2, failing.commitAttempts)
        assertTrue(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun legacyMd5TakesPrecedenceOverPlainPasswordKey() {
        markMigrated()
        dedicated.edit()
            .putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "md5")
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, 1)
            .commit()

        assertEquals(PasscodePreferenceStore.StoredPassword.LegacyMd5("md5"), store().getPassword())
    }

    @Test
    fun failedMigrationCommitStillServesLegacyValuesAndKeepsThemInLegacyStore() {
        legacy.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "legacy-hmac").commit()
        val failing = FailingCommits(dedicated)
        failing.failing = true

        val result = store(dedicatedPrefs = failing.prefs).getPassword()

        assertEquals(PasscodePreferenceStore.StoredPassword.HmacV1("legacy-hmac"), result)
        assertTrue(legacy.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(dedicated.contains(PasscodePreferenceStore.MIGRATION_COMPLETE_KEY))
    }

    @Test
    fun setFingerprintEnabledReturnsFalseAndWritesNothingWhenStoredTypesAreInvalid() {
        markMigrated()
        dedicated.edit().putInt(PasscodePreferenceStore.HMAC_PASSWORD_KEY, 5).commit()

        assertFalse(store().setFingerprintEnabled(false))
        assertFalse(dedicated.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
        assertEquals(5, dedicated.getInt(PasscodePreferenceStore.HMAC_PASSWORD_KEY, -1))
    }

    @Test
    fun clearPasscodeWithRetrySucceedsWhenOnlyFirstAttemptFails() {
        markMigrated()
        dedicated.edit().putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "hmac").commit()
        val failing = FailingCommits(dedicated)
        failing.failuresRemaining = 1

        assertTrue(store(dedicatedPrefs = failing.prefs).clearPasscodeWithRetry())

        assertEquals(2, failing.commitAttempts)
        assertEquals(1, keystoreClears)
        assertFalse(dedicated.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun clearPasscodeWithRetrySkipsKeystoreWhenLegacyRemovalFails() {
        markMigrated()
        legacy.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, 3).commit()
        val failing = FailingCommits(legacy)
        failing.failing = true

        assertFalse(store(legacyPrefs = failing.prefs).clearPasscodeWithRetry())

        assertEquals(0, keystoreClears)
        assertTrue(legacy.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    private fun desEncrypt(clearText: String): String {
        val key = SecretKeyFactory.getInstance("DES")
            .generateSecret(DESKeySpec(DES_SECRET.toByteArray(StandardCharsets.UTF_8)))
        val cipher = Cipher.getInstance("DES")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return Base64.encodeToString(cipher.doFinal(clearText.toByteArray(StandardCharsets.UTF_8)), Base64.DEFAULT)
    }

    private class FailingCommits(private val delegate: SharedPreferences) {
        @Volatile
        var failing = false
        var failuresRemaining = 0
        var commitAttempts = 0

        val prefs: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            val result = invoke(method, delegate, args)
            if (method.name == "edit") wrapEditor(result as SharedPreferences.Editor) else result
        } as SharedPreferences

        private fun wrapEditor(editor: SharedPreferences.Editor): SharedPreferences.Editor {
            lateinit var proxy: SharedPreferences.Editor
            proxy = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { _, method, args ->
                if (method.name == "commit") {
                    commitAttempts++
                    if (failing || failuresRemaining > 0) {
                        if (failuresRemaining > 0) failuresRemaining--
                        false
                    } else {
                        invoke(method, editor, args)
                    }
                } else {
                    val result = invoke(method, editor, args)
                    if (result === editor) proxy else result
                }
            } as SharedPreferences.Editor
            return proxy
        }

        private fun invoke(method: java.lang.reflect.Method, target: Any, args: Array<Any?>?): Any? = try {
            method.invoke(target, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private companion object {
        const val DES_SECRET = "5-maggio-2002-Karel-Poborsky"
        const val DES_SALT = "71a6d8bd-e860-4bf8-9970-eb2d904f6bc7"
    }
}
