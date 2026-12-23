package org.wordpress.passcodelock

import androidx.lifecycle.ViewModel

/**
 * The first entry of a new passcode, while it waits to be confirmed. It survives a configuration change without going
 * into saved state, which the system keeps outside the app; after process death setup starts at the first entry again.
 */
class PasscodeManagePasswordViewModel : ViewModel() {
    var unverifiedPasscode: String? = null
}
