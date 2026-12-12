package org.wordpress.passcodelock

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R

class PasscodeUnlockActivity : AbstractPasscodeKeyboardActivity() {
    private val keyLossRecovery = keyLossRecoveryOverride ?: PasscodeKeyLossRecovery()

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
    }

    override fun onResume() {
        super.onResume()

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
        val appLock = getAppLock()
        when {
            appLock?.verifyPassword(passLock) == true -> authenticationSucceeded()
            keyLossRecovery.recoverIfKeyLost(this, appLock) -> goToSignIn()
            else -> authenticationFailed()
        }
    }

    private fun goToSignIn() {
        Toast.makeText(applicationContext, R.string.passcode_key_lost_signed_out, Toast.LENGTH_LONG).show()
        // NotesActivity routes a signed-out user to sign-in, as it does when a token is revoked.
        val intent = Intent(this, NotesActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(intent)
        finish()
    }

    companion object {
        @VisibleForTesting
        internal var keyLossRecoveryOverride: PasscodeKeyLossRecovery? = null
    }
}
