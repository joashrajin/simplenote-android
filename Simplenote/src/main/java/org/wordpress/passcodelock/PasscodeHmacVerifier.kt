package org.wordpress.passcodelock

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Security
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

internal interface PasscodeKeyProvider {
    fun getOrCreateKey(): SecretKey
    fun getKey(): SecretKey?
    fun deleteKey()
}

internal class AndroidKeyStorePasscodeKeyProvider(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : PasscodeKeyProvider {

    override fun getOrCreateKey(): SecretKey {
        if (useRobolectricFallback()) {
            return getOrCreateRobolectricKey()
        }
        val existing = loadAndroidKeyStoreKey()
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            ANDROID_KEYSTORE,
        )
        val spec = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun getKey(): SecretKey? {
        if (useRobolectricFallback()) {
            return robolectricKey
        }
        return loadAndroidKeyStoreKey()
    }

    override fun deleteKey() {
        if (useRobolectricFallback()) {
            robolectricKey = null
            return
        }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    private fun loadAndroidKeyStoreKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(keyAlias)) {
            return null
        }
        return keyStore.getKey(keyAlias, null) as? SecretKey
    }

    private fun useRobolectricFallback(): Boolean =
        Security.getProvider(ANDROID_KEYSTORE) == null &&
            ROBOLECTRIC_FINGERPRINT.equals(Build.FINGERPRINT, ignoreCase = true)

    companion object {
        const val DEFAULT_KEY_ALIAS = "simplenote_passcode_hmac_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ROBOLECTRIC_FINGERPRINT = "robolectric"

        @Volatile
        private var robolectricKey: SecretKey? = null

        private fun getOrCreateRobolectricKey(): SecretKey =
            robolectricKey ?: synchronized(this) {
                robolectricKey ?: KeyGenerator.getInstance(PasscodeHmacVerifier.HMAC_ALGORITHM).run {
                    init(256)
                    generateKey()
                }.also { robolectricKey = it }
            }

        @VisibleForTesting
        internal fun resetRobolectricKeyForTesting() {
            robolectricKey = null
        }
    }
}

/**
 * Computes and verifies passcode PINs using a Keystore-bound HMAC-SHA256 key and a fresh per-PIN
 * random salt. Never creates a key during verification and always fails closed on errors.
 */
internal class PasscodeHmacVerifier(
    private val keyProvider: PasscodeKeyProvider = AndroidKeyStorePasscodeKeyProvider(),
    private val secureRandom: SecureRandom = SecureRandom(),
) {

    fun createVerifier(password: String): String? {
        if (password.isEmpty()) return null
        return runCatching {
            val key = keyProvider.getOrCreateKey()
            val salt = ByteArray(SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            val macBytes = computeMac(key, salt, password)
            val encodedSalt = Base64.encodeToString(salt, Base64.NO_WRAP)
            val encodedMac = Base64.encodeToString(macBytes, Base64.NO_WRAP)
            "$FORMAT_VERSION$SEPARATOR$encodedSalt$SEPARATOR$encodedMac"
        }.getOrNull()
    }

    fun verify(password: String, encodedVerifier: String): Boolean =
        checkPassword(password, encodedVerifier) == VerifyResult.MATCH

    /**
     * Like [verify], but tells a wrong PIN ([VerifyResult.MISMATCH]) apart from a Keystore key that is
     * missing or unusable ([VerifyResult.KEY_UNAVAILABLE]), in which case no PIN can ever match, and from a
     * Keystore error that may pass ([VerifyResult.CHECK_FAILED]), which says nothing about the PIN.
     */
    fun checkPassword(password: String, encodedVerifier: String): VerifyResult {
        if (password.isEmpty() || encodedVerifier.isEmpty()) return VerifyResult.MISMATCH
        return runCatching {
            val parts = encodedVerifier.split(SEPARATOR)
            if (parts.size != 3 || parts[0] != FORMAT_VERSION) {
                return VerifyResult.MISMATCH
            }
            val salt = Base64.decode(parts[1], Base64.NO_WRAP)
            val expectedMac = Base64.decode(parts[2], Base64.NO_WRAP)
            if (salt.size != SALT_LENGTH_BYTES || expectedMac.size != HMAC_SHA256_LENGTH_BYTES) {
                return VerifyResult.MISMATCH
            }
            when (val result = computeMacWithStoredKey(salt, password)) {
                is KeyMac.Computed ->
                    if (MessageDigest.isEqual(expectedMac, result.mac)) VerifyResult.MATCH else VerifyResult.MISMATCH
                KeyMac.Lost -> VerifyResult.KEY_UNAVAILABLE
                KeyMac.Failed -> VerifyResult.CHECK_FAILED
            }
        }.getOrDefault(VerifyResult.MISMATCH)
    }

    /** Whether the stored key can be used now. Never creates a key. */
    fun checkKey(): KeyState = when (computeMacWithStoredKey(ByteArray(SALT_LENGTH_BYTES), "")) {
        is KeyMac.Computed -> KeyState.USABLE
        KeyMac.Lost -> KeyState.LOST
        KeyMac.Failed -> KeyState.FAILING
    }

    /**
     * Retries once on a Keystore error that isn't permanent, and reports [KeyMac.Failed] (not
     * [KeyMac.Lost]) if it still fails, so a passing hiccup is never mistaken for a lost key.
     */
    private fun computeMacWithStoredKey(salt: ByteArray, password: String): KeyMac {
        repeat(KEY_ATTEMPTS) {
            try {
                val key = keyProvider.getKey() ?: return KeyMac.Lost
                return KeyMac.Computed(computeMac(key, salt, password))
            } catch (e: Exception) {
                if (e.isPermanentKeyFailure()) return KeyMac.Lost
            }
        }
        return KeyMac.Failed
    }

    private fun Throwable.isPermanentKeyFailure(): Boolean =
        generateSequence(this) { it.cause }
            .take(MAX_CAUSE_DEPTH)
            .any { it is KeyPermanentlyInvalidatedException || it is UnrecoverableKeyException }

    fun deleteKey() {
        runCatching { keyProvider.deleteKey() }
    }

    private fun computeMac(key: SecretKey, salt: ByteArray, password: String): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(key)
        mac.update(salt)
        mac.update(DOMAIN_SEPARATOR)
        return mac.doFinal(password.toByteArray(StandardCharsets.UTF_8))
    }

    enum class VerifyResult { MATCH, MISMATCH, CHECK_FAILED, KEY_UNAVAILABLE }

    enum class KeyState { USABLE, FAILING, LOST }

    private sealed interface KeyMac {
        class Computed(val mac: ByteArray) : KeyMac
        object Lost : KeyMac
        object Failed : KeyMac
    }

    companion object {
        const val HMAC_ALGORITHM = "HmacSHA256"
        private const val FORMAT_VERSION = "v1"
        private const val SEPARATOR = ":"
        private const val DOMAIN_SEPARATOR: Byte = 0
        private const val SALT_LENGTH_BYTES = 16
        private const val HMAC_SHA256_LENGTH_BYTES = 32
        private const val KEY_ATTEMPTS = 2
        private const val MAX_CAUSE_DEPTH = 8
    }
}
