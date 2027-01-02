package org.wordpress.passcodelock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.Window
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import org.wordpress.passcodelock.PasscodePreferenceStore.StoredPassword
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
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

    /**
     * True from the moment the unlock screen is shown (or the lock is forced) until a successful
     * PIN or biometric unlock, or until the passcode is cleared. While set, pausing an activity
     * does not start a new grace period, and every non-exempt resume shows the unlock screen.
     */
    private var unlockPending = false
        set(value) {
            field = value
            if (!value) uncoverAll()
        }

    /** Screens and dialogs kept covered until the unlock. */
    private val coveredViews: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    private var lastCheckFailed = false

    /** Whether this process has already counted towards a key that keeps failing. */
    private var keyErrorCounted = false

    /** [PasscodeUnlockActivity] is always exempt, in any task. */
    override fun isExemptActivity(name: String?): Boolean =
        UNLOCK_CLASS_NAME == name || super.isExemptActivity(name)

    override fun isExempt(activity: Activity): Boolean =
        UNLOCK_CLASS_NAME == activity.javaClass.name || super.isExempt(activity)

    override fun onActivityPaused(activity: Activity) {
        // Showing the unlock screen pauses the activity underneath; that must not open a grace window.
        if (!unlockPending && !isExempt(activity)) {
            lostFocusTimeMillis = clockMillis()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        if (!isExempt(activity) && shouldShowUnlockScreen()) {
            markUnlockPending()
            cover(activity)
            val intent = Intent(activity.applicationContext, PasscodeUnlockActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.application.startActivity(intent)
        } else {
            coverableViews(activity).forEach { if (coveredViews.remove(it)) it.alpha = 1f }
        }
    }

    // Alpha keeps the focus, cursor and keyboard, which an invisible view would lose.
    protected fun cover(activity: Activity) {
        coverableViews(activity).forEach {
            it.alpha = 0f
            coveredViews.add(it)
        }
    }

    private fun uncoverAll() {
        coveredViews.forEach { it.alpha = 1f }
        coveredViews.clear()
    }

    /** Windows of [activity] besides its own and its dialog fragments', such as a plain dialog's. */
    protected open fun otherWindows(activity: Activity): List<Window> = emptyList()

    // The content's parent, which also holds an action mode's bar. The window's background stays outside it.
    private fun coverableViews(activity: Activity): List<View> {
        val window = activity.window ?: return emptyList()
        val dialogWindows = (activity as? FragmentActivity)?.supportFragmentManager?.fragments.orEmpty()
            .mapNotNull { (it as? DialogFragment)?.dialog?.window }
        return (dialogWindows + otherWindows(activity) + window)
            .mapNotNull { it.findViewById<View>(android.R.id.content)?.parent as? View }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityDestroyed(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}

    override fun enable() {
        if (!isPasswordLocked()) return
        currentApp.unregisterActivityLifecycleCallbacks(this)
        currentApp.registerActivityLifecycleCallbacks(this)
    }

    override fun disable() {
        currentApp.unregisterActivityLifecycleCallbacks(this)
        uncoverAll()
    }

    override fun isPasswordLocked(): Boolean = preferenceStore.getPassword() != null

    override fun setPassword(password: String?): Boolean {
        lastCheckFailed = false
        if (password.isNullOrEmpty()) {
            val cleared = preferenceStore.clearPassword()
            if (cleared) {
                forgetKeyErrors()
                unlockPending = false
                hmacVerifier.deleteKey()
                disable()
            }
            return cleared
        }

        val encodedHmac = hmacVerifier.createVerifier(password) ?: return false
        if (!preferenceStore.setPasswordHmac(encodedHmac)) {
            return false
        }
        forgetKeyErrors()
        enable()
        return true
    }

    override fun isPasscodeKeyUnavailable(): Boolean {
        if (preferenceStore.getPassword() !is StoredPassword.HmacV1) return false
        return when (hmacVerifier.checkKey()) {
            PasscodeHmacVerifier.KeyState.USABLE -> {
                forgetKeyErrors()
                false
            }
            PasscodeHmacVerifier.KeyState.LOST -> true
            PasscodeHmacVerifier.KeyState.FAILING -> preferenceStore.getKeyErrorStarts() >= LASTING_KEY_ERROR_STARTS
        }
    }

    override fun didPasscodeCheckFail(): Boolean = lastCheckFailed

    override fun isFingerprintEnabled(): Boolean = preferenceStore.isFingerprintEnabled()

    override fun enableFingerprint(): Boolean = preferenceStore.setFingerprintEnabled(true)

    override fun disableFingerprint(): Boolean = preferenceStore.setFingerprintEnabled(false)

    override fun isUnlockPending(): Boolean = unlockPending

    override fun forcePasswordLock() {
        lostFocusTimeMillis = null
        unlockPending = true
    }

    override fun unlockWithBiometric() {
        lostFocusTimeMillis = clockMillis()
        unlockPending = false
    }

    /** Records that an unlock screen was shown, so nothing is unlocked until it is answered. */
    protected fun markUnlockPending() {
        unlockPending = true
    }

    override fun verifyPassword(password: String?): Boolean {
        lastCheckFailed = false
        if (password.isNullOrEmpty()) return false

        val stored = preferenceStore.getPassword() ?: return false
        var shouldUpgradeToHmac = false
        val matched = when (stored) {
            is StoredPassword.HmacV1 -> verifyHmac(password, stored.encoded)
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
        unlockPending = false
        return true
    }

    private fun verifyHmac(password: String, encodedVerifier: String): Boolean =
        when (hmacVerifier.checkPassword(password, encodedVerifier)) {
            PasscodeHmacVerifier.VerifyResult.MATCH -> {
                forgetKeyErrors()
                true
            }
            PasscodeHmacVerifier.VerifyResult.MISMATCH -> {
                forgetKeyErrors()
                false
            }
            PasscodeHmacVerifier.VerifyResult.CHECK_FAILED -> {
                lastCheckFailed = true
                countKeyError()
                false
            }
            PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE -> false
        }

    private fun countKeyError() {
        if (keyErrorCounted) return
        keyErrorCounted = true
        preferenceStore.setKeyErrorStarts(preferenceStore.getKeyErrorStarts() + 1)
    }

    private fun forgetKeyErrors() {
        keyErrorCounted = false
        if (preferenceStore.getKeyErrorStarts() != 0) preferenceStore.setKeyErrorStarts(0)
    }

    private fun shouldShowUnlockScreen(): Boolean {
        if (!isPasswordLocked()) {
            // Covers a passcode cleared by any route, so a stale prompt cannot lock a later passcode.
            unlockPending = false
            return false
        }
        // A one-time timeout applies to the next lock check only, including one that shows the unlock screen.
        val currentTimeoutSeconds = getTimeout()
        setOneTimeTimeout(DEFAULT_TIMEOUT_S)

        if (unlockPending) return true
        val lostFocus = lostFocusTimeMillis ?: return true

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
            storedPin.toByteArray(StandardCharsets.UTF_8),
            password.toByteArray(StandardCharsets.UTF_8),
        )
    }

    companion object {
        private const val LASTING_KEY_ERROR_STARTS = 3
        private val UNLOCK_CLASS_NAME: String = PasscodeUnlockActivity::class.java.name
        private const val OLD_PASSWORD_SALT = "sadasauidhsuyeuihdahdiauhs"
        // Read-only legacy constants from the 2014 PasscodeLock format, retained solely to
        // decrypt and migrate pre-2015 stored PINs to Keystore HMAC on first unlock.
        private const val LEGACY_DES_SECRET = "5-maggio-2002-Karel-Poborsky"
        private const val LEGACY_DES_TRANSFORMATION = "DES/ECB/PKCS5Padding"
        private const val LEGACY_PIN_LENGTH = 4

        /**
         * Reads the PIN out of a 2014-format value as Simplenote 2.40 did: decrypt it, or use it as it is when it
         * doesn't decrypt, then take the middle four characters, whatever surrounds them.
         */
        internal fun legacyDesPin(storedValue: String): String? {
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
