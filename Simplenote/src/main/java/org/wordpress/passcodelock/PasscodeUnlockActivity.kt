package org.wordpress.passcodelock

import android.content.Intent
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import com.automattic.simplenote.R

class PasscodeUnlockActivity : AbstractPasscodeKeyboardActivity() {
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
        if (getAppLock()?.verifyPassword(passLock) == true) {
            authenticationSucceeded()
        } else {
            authenticationFailed()
        }
    }
}
