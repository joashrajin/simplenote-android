package org.wordpress.passcodelock

import android.app.Activity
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

    /**
     * True when a passcode is set but can no longer be checked on this device, for example because
     * its Android Keystore key was lost. Every PIN is then rejected; the lock stays on.
     */
    open fun isPasscodeKeyUnavailable(): Boolean = false

    /** Whether the app can sign the user out to reset a passcode that can no longer be checked. */
    open fun canSignOutToResetPasscode(): Boolean = false

    /**
     * Signs the user out, which also clears the passcode. Only called after the user confirms, and
     * only when [canSignOutToResetPasscode] is true.
     */
    open fun signOutToResetPasscode(activity: Activity) {}

    /**
     * True when an unlock prompt is currently pending (or lock was forced) and has not yet been
     * satisfied by a PIN or biometric unlock.
     */
    open fun isUnlockPending(): Boolean = false

    /**
     * True when the app is currently locked and the next non-exempt resume will require unlock.
     */
    open fun isUnlockRequired(): Boolean = isPasswordLocked()

    /**
     * Monotonically increasing count of [forcePasswordLock] calls, allowing callers to detect when
     * an unlock screen was canceled (e.g. via Back) instead of completed.
     */
    open fun getForcedLockCount(): Int = 0

    abstract fun enable()
    abstract fun disable()
    abstract fun forcePasswordLock()
    abstract fun verifyPassword(password: String?): Boolean
    abstract fun isPasswordLocked(): Boolean
    abstract fun setPassword(password: String?): Boolean

    companion object {
        const val DEFAULT_TIMEOUT_S: Int = 2
    }
}
