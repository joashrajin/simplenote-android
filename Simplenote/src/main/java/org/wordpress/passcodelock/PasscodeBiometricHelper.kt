package org.wordpress.passcodelock

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

internal object PasscodeBiometricConfig {
    fun allowedAuthenticators(sdkInt: Int = Build.VERSION.SDK_INT): Int =
        if (sdkInt >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }

    fun buildPromptInfo(
        title: CharSequence,
        negativeButtonText: CharSequence,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): BiometricPrompt.PromptInfo {
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(allowedAuthenticators(sdkInt))
        if (sdkInt < Build.VERSION_CODES.R) {
            builder.setNegativeButtonText(negativeButtonText)
        }
        return builder.build()
    }
}

internal interface PasscodeBiometricGateway {
    fun canAuthenticate(context: Context): Boolean

    fun authenticate(
        activity: FragmentActivity,
        promptInfo: BiometricPrompt.PromptInfo,
        callback: BiometricPrompt.AuthenticationCallback,
    )
}

internal object DefaultPasscodeBiometricGateway : PasscodeBiometricGateway {
    override fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(PasscodeBiometricConfig.allowedAuthenticators()) ==
            BiometricManager.BIOMETRIC_SUCCESS

    override fun authenticate(
        activity: FragmentActivity,
        promptInfo: BiometricPrompt.PromptInfo,
        callback: BiometricPrompt.AuthenticationCallback,
    ) {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        prompt.authenticate(promptInfo)
    }
}
