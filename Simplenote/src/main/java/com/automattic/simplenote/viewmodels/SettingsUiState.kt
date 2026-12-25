package com.automattic.simplenote.viewmodels

import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

/**
 * What the settings screen shows. Theme, sort order and font size are the stored indexes and sizes, not labels.
 * [accountEmail] is read again each time the screen is created, but not after a sign-in, as the old screen's summary.
 */
internal data class SettingsUiState(
    val condensedList: Boolean,
    val sortOrder: Int,
    val sortTagsAlphabetically: Boolean,
    val theme: Int,
    val styleIndex: Int,
    val fontSize: Int,
    val detectLinks: Boolean,
    val sustainerIcon: Boolean,
    val showSustainerIcon: Boolean,
    val analyticsEnabled: Boolean,
    val isSignedIn: Boolean,
    val accountEmail: String?,
    val isImportRunning: Boolean = false,
    val isExportRunning: Boolean = false,
    val passcode: SettingsPasscodeState = SettingsPasscodeState(),
    val openDialog: SettingsDialog? = null,
)

/** The passcode rows. Before an app lock was seen, the passcode is off and there is no fingerprint row. */
internal data class SettingsPasscodeState(
    val isPasscodeEnabled: Boolean = false,
    val fingerprint: FingerprintRow = FingerprintRow.Hidden,
) {
    /** PasscodeSettingsController answers null while there is no app lock, which changes nothing. */
    fun updatedWith(isPasscodeEnabled: Boolean?, fingerprint: FingerprintRow?) = SettingsPasscodeState(
        isPasscodeEnabled = isPasscodeEnabled ?: this.isPasscodeEnabled,
        fingerprint = fingerprint ?: this.fingerprint,
    )
}

/** The dialog the screen has open. The delete-account dialogs follow DeleteAccountViewModel instead. */
internal enum class SettingsDialog {
    SORT_ORDER,
    THEME,
    FONT_SIZE,
    UNSYNCED_NOTES,
}

sealed interface SettingsEvent {
    data class CondensedListChanged(val enabled: Boolean) : SettingsEvent

    data class SortOrderChanged(val sortOrder: Int) : SettingsEvent

    data class SortTagsAlphabeticallyChanged(val enabled: Boolean) : SettingsEvent

    data class ThemeChanged(val theme: Int) : SettingsEvent

    data class FontSizeChanged(val fontSize: Int) : SettingsEvent

    data class DetectLinksChanged(val enabled: Boolean) : SettingsEvent

    data class SustainerIconChanged(val enabled: Boolean) : SettingsEvent

    data class AnalyticsChanged(val enabled: Boolean) : SettingsEvent
}
