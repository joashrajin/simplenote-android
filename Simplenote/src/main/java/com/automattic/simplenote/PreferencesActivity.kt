package com.automattic.simplenote

import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.automattic.simplenote.utils.DisplayUtils.disableScreenshotsIfLocked
import com.automattic.simplenote.utils.SystemBarUtils
import dagger.hilt.android.AndroidEntryPoint
import org.wordpress.passcodelock.PasscodePreferenceFragmentCompat

@AndroidEntryPoint
class PreferencesActivity : ThemedAppCompatActivity() {
    private lateinit var passcodePreferenceFragment: PasscodePreferenceFragmentCompat
    private lateinit var preferencesFragment: PreferencesFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_preferences)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        setTitle(R.string.settings)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val preferencesTag = "tag_preferences"
        val passcodeTag = "tag_passcode"
        // Saved state may hold neither fragment, so it can't say whether to add them
        val fragmentManager = supportFragmentManager
        val savedPreferences = fragmentManager.findFragmentByTag(preferencesTag) as PreferencesFragment?
        val savedPasscode = fragmentManager.findFragmentByTag(passcodeTag) as PasscodePreferenceFragmentCompat?
        preferencesFragment = savedPreferences ?: PreferencesFragment()
        passcodePreferenceFragment = savedPasscode ?: PasscodePreferenceFragmentCompat()
        if (savedPreferences == null || savedPasscode == null) {
            val transaction = fragmentManager.beginTransaction()
            if (savedPreferences == null) {
                transaction.add(R.id.preferences_container, preferencesFragment, preferencesTag)
            }
            if (savedPasscode == null) {
                transaction.add(R.id.preferences_container, passcodePreferenceFragment, passcodeTag)
            }
            transaction.commit()
        }

        // Edge-to-edge comes from ThemedAppCompatActivity; wire this screen's insets.
        SystemBarUtils.applyInsets(
            findViewById<View>(R.id.main_parent_view),
            toolbar,
            findViewById<View>(R.id.preferences_container)
        )
    }

    public override fun onStart() {
        super.onStart()

        val togglePref: Preference? =
            preferencesFragment.findPreference(getString(R.string.pref_key_passcode_toggle))
        val changePref: Preference? =
            preferencesFragment.findPreference(getString(R.string.pref_key_change_passcode))
        val fingerprintPref: SwitchPreferenceCompat? =
            preferencesFragment.findPreference(getString(R.string.pref_key_fingerprint_unlock))

        if (togglePref != null && changePref != null) {
            passcodePreferenceFragment.setPreferences(togglePref, changePref, fingerprintPref)
        }
    }

    override fun onResume() {
        super.onResume()
        disableScreenshotsIfLocked(this)
    }
}
