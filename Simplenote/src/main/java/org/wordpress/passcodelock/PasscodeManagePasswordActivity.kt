package org.wordpress.passcodelock

import android.os.Bundle
import androidx.activity.viewModels
import com.automattic.simplenote.R

class PasscodeManagePasswordActivity : AbstractPasscodeKeyboardActivity() {
    private var type: Int = -1
    private val viewModel: PasscodeManagePasswordViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        type = intent.getIntExtra(KEY_TYPE, -1)
        if (savedInstanceState != null) {
            type = savedInstanceState.getInt(KEY_TYPE, type)
            // The intent's message can be for a step that is already done.
            if (type == PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK) {
                topMessage.setText(
                    if (viewModel.unverifiedPasscode == null) {
                        R.string.passcodelock_prompt_message
                    } else {
                        R.string.passcode_re_enter_passcode
                    }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TYPE, type)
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
        clearPinCodeField()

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
                val firstEntry = viewModel.unverifiedPasscode
                if (firstEntry == null) {
                    topMessage.setText(R.string.passcode_re_enter_passcode)
                    viewModel.unverifiedPasscode = passLock
                } else if (passLock == firstEntry) {
                    if (getAppLock()?.setPassword(passLock) == true) {
                        authenticationSucceeded()
                    } else {
                        viewModel.unverifiedPasscode = null
                        topMessage.setText(R.string.passcodelock_prompt_message)
                        authenticationFailed()
                    }
                } else {
                    viewModel.unverifiedPasscode = null
                    topMessage.setText(R.string.passcodelock_prompt_message)
                    authenticationFailed(R.string.passcode_mismatch)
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
