package com.automattic.simplenote.viewmodels

import android.content.Intent
import androidx.annotation.StringRes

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

    data object ImportClicked : SettingsEvent

    data object ExportClicked : SettingsEvent

    /** The logout warning's "Export unsynced notes" button. */
    data object ExportUnsyncedClicked : SettingsEvent

    /** What the document picker opened by [SettingsEffect.OpenDocument] returned for [document]. */
    data class DocumentResult(val document: SettingsDocument, val resultCode: Int, val data: Intent?) : SettingsEvent
}

enum class SettingsDocument {
    Import,
    Export,
    ExportUnsynced,
}

/** One-off work for the host: it launches the document pickers and shows the toasts. */
sealed interface SettingsEffect {
    /** Launch [intent] for a result and send it back as [SettingsEvent.DocumentResult] for [document]. */
    data class OpenDocument(val document: SettingsDocument, val intent: Intent) : SettingsEffect

    data class ShowToast(@StringRes val message: Int) : SettingsEffect
}
