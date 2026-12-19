package org.wordpress.passcodelock

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.automattic.simplenote.R

/**
 * Binds [PasscodeSettingsController] to the passcode preferences. Owns only what needs a fragment:
 * the preference objects, the activity-result launcher and the resume refresh.
 */
class PasscodePreferenceFragmentCompat :
    PreferenceFragmentCompat(),
    Preference.OnPreferenceClickListener {

    private var togglePasscodePreference: Preference? = null
    private var changePasscodePreference: Preference? = null
    private var fingerprintPreference: SwitchPreferenceCompat? = null

    private val controller = PasscodeSettingsController()

    private val managePasscodeLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (controller.shouldRefreshAfterManagePasscode(result.resultCode)) {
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
        val hostActivity = activity
        if (!isAdded || hostActivity == null) {
            return false
        }

        val intent = when (preference.key.orEmpty()) {
            getString(R.string.pref_key_passcode_toggle) -> controller.togglePasscodeIntent(hostActivity)
            getString(R.string.pref_key_change_passcode) -> controller.changePasscodeIntent(hostActivity)
            else -> null
        } ?: return false
        managePasscodeLauncher.launch(intent)
        return true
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

    private fun refreshPreferenceState() {
        val passcodeEnabled = controller.isPasscodeEnabled() ?: return
        val toggle = togglePasscodePreference ?: return
        val change = changePasscodePreference ?: return

        toggle.onPreferenceClickListener = this
        change.onPreferenceClickListener = this

        toggle.setTitle(PasscodeSettingsController.toggleTitleRes(passcodeEnabled))
        change.isEnabled = passcodeEnabled

        val fingerprint = fingerprintPreference ?: return
        val context = context ?: return
        fingerprint.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, newValue ->
            controller.onFingerprintSwitchChanged(newValue == true)
        }
        when (val row = controller.fingerprintRow(context) ?: return) {
            is PasscodeSettingsController.FingerprintRow.Available -> {
                fingerprint.isVisible = true
                fingerprint.isEnabled = true
                fingerprint.isChecked = row.isChecked
                fingerprint.summary = null
            }
            PasscodeSettingsController.FingerprintRow.NoneEnrolled -> {
                fingerprint.isVisible = true
                fingerprint.isEnabled = false
                fingerprint.isChecked = false
                fingerprint.setSummary(R.string.passcode_fingerprint_none_enrolled)
            }
            PasscodeSettingsController.FingerprintRow.Hidden -> {
                fingerprint.isVisible = false
            }
        }
    }

    companion object {
        const val KEY_SHOULD_INFLATE = "should-inflate"
        const val ENABLE_PASSLOCK = PasscodeSettingsController.ENABLE_PASSLOCK
        const val DISABLE_PASSLOCK = PasscodeSettingsController.DISABLE_PASSLOCK
        const val CHANGE_PASSWORD = PasscodeSettingsController.CHANGE_PASSWORD
    }
}
