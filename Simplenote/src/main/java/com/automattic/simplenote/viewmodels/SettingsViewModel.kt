package com.automattic.simplenote.viewmodels

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.NotesExporter
import com.automattic.simplenote.NotesImporter
import com.automattic.simplenote.PreferencesStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * State and preference writes for the Compose settings screen, keeping what PreferencesFragment does today:
 * - opening writes the XML default of every settings key that has none yet, then creates the Simperium preferences
 *   object when it is missing and reads analytics and the sustainer flag from it;
 * - analytics are tracked before the preference is written, because a theme write recreates a resumed activity at
 *   once (ThemedAppCompatActivity);
 * - the sort order is tracked with its label only when it changes, the theme on every change, and the condensed list
 *   when the stored value is true before the change (the old listener read the switch before the change landed);
 * - font size, detect links, tag sort, the sustainer icon and analytics changes are not tracked;
 * - it takes over Simperium's user status and user created listeners from NotesActivity and never clears them. Sign-in
 *   is only acted on until the view model is cleared, as the fragment ignored it once detached; account creation is
 *   always tracked, as the fragment did;
 * - import, export and the logout warning's unsynced export send [SettingsEffect.OpenDocument] with the same hand-built
 *   intents (not OpenDocument/CreateDocument, which drop CATEGORY_OPENABLE). The picked document is imported on the
 *   caller's thread through [NotesImporter] and exported through [PreferencesStreams.exportNotes] and [NotesExporter],
 *   and the outcome comes back as [SettingsEffect.ShowToast] with the fragment's messages. A cancelled or empty result
 *   does nothing, and a result without a URI shows the export failure message, for import too.
 *
 * Switching the launcher alias for the sustainer icon and the other click actions (account, delete, links) are not
 * handled here.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefsStore: SettingsPrefsStore,
    private val preferencesRepository: PreferencesRepository,
    private val simperium: Simperium,
    private val notesRepository: NotesRepository,
    private val tagsRepository: TagsRepository,
    private val application: Application,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel(), User.StatusChangeListener, Simperium.OnUserCreatedListener {
    private val _uiState: MutableStateFlow<SettingsUiState>
    val uiState: StateFlow<SettingsUiState>

    // Buffered, so an effect sent while the host is being recreated is collected by the new one.
    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects: Flow<SettingsEffect> = _effects.receiveAsFlow()

    @Volatile
    private var cleared = false

    init {
        prefsStore.writeMissingDefaults()
        _uiState = MutableStateFlow(
            withStoredPrefs(
                SettingsUiState(
                    condensedList = SettingsPrefsStore.DEFAULT_CONDENSED_LIST,
                    sortOrder = SettingsPrefsStore.DEFAULT_SORT_ORDER,
                    sortTagsAlphabetically = SettingsPrefsStore.DEFAULT_SORT_TAGS_ALPHA,
                    theme = SettingsPrefsStore.DEFAULT_THEME,
                    styleIndex = SettingsPrefsStore.DEFAULT_STYLE_INDEX,
                    fontSize = 0,
                    detectLinks = SettingsPrefsStore.DEFAULT_DETECT_LINKS,
                    sustainerIcon = SettingsPrefsStore.DEFAULT_SUSTAINER_ICON,
                    showSustainerIcon = false,
                    analyticsEnabled = true,
                    isSignedIn = !simperium.needsAuthorization(),
                    accountEmail = simperium.user?.email,
                )
            )
        )
        uiState = _uiState.asStateFlow()

        simperium.setUserStatusChangeListener(this)
        simperium.setOnUserCreatedListener(this)

        viewModelScope.launch {
            preferencesRepository.ensureAnalyticsPreferences()
            val analyticsEnabled = preferencesRepository.isAnalyticsEnabled()
            val showSustainerIcon =
                preferencesRepository.wasSustainer() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            _uiState.update {
                it.copy(analyticsEnabled = analyticsEnabled, showSustainerIcon = showSustainerIcon)
            }
        }

        viewModelScope.launch {
            prefsStore.changes.collect { _uiState.update(::withStoredPrefs) }
        }
    }

    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.CondensedListChanged -> {
                if (prefsStore.condensedList) {
                    AnalyticsTracker.track(
                        Stat.SETTINGS_LIST_CONDENSED_ENABLED,
                        AnalyticsTracker.CATEGORY_USER,
                        "condensed_list_preference",
                    )
                }
                prefsStore.condensedList = event.enabled
            }
            is SettingsEvent.SortOrderChanged -> {
                val label = SORT_ORDER_LABELS[event.sortOrder]
                if (label != null && event.sortOrder != prefsStore.sortOrder) {
                    AnalyticsTracker.track(Stat.SETTINGS_SEARCH_SORT_MODE, AnalyticsTracker.CATEGORY_SETTING, label)
                }
                prefsStore.sortOrder = event.sortOrder
            }
            is SettingsEvent.ThemeChanged -> {
                AnalyticsTracker.track(Stat.SETTINGS_THEME_UPDATED, AnalyticsTracker.CATEGORY_USER, "theme_preference")
                prefsStore.theme = event.theme
            }
            is SettingsEvent.SortTagsAlphabeticallyChanged -> prefsStore.sortTagsAlphabetically = event.enabled
            is SettingsEvent.FontSizeChanged -> prefsStore.fontSize = event.fontSize
            is SettingsEvent.DetectLinksChanged -> prefsStore.detectLinks = event.enabled
            is SettingsEvent.SustainerIconChanged -> prefsStore.sustainerIcon = event.enabled
            is SettingsEvent.AnalyticsChanged -> {
                _uiState.update { it.copy(analyticsEnabled = event.enabled) }
                viewModelScope.launch { preferencesRepository.setAnalyticsEnabled(event.enabled) }
            }
            SettingsEvent.ImportClicked -> {
                AnalyticsTracker.track(
                    Stat.SETTINGS_IMPORT_NOTES,
                    AnalyticsTracker.CATEGORY_NOTE,
                    "preferences_import_data_button",
                )
                send(SettingsEffect.OpenDocument(SettingsDocument.Import, importDocumentIntent()))
            }
            SettingsEvent.ExportClicked ->
                send(SettingsEffect.OpenDocument(SettingsDocument.Export, exportDocumentIntent()))
            SettingsEvent.ExportUnsyncedClicked ->
                send(SettingsEffect.OpenDocument(SettingsDocument.ExportUnsynced, exportDocumentIntent()))
            is SettingsEvent.DocumentResult -> onDocumentResult(event)
        }
        _uiState.update(::withStoredPrefs)
    }

    override fun onUserStatusChange(status: User.Status) {
        if (cleared || status != User.Status.AUTHORIZED) {
            return
        }

        _uiState.update { it.copy(isSignedIn = true) }
        AnalyticsTracker.refreshMetadata(simperium.user.email)
        AnalyticsTracker.track(
            Stat.USER_SIGNED_IN,
            AnalyticsTracker.CATEGORY_USER,
            "signed_in_from_preferences_activity",
        )
    }

    override fun onUserCreated(user: User) {
        AnalyticsTracker.track(
            Stat.USER_ACCOUNT_CREATED,
            AnalyticsTracker.CATEGORY_USER,
            "account_created_from_preferences_activity",
        )
    }

    // The Simperium listeners stay registered, as they did with the fragment.
    override fun onCleared() {
        cleared = true
        super.onCleared()
    }

    private fun onDocumentResult(result: SettingsEvent.DocumentResult) {
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) {
            return
        }

        val uri = data.data
        if (uri == null) {
            send(SettingsEffect.ShowToast(R.string.export_message_failure))
            return
        }

        when (result.document) {
            SettingsDocument.Import -> importNotes(uri)
            SettingsDocument.Export -> exportNotes(uri, unsyncedOnly = false)
            SettingsDocument.ExportUnsynced -> exportNotes(uri, unsyncedOnly = true)
        }
    }

    private fun importNotes(uri: Uri) {
        NotesImporter.importNotes(application, uri, notesRepository, tagsRepository)
            ?.let { message -> send(SettingsEffect.ShowToast(message)) }
    }

    private fun exportNotes(uri: Uri, unsyncedOnly: Boolean) {
        val resolver = application.contentResolver
        PreferencesStreams.exportNotes(
            viewModelScope,
            notesRepository,
            { notes -> NotesExporter.write(resolver, uri, notes, unsyncedOnly) },
            { success ->
                send(
                    SettingsEffect.ShowToast(
                        if (success) R.string.export_message_success else R.string.export_message_failure
                    )
                )
            },
            ioDispatcher,
        )
    }

    private fun importDocumentIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/json"))

    private fun exportDocumentIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json")
        .putExtra(Intent.EXTRA_TITLE, application.getString(R.string.export_file))

    private fun send(effect: SettingsEffect) {
        _effects.trySend(effect)
    }

    private fun withStoredPrefs(state: SettingsUiState): SettingsUiState = state.copy(
        condensedList = prefsStore.condensedList,
        sortOrder = prefsStore.sortOrder,
        sortTagsAlphabetically = prefsStore.sortTagsAlphabetically,
        theme = prefsStore.theme,
        styleIndex = prefsStore.styleIndex,
        fontSize = prefsStore.fontSize,
        detectLinks = prefsStore.detectLinks,
        sustainerIcon = prefsStore.sustainerIcon,
    )

    private companion object {
        val SORT_ORDER_LABELS = mapOf(
            PrefUtils.ALPHABETICAL_ASCENDING to PrefUtils.ALPHABETICAL_ASCENDING_LABEL,
            PrefUtils.ALPHABETICAL_DESCENDING to PrefUtils.ALPHABETICAL_DESCENDING_LABEL,
            PrefUtils.DATE_CREATED_ASCENDING to PrefUtils.DATE_CREATED_ASCENDING_LABEL,
            PrefUtils.DATE_CREATED_DESCENDING to PrefUtils.DATE_CREATED_DESCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_ASCENDING to PrefUtils.DATE_MODIFIED_ASCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_DESCENDING to PrefUtils.DATE_MODIFIED_DESCENDING_LABEL,
        )
    }
}
