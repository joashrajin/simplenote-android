package org.wordpress.passcodelock

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.automattic.simplenote.R

/**
 * The passcode and fingerprint settings logic, free of Preference types so that both
 * [PasscodePreferenceFragmentCompat] and a Compose settings screen can drive it.
 *
 * The app lock and the biometric gateway are read on every call, never cached: the app lock can be
 * installed after the screen is created, and tests swap the gateway through
 * [AbstractPasscodeKeyboardActivity.biometricGatewayOverride].
 */
internal class PasscodeSettingsController(
    private val appLock: () -> AbstractAppLock? = { AppLockManager.getInstance().getAppLock() },
    private val biometricGateway: () -> PasscodeBiometricGateway = {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride ?: DefaultPasscodeBiometricGateway
    },
) {
    sealed interface FingerprintRow {
        /** Hide the row; leave its other attributes as they were. */
        data object Hidden : FingerprintRow

        data class Available(val isChecked: Boolean) : FingerprintRow

        /** Visible, disabled, unchecked, with the "none enrolled" summary. */
        data object NoneEnrolled : FingerprintRow
    }

    data class State(
        val isPasscodeEnabled: Boolean,
        val fingerprint: FingerprintRow,
    ) {
        val toggleTitleRes: Int
            get() = PasscodeSettingsController.toggleTitleRes(isPasscodeEnabled)

        val isChangePasscodeEnabled: Boolean
            get() = isPasscodeEnabled
    }

    /** Null when there is no app lock: callers leave the rows as they are. */
    fun isPasscodeEnabled(): Boolean? = appLock()?.isPasswordLocked()

    /** Null when there is no app lock: callers leave the row as it is. */
    fun fingerprintRow(context: Context): FingerprintRow? {
        val lock = appLock() ?: return null
        if (!lock.isPasswordLocked()) {
            return FingerprintRow.Hidden
        }
        return when (biometricGateway().availability(context)) {
            PasscodeBiometricAvailability.AVAILABLE -> FingerprintRow.Available(lock.isFingerprintEnabled())
            PasscodeBiometricAvailability.NONE_ENROLLED -> FingerprintRow.NoneEnrolled
            PasscodeBiometricAvailability.UNAVAILABLE -> FingerprintRow.Hidden
        }
    }

    /** Null when there is no app lock: callers leave the rows as they are. */
    fun state(context: Context): State? {
        val enabled = isPasscodeEnabled() ?: return null
        val fingerprint = fingerprintRow(context) ?: return null
        return State(enabled, fingerprint)
    }

    /** Null when there is no app lock: the click is not handled. */
    fun togglePasscodeIntent(context: Context): Intent? {
        val lock = appLock() ?: return null
        val type = if (lock.isPasswordLocked()) DISABLE_PASSLOCK else ENABLE_PASSLOCK
        return Intent(context, PasscodeManagePasswordActivity::class.java).apply {
            putExtra(PasscodeManagePasswordActivity.KEY_TYPE, type)
        }
    }

    fun changePasscodeIntent(context: Context): Intent =
        Intent(context, PasscodeManagePasswordActivity::class.java).apply {
            putExtra(PasscodeManagePasswordActivity.KEY_TYPE, CHANGE_PASSWORD)
            putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                context.getString(R.string.passcode_enter_old_passcode),
            )
        }

    /**
     * Returns whether the switch may take the new value. A false return vetoes the change, so the
     * switch keeps its old state.
     */
    fun onFingerprintSwitchChanged(enabled: Boolean): Boolean {
        val lock = appLock() ?: return false
        return if (enabled) lock.enableFingerprint() else lock.disableFingerprint()
    }

    /** Only a successful manage-passcode result changes the lock, so only that needs a refresh. */
    fun shouldRefreshAfterManagePasscode(resultCode: Int): Boolean = resultCode == Activity.RESULT_OK

    companion object {
        const val ENABLE_PASSLOCK = 0
        const val DISABLE_PASSLOCK = 1
        const val CHANGE_PASSWORD = 2

        fun toggleTitleRes(isPasscodeEnabled: Boolean): Int =
            if (isPasscodeEnabled) R.string.passcode_turn_off else R.string.passcode_turn_on
    }
}
