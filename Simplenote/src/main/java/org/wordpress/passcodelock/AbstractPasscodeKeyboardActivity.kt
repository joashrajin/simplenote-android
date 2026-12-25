package org.wordpress.passcodelock

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatDelegate
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.os.ConfigurationCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.R

abstract class AbstractPasscodeKeyboardActivity : FragmentActivity() {
    protected lateinit var pinCodeField: EditText
    protected lateinit var topMessage: TextView
    private var hasAutoPromptedBiometric: Boolean = false

    /** Whether the user closed the last fingerprint prompt. */
    protected var isPromptClosedByUser = false
        private set

    private val biometricGateway: PasscodeBiometricGateway
        get() = biometricGatewayOverride ?: DefaultPasscodeBiometricGateway

    /**
     * Edge-to-edge is enforced from Android 16 (targetSdk 36) with no opt-out. These are fullscreen
     * passcode screens without a toolbar, so the system bar insets are added on top of the layout's
     * own padding to keep the prompt and the keypad clear of the status and navigation bars.
     */
    private fun setUpEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val root = findViewById<View>(R.id.passcode_root)

        val isLightBackground = ColorUtils.calculateLuminance(
            ContextCompat.getColor(this, R.color.passcodelock_background),
        ) > 0.5
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLightBackground
        controller.isAppearanceLightNavigationBars = isLightBackground

        val left = root.paddingLeft
        val top = root.paddingTop
        val right = root.paddingRight
        val bottom = root.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
            windowInsets
        }
    }

    /**
     * Below Android 13 the app language set through AppCompatDelegate only reaches AppCompat
     * activities; similarly, AppCompatDelegate's night mode override only applies automatically to
     * AppCompatActivity subclasses. These screens extend FragmentActivity (to host BiometricPrompt
     * without AppCompat's view inflation changing the keypad buttons), so both overrides are
     * applied here.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val nightModeOverride = when (AppCompatDelegate.getDefaultNightMode()) {
            AppCompatDelegate.MODE_NIGHT_YES -> Configuration.UI_MODE_NIGHT_YES
            AppCompatDelegate.MODE_NIGHT_NO -> Configuration.UI_MODE_NIGHT_NO
            else -> null
        }
        val appLocales = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            AppCompatDelegate.getApplicationLocales()
        } else {
            null
        }
        val hasLocaleOverride = appLocales != null && !appLocales.isEmpty
        if (nightModeOverride != null || hasLocaleOverride) {
            val override = Configuration()
            override.fontScale = 0f
            if (nightModeOverride != null) {
                override.uiMode = nightModeOverride
            }
            if (hasLocaleOverride) {
                ConfigurationCompat.setLocales(override, appLocales)
            }
            applyOverrideConfiguration(override)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!resources.getBoolean(R.bool.allow_rotation)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        setContentView(R.layout.app_passcode_keyboard)
        setUpEdgeToEdge()

        topMessage = findViewById(R.id.passcodelock_prompt)
        intent.getStringExtra(KEY_MESSAGE)?.let { message ->
            topMessage.text = message
        }

        pinCodeField = findViewById(R.id.pin_field)
        pinCodeField.showSoftInputOnFocus = false
        ViewCompat.setScreenReaderFocusable(pinCodeField, true)
        updatePinProgressAccessibility(announce = false)

        val digitButtons = listOf(
            R.id.button0 to "0",
            R.id.button1 to "1",
            R.id.button2 to "2",
            R.id.button3 to "3",
            R.id.button4 to "4",
            R.id.button5 to "5",
            R.id.button6 to "6",
            R.id.button7 to "7",
            R.id.button8 to "8",
            R.id.button9 to "9",
        )
        digitButtons.forEach { (id, digit) ->
            findViewById<View>(id).setOnClickListener { button ->
                if (button.isHapticFeedbackEnabled) {
                    button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                pinCodeField.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                pinCodeField.append(digit)
                pinCodeField.setSelection(pinCodeField.length())
                updatePinProgressAccessibility(announce = true)
                if (pinCodeField.length() >= PIN_LENGTH) {
                    onPinLockInserted()
                }
            }
        }

        findViewById<View>(R.id.button_erase).setOnClickListener { button ->
            if (button.isHapticFeedbackEnabled) {
                button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            val currentText = pinCodeField.text.toString()
            if (currentText.isNotEmpty()) {
                pinCodeField.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                pinCodeField.setText(currentText.substring(0, currentText.length - 1))
                pinCodeField.setSelection(pinCodeField.length())
                updatePinProgressAccessibility(announce = true)
            }
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        updatePinProgressAccessibility(announce = false)
    }

    override fun onStop() {
        super.onStop()
        hasAutoPromptedBiometric = false
    }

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
        val biometricButton = findViewById<View>(R.id.image_fingerprint)
        if (!isBiometricSupportedAndEnabled()) {
            biometricButton.visibility = View.INVISIBLE
            biometricButton.isClickable = false
            biometricButton.isFocusable = false
            biometricButton.setOnClickListener(null)
            return
        }

        biometricButton.visibility = View.VISIBLE
        biometricButton.isClickable = true
        biometricButton.isFocusable = true
        biometricButton.setOnClickListener {
            launchBiometricPrompt(promptTitleRes, onBiometricSucceeded)
        }

        if (promptByItself && !hasAutoPromptedBiometric) {
            hasAutoPromptedBiometric = true
            launchBiometricPrompt(promptTitleRes, onBiometricSucceeded)
        }
    }

    private fun launchBiometricPrompt(
        @StringRes promptTitleRes: Int,
        onBiometricSucceeded: () -> Unit,
    ) {
        isPromptClosedByUser = false
        val promptInfo = PasscodeBiometricConfig.buildPromptInfo(
            title = getString(promptTitleRes),
            negativeButtonText = getString(R.string.passcode_use_pin),
        )
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onBiometricSucceeded()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                // Keep the PIN keypad available on cancel, negative button ("Use PIN"), or lockout.
                isPromptClosedByUser = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                // BiometricPrompt displays its own sensor feedback and allows retry or fallback.
            }
        }
        biometricGateway.authenticate(this, promptInfo, callback)
    }

    protected fun clearPinCodeField(announce: Boolean = false) {
        pinCodeField.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        pinCodeField.setText("")
        updatePinProgressAccessibility(announce = announce)
    }

    protected fun updatePinProgressAccessibility(announce: Boolean) {
        val description = getString(R.string.passcode_pin_progress, pinCodeField.length(), PIN_LENGTH)
        pinCodeField.accessibilityLiveRegion = if (announce) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        pinCodeField.contentDescription = description
    }

    protected fun authenticationSucceeded() {
        setResult(RESULT_OK)
        finish()
    }

    protected fun authenticationFailed(@StringRes errorMessageRes: Int? = null) {
        runOnUiThread {
            val shake = AnimationUtils.loadAnimation(this, R.anim.shake)
            findViewById<View>(R.id.AppUnlockLinearLayout1).startAnimation(shake)
            showPasswordError(errorMessageRes)
            clearPinCodeField()
        }
    }

    protected open fun showPasswordError(@StringRes errorMessageRes: Int? = null) {
        val messageRes = errorMessageRes ?: if (getAppLock()?.didPasscodeCheckFail() == true) {
            R.string.passcode_check_failed
        } else {
            R.string.passcode_wrong_passcode
        }
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    protected abstract fun onPinLockInserted()

    companion object {
        const val KEY_MESSAGE = "message"
        private const val PIN_LENGTH = 4

        @VisibleForTesting
        internal var biometricGatewayOverride: PasscodeBiometricGateway? = null
    }
}
