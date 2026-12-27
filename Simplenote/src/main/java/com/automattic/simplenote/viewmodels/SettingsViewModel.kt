package com.automattic.simplenote.viewmodels

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.PreferencesStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.wordpress.passcodelock.PasscodeSettingsController
import javax.inject.Inject

/**
 * What the settings screen does beyond drawing: the account and passcode rows, the analytics choice, the launcher
 * icon, analytics events and whether the user may log out. It never holds the screen. The host calls
 * [onScreenCreated] every time it is created, [refresh] in every onResume and [cancelLogOutCheck] in onStop.
 */
@HiltViewModel
internal class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefsStore: SettingsPrefsStore,
    private val preferencesBucket: Bucket<Preferences>,
    private val preferencesRepository: PreferencesRepository,
    private val simperium: Simperium,
    private val notesRepository: NotesRepository,
    private val savedState: SavedStateHandle,
) : ViewModel(), User.StatusChangeListener, Simperium.OnUserCreatedListener {
    private val _uiState = MutableStateFlow(
        withStoredPrefs(
            SettingsUiState(
                condensedList = SettingsPrefsStore.DEFAULT_CONDENSED_LIST,
                sortOrder = SettingsPrefsStore.DEFAULT_SORT_ORDER,
                sortTagsAlphabetically = SettingsPrefsStore.DEFAULT_SORT_TAGS_ALPHA,
                theme = SettingsPrefsStore.DEFAULT_THEME,
                styleIndex = SettingsPrefsStore.DEFAULT_STYLE_INDEX,
                fontSize = 0,
                detectLinks = false,
                sustainerIcon = SettingsPrefsStore.DEFAULT_SUSTAINER_ICON,
                showSustainerIcon = false,
                analyticsEnabled = SettingsPrefsStore.DEFAULT_ANALYTICS,
                isSignedIn = !simperium.needsAuthorization(),
                accountEmail = null,
                openDialog = savedState.get<String>(KEY_OPEN_DIALOG)?.let(SettingsDialog::valueOf),
            )
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    // No replay: an answer nobody is there to take is dropped, never kept for later
    private val _unsyncedNotesChecks = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)

    /** Whether there are unsynced notes, once for each check [requestLogOut] started. */
    val unsyncedNotesChecks: SharedFlow<Boolean> = _unsyncedNotesChecks.asSharedFlow()

    private var unsyncedNotesCheck: Job? = null

    private val passcodeSettings = PasscodeSettingsController()

    @Volatile
    private var cleared = false

    init {
        viewModelScope.launch {
            prefsStore.changes.collect { _uiState.update(::withStoredPrefs) }
        }
        viewModelScope.launch {
            PreferencesStreams.importState.collect { transfer ->
                _uiState.update { it.copy(isImportRunning = transfer == PreferencesStreams.TransferState.Running) }
            }
        }
        viewModelScope.launch {
            PreferencesStreams.exportState.collect { transfer ->
                _uiState.update { it.copy(isExportRunning = transfer == PreferencesStreams.TransferState.Running) }
            }
        }
    }

    fun onScreenCreated() {
        prefsStore.writeMissingDefaults()
        // Both are taken every time: a note list that was recreated has taken them back
        simperium.setUserStatusChangeListener(this)
        simperium.setOnUserCreatedListener(this)

        val preferences = syncedPreferences()
        val showSustainerIcon = preferences?.wasSustainer == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        prefsStore.analyticsEnabled = preferencesRepository.openAnalyticsChoice()
        _uiState.update {
            withStoredPrefs(it).copy(
                isSignedIn = !simperium.needsAuthorization(),
                accountEmail = simperium.user.email,
                showSustainerIcon = showSustainerIcon,
            )
        }
    }

    fun refresh() {
        // Not read from the bucket: a choice that was just made may not be stored there yet
        _uiState.update {
            withStoredPrefs(it).copy(
                isSignedIn = !simperium.needsAuthorization(),
                analyticsEnabled = preferencesRepository.analyticsEnabledSnapshot(),
            )
        }
        refreshPasscode()
    }

    /**
     * Reads the passcode rows again. The app lock can't be observed, and a read can move values stored by 2.40, so
     * this is for the main thread and not for a composable.
     */
    fun refreshPasscode() {
        val isEnabled = readPasscode { passcodeSettings.isPasscodeEnabled() }
        val fingerprint = readPasscode { passcodeSettings.fingerprintRow(context) }
        _uiState.update { it.copy(passcode = it.passcode.updatedWith(isEnabled, fingerprint)) }
    }

    /** For the result of the screen that sets, changes or removes the passcode. */
    fun onManagePasscodeResult(resultCode: Int) {
        if (passcodeSettings.shouldRefreshAfterManagePasscode(resultCode)) {
            refreshPasscode()
        }
    }

    /** The app lock may refuse, so the switch shows what is stored afterwards and never [enabled] itself. */
    fun onFingerprintUnlockChanged(enabled: Boolean) {
        passcodeSettings.onFingerprintSwitchChanged(enabled)
        refreshPasscode()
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
                // Before the write, which restarts the screen at once
                AnalyticsTracker.track(Stat.SETTINGS_THEME_UPDATED, AnalyticsTracker.CATEGORY_USER, "theme_preference")
                prefsStore.theme = event.theme
            }
            is SettingsEvent.SortTagsAlphabeticallyChanged -> prefsStore.sortTagsAlphabetically = event.enabled
            is SettingsEvent.FontSizeChanged -> prefsStore.fontSize = event.fontSize
            is SettingsEvent.DetectLinksChanged -> prefsStore.detectLinks = event.enabled
            is SettingsEvent.SustainerIconChanged -> {
                prefsStore.sustainerIcon = event.enabled
                switchLauncherIcon(event.enabled)
            }
            is SettingsEvent.AnalyticsChanged -> setAnalyticsEnabled(event.enabled)
        }
        _uiState.update(::withStoredPrefs)
    }

    /** Which dialog is open is kept, so that it comes back with the screen. */
    fun openDialog(dialog: SettingsDialog) = setOpenDialog(dialog)

    fun dismissDialog() = setOpenDialog(null)

    private fun setOpenDialog(dialog: SettingsDialog?) {
        savedState[KEY_OPEN_DIALOG] = dialog?.name
        _uiState.update { it.copy(openDialog = dialog) }
    }

    /** Returns the message to show if logging out has to wait, or null once the unsynced notes are being checked. */
    @StringRes
    fun requestLogOut(): Int? {
        if (PreferencesStreams.isImportRunning) {
            return R.string.import_in_progress_log_out
        }
        unsyncedNotesCheck = PreferencesStreams.hasUnsyncedNotes(
            viewModelScope,
            notesRepository,
            unsyncedNotesCheck,
        ) { _unsyncedNotesChecks.tryEmit(it) }
        return null
    }

    fun cancelLogOutCheck() {
        unsyncedNotesCheck?.cancel()
    }

    /** Returns the message to show if logging out is refused. On null it is recorded, and the host has to do it. */
    @StringRes
    fun confirmLogOut(): Int? {
        // The import keeps saving notes after logout empties the store, so it has to finish first.
        if (PreferencesStreams.isImportRunning) {
            return R.string.import_in_progress_log_out
        }
        // Nor while an export is still reading the notes.
        if (PreferencesStreams.isExportRunning) {
            return R.string.export_in_progress_log_out
        }

        AppLog.add(AppLog.Type.ACTION, "Tapped logout button (PreferencesFragment)")
        AnalyticsTracker.track(Stat.USER_SIGNED_OUT, AnalyticsTracker.CATEGORY_USER, "preferences_sign_out_button")
        return null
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
        if (cleared) {
            return
        }

        AnalyticsTracker.track(
            Stat.USER_ACCOUNT_CREATED,
            AnalyticsTracker.CATEGORY_USER,
            "account_created_from_preferences_activity",
        )
    }

    // The Simperium listeners stay registered.
    override fun onCleared() {
        cleared = true
        super.onCleared()
    }

    // The biometric service of some devices throws. The row then stays as it is, rather than the screen failing.
    private fun <T> readPasscode(read: () -> T): T? = try {
        read()
    } catch (exception: RuntimeException) {
        AppLog.add(AppLog.Type.DEVICE, "Couldn't read the passcode settings: ${exception.javaClass.name}")
        null
    }

    private fun syncedPreferences(): Preferences? = try {
        preferencesBucket.get(PREFERENCES_OBJECT_KEY)
    } catch (exception: BucketObjectMissingException) {
        null
    }

    // Stored before the tap returns, so closing Settings cannot lose it
    private fun setAnalyticsEnabled(enabled: Boolean) {
        preferencesRepository.setAnalyticsEnabled(enabled)
        prefsStore.analyticsEnabled = enabled
    }

    private fun switchLauncherIcon(sustainer: Boolean) {
        val componentPackage = if (BuildConfig.DEBUG) "com.automattic.simplenote.debug" else "com.automattic.simplenote"
        val enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        context.packageManager.setComponentEnabledSetting(
            ComponentName(componentPackage, "com.automattic.simplenote.NotesActivity"),
            if (sustainer) disabled else enabled,
            PackageManager.DONT_KILL_APP,
        )
        context.packageManager.setComponentEnabledSetting(
            ComponentName(componentPackage, "com.automattic.simplenote.NotesActivitySustainerAlias"),
            if (sustainer) enabled else disabled,
            PackageManager.DONT_KILL_APP,
        )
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
        // The kept copy, which other code updates when a synced choice arrives
        analyticsEnabled = prefsStore.analyticsEnabled,
    )

    private companion object {
        const val KEY_OPEN_DIALOG = "settings_open_dialog"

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
