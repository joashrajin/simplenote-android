package com.automattic.simplenote.viewmodels

/**
 * What the settings screen shows. Theme, sort order and font size are the stored indexes and sizes, not labels.
 * [accountEmail] is read once when the screen opens and is not refreshed after sign-in, as the old screen's summary.
 */
data class SettingsUiState(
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
)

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
