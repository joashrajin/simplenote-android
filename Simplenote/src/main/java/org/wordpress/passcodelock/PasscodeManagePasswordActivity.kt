package org.wordpress.passcodelock

import android.os.Bundle
import com.automattic.simplenote.R

class PasscodeManagePasswordActivity : AbstractPasscodeKeyboardActivity() {
    private var type: Int = -1
    private var unverifiedPasscode: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        type = intent.getIntExtra(KEY_TYPE, -1)
    }

    override fun onResume() {
        super.onResume()

        if (type == PasscodePreferenceFragmentCompat.DISABLE_PASSLOCK) {
            configureAndMaybePromptBiometric(R.string.passcode_biometric_disable_title) {
                if (getAppLock()?.setPassword(null) == true) {
                    authenticationSucceeded()
                } else {
                    authenticationFailed()
                }
            }
        }
    }

    override fun onPinLockInserted() {
        val passLock = pinCodeField.text.toString()
        pinCodeField.setText("")

        when (type) {
            PasscodePreferenceFragmentCompat.DISABLE_PASSLOCK -> {
                val appLock = getAppLock()
                if (appLock?.verifyPassword(passLock) == true && appLock.setPassword(null)) {
                    authenticationSucceeded()
                } else {
                    authenticationFailed()
                }
            }
            PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK -> {
                val firstEntry = unverifiedPasscode
                if (firstEntry == null) {
                    topMessage.setText(R.string.passcode_re_enter_passcode)
                    unverifiedPasscode = passLock
                } else if (passLock == firstEntry) {
                    if (getAppLock()?.setPassword(passLock) == true) {
                        authenticationSucceeded()
                    } else {
                        unverifiedPasscode = null
                        topMessage.setText(R.string.passcodelock_prompt_message)
                        authenticationFailed()
                    }
                } else {
                    unverifiedPasscode = null
                    topMessage.setText(R.string.passcodelock_prompt_message)
                    authenticationFailed()
                }
            }
            PasscodePreferenceFragmentCompat.CHANGE_PASSWORD -> {
                if (getAppLock()?.verifyPassword(passLock) == true) {
                    topMessage.setText(R.string.passcodelock_prompt_message)
                    type = PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK
                } else {
                    authenticationFailed()
                }
            }
        }
    }

    companion object {
        const val KEY_TYPE = "type"
    }
}
