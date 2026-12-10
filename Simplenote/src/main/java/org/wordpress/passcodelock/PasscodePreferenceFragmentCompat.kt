package org.wordpress.passcodelock

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.automattic.simplenote.R

class PasscodePreferenceFragmentCompat :
    PreferenceFragmentCompat(),
    Preference.OnPreferenceClickListener {

    private var togglePasscodePreference: Preference? = null
    private var changePasscodePreference: Preference? = null
    private var fingerprintPreference: SwitchPreferenceCompat? = null

    private val biometricGateway: PasscodeBiometricGateway
        get() = AbstractPasscodeKeyboardActivity.biometricGatewayOverride ?: DefaultPasscodeBiometricGateway

    private val managePasscodeLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                refreshPreferenceState()
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val args = arguments
        if (args != null && args.getBoolean(KEY_SHOULD_INFLATE, true)) {
            addPreferencesFromResource(R.xml.passcode_preferences)
            togglePasscodePreference = findPreference(getString(R.string.pref_key_passcode_toggle))
            changePasscodePreference = findPreference(getString(R.string.pref_key_change_passcode))
            fingerprintPreference = findPreference(getString(R.string.pref_key_fingerprint_unlock))
        }
        refreshPreferenceState()
    }

    override fun onResume() {
        super.onResume()
        refreshPreferenceState()
    }

    override fun onPreferenceClick(preference: Preference): Boolean {
        if (!isAdded || activity == null) {
            return false
        }

        return when (preference.key.orEmpty()) {
            getString(R.string.pref_key_passcode_toggle) -> handlePasscodeToggleClick()
            getString(R.string.pref_key_change_passcode) -> handleChangePasscodeClick()
            else -> false
        }
    }

    /**
     * When the preferences are nested in a parent screen's XML layout, the inflated preferences
     * are wired in here.
     */
    fun setPreferences(
        togglePreference: Preference,
        changePreference: Preference,
        fingerprintPreference: SwitchPreferenceCompat?,
    ) {
        togglePasscodePreference = togglePreference
        changePasscodePreference = changePreference
        this.fingerprintPreference = fingerprintPreference
        refreshPreferenceState()
    }

    private fun handlePasscodeToggleClick(): Boolean {
        val hostActivity = activity ?: return false
        val appLock = AppLockManager.getInstance().getAppLock() ?: return false

        val type = if (appLock.isPasswordLocked()) DISABLE_PASSLOCK else ENABLE_PASSLOCK
        val intent = Intent(hostActivity, PasscodeManagePasswordActivity::class.java).apply {
            putExtra(PasscodeManagePasswordActivity.KEY_TYPE, type)
        }
        managePasscodeLauncher.launch(intent)
        return true
    }

    private fun handleChangePasscodeClick(): Boolean {
        val hostActivity = activity ?: return false

        val intent = Intent(hostActivity, PasscodeManagePasswordActivity::class.java).apply {
            putExtra(PasscodeManagePasswordActivity.KEY_TYPE, CHANGE_PASSWORD)
            putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                getString(R.string.passcode_enter_old_passcode),
            )
        }
        managePasscodeLauncher.launch(intent)
        return true
    }

    private fun refreshPreferenceState() {
        val appLock = AppLockManager.getInstance().getAppLock() ?: return
        val toggle = togglePasscodePreference ?: return
        val change = changePasscodePreference ?: return

        toggle.onPreferenceClickListener = this
        change.onPreferenceClickListener = this

        if (appLock.isPasswordLocked()) {
            toggle.setTitle(R.string.passcode_turn_off)
            change.isEnabled = true
        } else {
            toggle.setTitle(R.string.passcode_turn_on)
            change.isEnabled = false
        }

        val fingerprint = fingerprintPreference ?: return
        val context = context ?: return
        fingerprint.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, newValue ->
            if (newValue == true) {
                appLock.enableFingerprint()
            } else {
                appLock.disableFingerprint()
            }
        }
        if (!appLock.isPasswordLocked()) {
            fingerprint.isVisible = false
            return
        }
        when (biometricGateway.availability(context)) {
            PasscodeBiometricAvailability.AVAILABLE -> {
                fingerprint.isVisible = true
                fingerprint.isEnabled = true
                fingerprint.isChecked = appLock.isFingerprintEnabled()
                fingerprint.summary = null
            }
            PasscodeBiometricAvailability.NONE_ENROLLED -> {
                fingerprint.isVisible = true
                fingerprint.isEnabled = false
                fingerprint.isChecked = false
                fingerprint.setSummary(R.string.passcode_fingerprint_none_enrolled)
            }
            PasscodeBiometricAvailability.UNAVAILABLE -> {
                fingerprint.isVisible = false
            }
        }
    }

    companion object {
        const val KEY_SHOULD_INFLATE = "should-inflate"
        const val ENABLE_PASSLOCK = 0
        const val DISABLE_PASSLOCK = 1
        const val CHANGE_PASSWORD = 2
    }
}
