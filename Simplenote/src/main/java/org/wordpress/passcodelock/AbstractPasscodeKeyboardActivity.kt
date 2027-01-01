package org.wordpress.passcodelock

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.automattic.simplenote.R
import com.automattic.simplenote.ThemedAppCompatActivity
import com.automattic.simplenote.compose.PasscodeScreen
import com.automattic.simplenote.compose.PasscodeStepProgress
import com.automattic.simplenote.compose.PasscodeUiState
import com.automattic.simplenote.compose.SimplenoteTheme

abstract class AbstractPasscodeKeyboardActivity : ThemedAppCompatActivity() {
    private val keypadState: PasscodeKeypadViewModel by viewModels()
    protected var promptMessage by mutableStateOf("")
    private var shakeTrigger by mutableIntStateOf(0)
    private var showBiometricButton by mutableStateOf(false)
    protected var showLogOutToReset by mutableStateOf(false)
    protected var stepProgress by mutableStateOf<PasscodeStepProgress?>(null)

    private var biometricClickAction: (() -> Unit)? = null

    /** Whether the user closed the last fingerprint prompt. */
    protected val isPromptClosedByUser: Boolean
        get() = keypadState.isPromptClosedByUser

    protected open val showCancelAction: Boolean = false

    private val biometricGateway: PasscodeBiometricGateway
        get() = biometricGatewayOverride ?: DefaultPasscodeBiometricGateway

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        promptMessage = intent.getStringExtra(KEY_MESSAGE) ?: getString(R.string.passcodelock_prompt_message)

        setContent {
            SimplenoteTheme {
                PasscodeScreen(
                    state = PasscodeUiState(
                        promptMessage = promptMessage,
                        enteredLength = keypadState.enteredPin.length,
                        pinLength = PIN_LENGTH,
                        errorMessage = keypadState.errorMessageRes?.let { stringResource(it) },
                        shakeTrigger = shakeTrigger,
                        showCancel = showCancelAction,
                        stepProgress = stepProgress,
                        showBiometricButton = showBiometricButton,
                        showLogOutToReset = showLogOutToReset,
                    ),
                    onDigitClick = ::onDigitEntered,
                    onEraseClick = ::onEraseClicked,
                    onBiometricClick = { biometricClickAction?.invoke() },
                    onCancelClick = ::onCancelClicked,
                    onLogOutToResetClick = ::onLogOutToResetClicked,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The base class clears the flag when there is no passcode yet, which is when a first one is typed.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            keypadState.hasAutoPromptedBiometric = false
            keypadState.isPromptOpen = false
        }
    }

    protected open fun onCancelClicked() {}

    protected open fun onLogOutToResetClicked() {}

    protected fun getAppLock(): AbstractAppLock? = AppLockManager.getInstance().getAppLock()

    protected fun isBiometricSupportedAndEnabled(): Boolean {
        val appLock = getAppLock() ?: return false
        return appLock.isFingerprintEnabled() && biometricGateway.canAuthenticate(this)
    }

    protected fun configureAndMaybePromptBiometric(
        @StringRes promptTitleRes: Int,
        promptByItself: Boolean = true,
        onBiometricSucceeded: () -> Unit,
    ) {
        if (!isBiometricSupportedAndEnabled()) {
            showBiometricButton = false
            biometricClickAction = null
            return
        }

        showBiometricButton = true
        biometricClickAction = {
            launchBiometricPrompt(promptTitleRes, onBiometricSucceeded)
        }

        // Asking again for a prompt that is still open hands its result to this activity instead of a destroyed one.
        if (keypadState.isPromptOpen || (promptByItself && !keypadState.hasAutoPromptedBiometric)) {
            keypadState.hasAutoPromptedBiometric = true
            launchBiometricPrompt(promptTitleRes, onBiometricSucceeded)
        }
    }

    private fun launchBiometricPrompt(
        @StringRes promptTitleRes: Int,
        onBiometricSucceeded: () -> Unit,
    ) {
        keypadState.isPromptClosedByUser = false
        keypadState.isPromptOpen = true
        val promptInfo = PasscodeBiometricConfig.buildPromptInfo(
            title = getString(promptTitleRes),
            negativeButtonText = getString(R.string.passcode_use_pin),
        )
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                keypadState.isPromptOpen = false
                onBiometricSucceeded()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                // Keep the PIN keypad available on cancel, negative button ("Use PIN"), or lockout.
                keypadState.isPromptOpen = false
                keypadState.isPromptClosedByUser = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                // BiometricPrompt displays its own sensor feedback and allows retry or fallback.
            }
        }
        biometricGateway.authenticate(this, promptInfo, callback)
    }

    private fun onDigitEntered(digit: String) {
        if (keypadState.enteredPin.length >= PIN_LENGTH) return
        clearErrorMessage()
        keypadState.enteredPin += digit
        announcePinProgress()
        if (keypadState.enteredPin.length >= PIN_LENGTH) {
            onPinLockInserted(keypadState.enteredPin)
        }
    }

    private fun onEraseClicked() {
        clearErrorMessage()
        if (keypadState.enteredPin.isNotEmpty()) {
            keypadState.enteredPin = keypadState.enteredPin.dropLast(1)
            announcePinProgress()
        }
    }

    protected fun clearPinCodeField(announce: Boolean = false) {
        keypadState.enteredPin = ""
        if (announce) {
            announcePinProgress()
        }
    }

    protected fun clearErrorMessage() {
        keypadState.errorMessageRes = null
    }

    protected fun setPromptMessage(@StringRes messageRes: Int) {
        promptMessage = getString(messageRes)
    }

    @Suppress("DEPRECATION")
    private fun announcePinProgress() {
        val description = getString(R.string.passcode_pin_progress, keypadState.enteredPin.length, PIN_LENGTH)
        val contentView = findViewById<View>(android.R.id.content) ?: window.decorView
        contentView.announceForAccessibility(description)
    }

    protected fun authenticationSucceeded() {
        setResult(RESULT_OK)
        finish()
    }

    protected fun authenticationFailed(@StringRes errorMessageRes: Int? = null) {
        runOnUiThread {
            shakeTrigger++
            showPasswordError(errorMessageRes)
            clearPinCodeField()
        }
    }

    protected open fun showPasswordError(@StringRes errorMessageRes: Int? = null) {
        keypadState.errorMessageRes = errorMessageRes ?: if (getAppLock()?.didPasscodeCheckFail() == true) {
            R.string.passcode_check_failed
        } else {
            R.string.passcode_wrong_passcode
        }
    }

    protected abstract fun onPinLockInserted(passLock: String)

    companion object {
        const val KEY_MESSAGE = "message"
        internal const val PIN_LENGTH = 4

        @VisibleForTesting
        internal var biometricGatewayOverride: PasscodeBiometricGateway? = null
    }
}
