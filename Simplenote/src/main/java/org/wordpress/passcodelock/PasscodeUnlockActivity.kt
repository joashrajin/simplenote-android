package org.wordpress.passcodelock

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.automattic.simplenote.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PasscodeUnlockActivity : AbstractPasscodeKeyboardActivity() {
    private var isShowingKeyRecovery = false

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
        configureAndMaybePromptBiometric(R.string.passcode_biometric_unlock_title) {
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
            authenticationSucceeded()
        } else {
            updateKeyRecovery()
            authenticationFailed()
        }
    }

    override fun showPasswordError() {
        if (isShowingKeyRecovery) {
            Toast.makeText(this, R.string.passcode_key_unavailable_message, Toast.LENGTH_LONG).show()
        } else {
            super.showPasswordError()
        }
    }

    /**
     * When the stored passcode can no longer be checked (its Keystore key is gone), no PIN can
     * ever match. The lock stays on; the only way out offered is logging out, which clears it.
     */
    private fun updateKeyRecovery() {
        val appLock = getAppLock()
        val showRecovery = appLock != null &&
            appLock.canSignOutToResetPasscode() &&
            appLock.isPasscodeKeyUnavailable()
        if (showRecovery == isShowingKeyRecovery) return

        isShowingKeyRecovery = showRecovery
        findViewById<View>(R.id.passcode_log_out_to_reset).visibility =
            if (showRecovery) View.VISIBLE else View.GONE
        topMessage.setText(
            if (showRecovery) R.string.passcode_key_unavailable_message else R.string.passcodelock_prompt_message,
        )
    }

    private fun confirmLogOutToResetPasscode() {
        MaterialAlertDialogBuilder(this)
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
}
