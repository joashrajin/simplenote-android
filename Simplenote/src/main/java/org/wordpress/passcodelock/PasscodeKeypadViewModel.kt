package org.wordpress.passcodelock

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/**
 * Keeps what is on a passcode screen over a configuration change. Deliberately has no SavedStateHandle: the typed
 * digits must never be written into saved state.
 */
class PasscodeKeypadViewModel : ViewModel() {
    var enteredPin by mutableStateOf("")

    @get:StringRes
    var errorMessageRes by mutableStateOf<Int?>(null)

    var hasAutoPromptedBiometric = false

    /** Whether a fingerprint prompt is still waiting for a result. */
    var isPromptOpen = false

    var isPromptClosedByUser = false
}
