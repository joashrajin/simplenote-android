package org.wordpress.passcodelock

import android.app.Application

/**
 * Base contract for AppLock implementations.
 *
 * Subclasses track activity lifecycle transitions and prompt for authentication when the app
 * returns from the background after the configured timeout, while respecting exempt activities
 * (such as the external share flow) and one-time extended timeouts.
 */
abstract class AbstractAppLock : Application.ActivityLifecycleCallbacks {
    private var lockTimeoutSeconds: Int = DEFAULT_TIMEOUT_S
    private var exemptActivities: Array<String>? = null

    open fun isExemptActivity(name: String?): Boolean {
        if (name == null) return false
        return getExemptActivities().any { it == name }
    }

    fun setExemptActivities(exemptActivities: Array<String>?) {
        this.exemptActivities = exemptActivities
    }

    fun getExemptActivities(): Array<String> {
        val current = exemptActivities
        if (current != null) return current
        return emptyArray<String>().also { exemptActivities = it }
    }

    fun setOneTimeTimeout(timeout: Int) {
        lockTimeoutSeconds = timeout
    }

    fun getTimeout(): Int = lockTimeoutSeconds

    /**
     * Whether biometric unlocking is enabled in app preferences. The device must also have a
     * supported biometric or device credential enrolled.
     */
    open fun isFingerprintEnabled(): Boolean = true

    open fun enableFingerprint(): Boolean = true

    open fun disableFingerprint(): Boolean = false

    /**
     * Marks the current session as unlocked after a successful platform biometric or device
     * credential check without passing a magic bypass string through [verifyPassword].
     */
    open fun unlockWithBiometric() {}

    /** Whether the stored passcode can never verify again because its device-bound key is gone. */
    open fun isPasscodeKeyLost(): Boolean = false

    /** Clears the passcode and its key after [isPasscodeKeyLost]. Returns whether the passcode is gone. */
    open fun clearPasscodeAfterKeyLoss(): Boolean = setPassword(null)

    abstract fun enable()
    abstract fun disable()
    abstract fun forcePasswordLock()
    abstract fun verifyPassword(password: String?): Boolean
    abstract fun isPasswordLocked(): Boolean
    abstract fun setPassword(password: String?): Boolean

    companion object {
        const val DEFAULT_TIMEOUT_S: Int = 2
        const val EXTENDED_TIMEOUT_S: Int = 60
    }
}
