package org.wordpress.passcodelock

import android.os.Bundle
import com.automattic.simplenote.R

class PasscodeManagePasswordActivity : AbstractPasscodeKeyboardActivity() {
    private var type: Int = -1
    private var unverifiedPasscode: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            type = savedInstanceState.getInt(KEY_TYPE, intent.getIntExtra(KEY_TYPE, -1))
            unverifiedPasscode = savedInstanceState.getString(STATE_UNVERIFIED_PASSCODE)
            savedInstanceState.getCharSequence(STATE_PROMPT_TEXT)?.let { prompt ->
                topMessage.text = prompt
            }
        } else {
            type = intent.getIntExtra(KEY_TYPE, -1)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TYPE, type)
        outState.putString(STATE_UNVERIFIED_PASSCODE, unverifiedPasscode)
        outState.putCharSequence(STATE_PROMPT_TEXT, topMessage.text)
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
        private const val STATE_UNVERIFIED_PASSCODE = "unverified_passcode"
        private const val STATE_PROMPT_TEXT = "prompt_text"
    }
}
