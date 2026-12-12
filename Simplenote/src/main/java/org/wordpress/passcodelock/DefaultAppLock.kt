package org.wordpress.passcodelock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import org.wordpress.passcodelock.PasscodePreferenceStore.StoredPassword
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESKeySpec
import kotlin.math.abs

open class DefaultAppLock internal constructor(
    private val currentApp: Application,
    private val preferenceStore: PasscodePreferenceStore,
    private val hmacVerifier: PasscodeHmacVerifier,
    private val clockMillis: () -> Long,
) : AbstractAppLock() {

    constructor(app: Application) : this(
        currentApp = app,
        preferenceStore = PasscodePreferenceStore.from(app),
        hmacVerifier = PasscodeHmacVerifier(),
        clockMillis = System::currentTimeMillis,
    )

    private var lostFocusTimeMillis: Long? = null

    /** [PasscodeUnlockActivity] is always exempt. */
    override fun isExemptActivity(name: String?): Boolean =
        UNLOCK_CLASS_NAME == name || super.isExemptActivity(name)

    override fun onActivityPaused(activity: Activity) {
        if (!isExemptActivity(activity.javaClass.name)) {
            lostFocusTimeMillis = clockMillis()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        if (!isExemptActivity(activity.javaClass.name) && shouldShowUnlockScreen()) {
            val intent = Intent(activity.applicationContext, PasscodeUnlockActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.application.startActivity(intent)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityDestroyed(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}

    override fun enable() {
        if (!isPasswordLocked()) return
        if (isSupportedApi()) {
            currentApp.unregisterActivityLifecycleCallbacks(this)
            currentApp.registerActivityLifecycleCallbacks(this)
        }
    }

    override fun disable() {
        if (isSupportedApi()) {
            currentApp.unregisterActivityLifecycleCallbacks(this)
        }
    }

    override fun isPasswordLocked(): Boolean = preferenceStore.getPassword() != null

    override fun setPassword(password: String?): Boolean {
        if (password.isNullOrEmpty()) {
            val cleared = preferenceStore.clearPassword()
            if (cleared) {
                hmacVerifier.deleteKey()
                disable()
            }
            return cleared
        }

        val encodedHmac = hmacVerifier.createVerifier(password) ?: return false
        if (!preferenceStore.setPasswordHmac(encodedHmac)) {
            return false
        }
        enable()
        return true
    }

    override fun isFingerprintEnabled(): Boolean = preferenceStore.isFingerprintEnabled()

    override fun enableFingerprint(): Boolean = preferenceStore.setFingerprintEnabled(true)

    override fun disableFingerprint(): Boolean = preferenceStore.setFingerprintEnabled(false)

    override fun forcePasswordLock() {
        lostFocusTimeMillis = null
    }

    override fun unlockWithBiometric() {
        lostFocusTimeMillis = clockMillis()
    }

    override fun verifyPassword(password: String?): Boolean {
        if (password.isNullOrEmpty()) return false

        val stored = preferenceStore.getPassword() ?: return false
        var shouldUpgradeToHmac = false
        val matched = when (stored) {
            is StoredPassword.HmacV1 -> hmacVerifier.verify(password, stored.encoded)
            is StoredPassword.LegacyHashCode -> {
                shouldUpgradeToHmac = true
                password.hashCode() == stored.hashCode
            }
            is StoredPassword.LegacyMd5 -> {
                shouldUpgradeToHmac = true
                verifyLegacyMd5(password, stored.hexDigest)
            }
            is StoredPassword.LegacyDes -> {
                shouldUpgradeToHmac = true
                verifyLegacyDes(password, stored.ciphertext)
            }
            StoredPassword.Invalid -> false
        }

        if (!matched) return false

        if (shouldUpgradeToHmac) {
            // Best-effort opportunistic migration; never fail unlock if Keystore write fails.
            hmacVerifier.createVerifier(password)?.let { encoded ->
                preferenceStore.setPasswordHmac(encoded)
            }
        }
        lostFocusTimeMillis = clockMillis()
        return true
    }

    private fun shouldShowUnlockScreen(): Boolean {
        if (!isPasswordLocked()) return false
        val lostFocus = lostFocusTimeMillis ?: return true

        val currentTimeoutSeconds = getTimeout()
        setOneTimeTimeout(DEFAULT_TIMEOUT_S)

        if (timeSinceLockedSeconds(lostFocus) < currentTimeoutSeconds) return false
        lostFocusTimeMillis = null
        return true
    }

    private fun timeSinceLockedSeconds(lostFocus: Long): Long =
        abs((clockMillis() - lostFocus) / 1000L)

    private fun verifyLegacyMd5(password: String, storedHex: String): Boolean {
        val computed = legacyMd5Hash(password) ?: return false
        return MessageDigest.isEqual(
            storedHex.lowercase(Locale.US).toByteArray(StandardCharsets.UTF_8),
            computed.lowercase(Locale.US).toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun legacyMd5Hash(rawPassword: String): String? = runCatching {
        val digest = MessageDigest.getInstance("MD5")
            .digest((OLD_PASSWORD_SALT + rawPassword + OLD_PASSWORD_SALT).toByteArray(StandardCharsets.UTF_8))
        BigInteger(1, digest).toString(16).padStart(32, '0')
    }.getOrNull()

    private fun verifyLegacyDes(password: String, storedValue: String): Boolean {
        val storedPin = legacyDesPin(storedValue) ?: return false
        return MessageDigest.isEqual(
            storedPin.lowercase(Locale.US).toByteArray(StandardCharsets.UTF_8),
            password.lowercase(Locale.US).toByteArray(StandardCharsets.UTF_8),
        )
    }

    companion object {
        private val UNLOCK_CLASS_NAME: String = PasscodeUnlockActivity::class.java.name
        private const val OLD_PASSWORD_SALT = "sadasauidhsuyeuihdahdiauhs"
        // Read-only legacy constants from the 2014 PasscodeLock format, retained solely to
        // decrypt and migrate pre-2015 stored PINs to Keystore HMAC on first unlock.
        private const val LEGACY_DES_SECRET = "5-maggio-2002-Karel-Poborsky"
        private const val LEGACY_DES_TRANSFORMATION = "DES/ECB/PKCS5Padding"
        private const val LEGACY_PIN_LENGTH = 4

        @JvmStatic
        fun isSupportedApi(): Boolean = true

        /**
         * Reads the PIN out of a 2014-format value the way upstream PasscodeLock (Simplenote 2.40)
         * does: DES-decrypt it, or use the value as-is if it doesn't decrypt (the old writer's
         * fallback), then take the middle four characters. Any salt that wraps the PIN
         * symmetrically therefore works, since the app's own salt was a private build value.
         */
        internal fun legacyDesPin(storedValue: String): String? {
            if (storedValue.isEmpty()) return null
            val plainText = decryptLegacyDes(storedValue) ?: storedValue
            if (plainText.length < LEGACY_PIN_LENGTH) return null
            val middle = plainText.length / 2
            return plainText.substring(middle - LEGACY_PIN_LENGTH / 2, middle + LEGACY_PIN_LENGTH / 2)
        }

        // Read-only decryption for the legacy 2014 DES/ECB format; never used for encryption.
        @SuppressLint("GetInstance")
        private fun decryptLegacyDes(ciphertext: String): String? = runCatching {
            val keySpec = DESKeySpec(LEGACY_DES_SECRET.toByteArray(StandardCharsets.UTF_8))
            val key = SecretKeyFactory.getInstance("DES").generateSecret(keySpec)
            val encryptedBytes = Base64.decode(ciphertext, Base64.DEFAULT)
            val cipher = Cipher.getInstance(LEGACY_DES_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key)
            String(cipher.doFinal(encryptedBytes), StandardCharsets.UTF_8)
        }.getOrNull()
    }
}
