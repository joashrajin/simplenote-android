package org.wordpress.passcodelock

import android.os.Bundle
import androidx.activity.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.PasscodeStepProgress

class PasscodeManagePasswordActivity : AbstractPasscodeKeyboardActivity() {
    private var initialType: Int = -1
    private var type: Int = -1
    private val viewModel: PasscodeManagePasswordViewModel by viewModels()

    override val showCancelAction: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initialType = intent.getIntExtra(KEY_TYPE, -1)
        type = initialType
        if (savedInstanceState != null) {
            initialType = savedInstanceState.getInt(KEY_INITIAL_TYPE, initialType)
            type = savedInstanceState.getInt(KEY_TYPE, type)
            // The intent's message can be for a step that is already done.
            if (type == PasscodeSettingsController.ENABLE_PASSLOCK) {
                setPromptMessage(
                    if (viewModel.unverifiedPasscode == null) {
                        R.string.passcodelock_prompt_message
                    } else {
                        R.string.passcode_re_enter_passcode
                    },
                )
            }
        }
        updateStepProgress()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_INITIAL_TYPE, initialType)
        outState.putInt(KEY_TYPE, type)
    }

    override fun onCancelClicked() {
        setResult(RESULT_CANCELED)
        finish()
    }

    override fun onResume() {
        super.onResume()

        if (type == PasscodeSettingsController.DISABLE_PASSLOCK) {
            configureAndMaybePromptBiometric(R.string.passcode_biometric_disable_title) {
                if (getAppLock()?.setPassword(null) == true) {
                    authenticationSucceeded()
                } else {
                    authenticationFailed()
                }
            }
        }
    }

    override fun onPinLockInserted(passLock: String) {
        clearPinCodeField()

        when (type) {
            PasscodeSettingsController.DISABLE_PASSLOCK -> {
                val appLock = getAppLock()
                if (appLock?.verifyPassword(passLock) == true && appLock.setPassword(null)) {
                    authenticationSucceeded()
                } else {
                    authenticationFailed()
                }
            }
            PasscodeSettingsController.ENABLE_PASSLOCK -> {
                val firstEntry = viewModel.unverifiedPasscode
                if (firstEntry == null) {
                    viewModel.unverifiedPasscode = passLock
                    setPromptMessage(R.string.passcode_re_enter_passcode)
                    updateStepProgress()
                } else if (passLock == firstEntry) {
                    if (getAppLock()?.setPassword(passLock) == true) {
                        authenticationSucceeded()
                    } else {
                        viewModel.unverifiedPasscode = null
                        setPromptMessage(R.string.passcodelock_prompt_message)
                        updateStepProgress()
                        authenticationFailed()
                    }
                } else {
                    viewModel.unverifiedPasscode = null
                    setPromptMessage(R.string.passcodelock_prompt_message)
                    updateStepProgress()
                    authenticationFailed(R.string.passcode_mismatch)
                }
            }
            PasscodeSettingsController.CHANGE_PASSWORD -> {
                if (getAppLock()?.verifyPassword(passLock) == true) {
                    setPromptMessage(R.string.passcodelock_prompt_message)
                    type = PasscodeSettingsController.ENABLE_PASSLOCK
                    updateStepProgress()
                } else {
                    authenticationFailed()
                }
            }
        }
    }

    private fun updateStepProgress() {
        stepProgress = when (initialType) {
            PasscodeSettingsController.ENABLE_PASSLOCK -> PasscodeStepProgress(
                currentStep = if (viewModel.unverifiedPasscode == null) 1 else 2,
                totalSteps = 2,
            )
            PasscodeSettingsController.CHANGE_PASSWORD -> {
                val currentStep = when {
                    type == PasscodeSettingsController.CHANGE_PASSWORD -> 1
                    viewModel.unverifiedPasscode == null -> 2
                    else -> 3
                }
                PasscodeStepProgress(currentStep = currentStep, totalSteps = 3)
            }
            else -> null
        }
    }

    companion object {
        const val KEY_TYPE = "type"
        private const val KEY_INITIAL_TYPE = "initial_type"
    }
}
