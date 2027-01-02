package org.wordpress.passcodelock

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import com.automattic.simplenote.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PasscodeUnlockActivity : AbstractPasscodeKeyboardActivity() {
    private var keyRecovery = KeyRecovery.NONE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    lockAndGoHome()
                }
            },
        )

        findViewById<View>(R.id.passcode_log_out_to_reset).setOnClickListener {
            confirmLogOutToResetPasscode()
        }
    }

    override fun onResume() {
        super.onResume()

        updateKeyRecovery()
        val preferences = PasscodePreferenceStore.from(this)
        configureAndMaybePromptBiometric(
            R.string.passcode_biometric_unlock_title,
            // Once the PIN was chosen, the prompt waits for the fingerprint button, unless no PIN can match any more.
            promptByItself = !preferences.isPinChosen() || keyRecovery == KeyRecovery.USE_BIOMETRIC,
        ) {
            preferences.setPinChosen(false)
            getAppLock()?.unlockWithBiometric()
            authenticationSucceeded()
        }
    }

    private fun lockAndGoHome() {
        getAppLock()?.forcePasswordLock()
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        startActivity(intent)
        finish()
    }

    override fun onPinLockInserted() {
        val passLock = pinCodeField.text.toString()
        if (getAppLock()?.verifyPassword(passLock) == true) {
            // Without a closed prompt the PIN may have been the only way in, which says nothing about a choice.
            if (isPromptClosedByUser) {
                PasscodePreferenceStore.from(this).setPinChosen(true)
            }
            authenticationSucceeded()
        } else {
            updateKeyRecovery()
            authenticationFailed()
        }
    }

    override fun showPasswordError(@StringRes errorMessageRes: Int?) {
        val message = errorMessageRes ?: keyRecovery.messageRes
        if (message != null) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } else {
            super.showPasswordError(null)
        }
    }

    /**
     * When the stored passcode can no longer be checked (its Keystore key is gone), no PIN can
     * ever match. The lock stays on. Fingerprint unlock doesn't use that key, so when it's available
     * the user is pointed to it (and then Settings, where logging out offers an export) instead of
     * being offered a log out here that deletes unsynced notes.
     */
    private fun updateKeyRecovery() {
        val appLock = getAppLock()
        val recovery = when {
            appLock == null || !appLock.canSignOutToResetPasscode() || !appLock.isPasscodeKeyUnavailable() ->
                KeyRecovery.NONE
            isBiometricSupportedAndEnabled() -> KeyRecovery.USE_BIOMETRIC
            else -> KeyRecovery.LOG_OUT
        }
        if (recovery == keyRecovery) return

        keyRecovery = recovery
        findViewById<View>(R.id.passcode_log_out_to_reset).visibility =
            if (recovery == KeyRecovery.LOG_OUT) View.VISIBLE else View.GONE
        topMessage.setText(recovery.messageRes ?: R.string.passcodelock_prompt_message)
    }

    private fun confirmLogOutToResetPasscode() {
        MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_Simplestyle_Passcode_Dialog_Destructive)
            .setTitle(R.string.passcode_log_out_to_reset)
            .setMessage(R.string.passcode_log_out_to_reset_message)
            .setPositiveButton(R.string.log_out) { _, _ -> logOutToResetPasscode() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun logOutToResetPasscode() {
        val appLock = getAppLock() ?: return
        if (!appLock.canSignOutToResetPasscode()) return
        appLock.signOutToResetPasscode(this)
        finish()
    }

    private enum class KeyRecovery(@StringRes val messageRes: Int?) {
        NONE(null),
        USE_BIOMETRIC(R.string.passcode_key_unavailable_biometric_message),
        LOG_OUT(R.string.passcode_key_unavailable_message),
    }
}
