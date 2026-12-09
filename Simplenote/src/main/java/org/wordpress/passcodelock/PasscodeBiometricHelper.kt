package org.wordpress.passcodelock

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

internal enum class PasscodeBiometricAvailability {
    AVAILABLE,
    NONE_ENROLLED,
    UNAVAILABLE,
}

internal object PasscodeBiometricConfig {
    fun allowedAuthenticators(): Int = BiometricManager.Authenticators.BIOMETRIC_STRONG

    fun buildPromptInfo(
        title: CharSequence,
        negativeButtonText: CharSequence,
    ): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(allowedAuthenticators())
            .setNegativeButtonText(negativeButtonText)
            .build()
}

internal interface PasscodeBiometricGateway {
    fun availability(context: Context): PasscodeBiometricAvailability

    fun canAuthenticate(context: Context): Boolean

    fun authenticate(
        activity: FragmentActivity,
        promptInfo: BiometricPrompt.PromptInfo,
        callback: BiometricPrompt.AuthenticationCallback,
    )
}

internal object DefaultPasscodeBiometricGateway : PasscodeBiometricGateway {
    override fun availability(context: Context): PasscodeBiometricAvailability =
        when (BiometricManager.from(context).canAuthenticate(PasscodeBiometricConfig.allowedAuthenticators())) {
            BiometricManager.BIOMETRIC_SUCCESS -> PasscodeBiometricAvailability.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> PasscodeBiometricAvailability.NONE_ENROLLED
            else -> PasscodeBiometricAvailability.UNAVAILABLE
        }

    override fun canAuthenticate(context: Context): Boolean =
        availability(context) == PasscodeBiometricAvailability.AVAILABLE

    override fun authenticate(
        activity: FragmentActivity,
        promptInfo: BiometricPrompt.PromptInfo,
        callback: BiometricPrompt.AuthenticationCallback,
    ) {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        prompt.authenticate(promptInfo)
    }
}
