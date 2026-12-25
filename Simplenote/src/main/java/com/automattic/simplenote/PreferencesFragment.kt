package com.automattic.simplenote

import android.app.Activity.RESULT_OK
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.annotation.StringRes
import androidx.core.app.ShareCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DeleteAccountRequestHandler
import com.automattic.simplenote.utils.DialogUtils
import com.automattic.simplenote.utils.HtmlCompat
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.utils.locale.AppLanguage
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.User
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import javax.inject.Inject

@AndroidEntryPoint
class PreferencesFragment : PreferenceFragmentCompat(), User.StatusChangeListener, Simperium.OnUserCreatedListener {
    @Inject
    internal lateinit var mPreferencesBucket: Bucket<Preferences>

    @Inject
    internal lateinit var mSimperium: Simperium

    @Inject
    internal lateinit var notesRepository: NotesRepository

    @Inject
    internal lateinit var tagsRepository: TagsRepository

    private lateinit var analyticsSwitch: SwitchPreferenceCompat
    private var progressDialogFragment: SimplenoteProgressDialogFragment? = null
    private var unsyncedNotesCheck: Job? = null
    private var importNotesJob: Job? = null

    // Registered as properties so they exist before the fragment is STARTED. The document intents are built by
    // hand rather than through OpenDocument/CreateDocument, which would drop CATEGORY_OPENABLE.
    private val loginLauncher = registerForActivityResult(StartActivityForResult()) { }
    private val importLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = {
                deliverTransferFeedback(
                    fragmentRef = WeakReference(this),
                    appContext = requireContext().applicationContext,
                    message = getString(R.string.import_error_file),
                    retryAction = ::launchImportPicker,
                )
            },
            onDocument = ::importData,
        )
    }
    private val exportLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = {
                deliverTransferFeedback(
                    fragmentRef = WeakReference(this),
                    appContext = requireContext().applicationContext,
                    message = getString(R.string.export_message_failure),
                    retryAction = ::launchExportPicker,
                )
            },
            onDocument = { uri -> exportData(uri, isUnsyncedNotes = false) },
        )
    }
    private val exportUnsyncedLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = {
                deliverTransferFeedback(
                    fragmentRef = WeakReference(this),
                    appContext = requireContext().applicationContext,
                    message = getString(R.string.export_message_failure),
                    retryAction = ::launchExportUnsyncedPicker,
                )
            },
            onDocument = { uri -> exportData(uri, isUnsyncedNotes = true) },
        )
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preferences)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val authenticatePreference = requirePreference<Preference>("pref_key_authenticate")
        mSimperium.setUserStatusChangeListener(this)
        mSimperium.setOnUserCreatedListener(this)

        authenticatePreference.summary = mSimperium.user.email
        authenticatePreference.setTitle(if (mSimperium.needsAuthorization()) R.string.log_in else R.string.log_out)

        authenticatePreference.setOnPreferenceClickListener {
            if (!isAdded) {
                return@setOnPreferenceClickListener false
            }

            if (mSimperium.needsAuthorization()) {
                loginLauncher.launch(Intent(activity, SimplenoteAuthenticationActivity::class.java))
            } else if (PreferencesStreams.isImportRunning) {
                toast(R.string.import_in_progress_log_out)
            } else {
                unsyncedNotesCheck = PreferencesStreams.hasUnsyncedNotes(
                    viewLifecycleOwner.lifecycleScope,
                    notesRepository,
                    unsyncedNotesCheck,
                    ::onUnsyncedNotesChecked
                )
            }
            true
        }

        requirePreference<Preference>("pref_key_delete_account").setOnPreferenceClickListener {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "preferences_delete_account_button"
            )

            showDeleteAccountDialog()
            true
        }

        requirePreference<Preference>("pref_key_help").setOnPreferenceClickListener {
            openInBrowser("https://simplenote.com/help")
            true
        }

        requirePreference<Preference>("pref_key_website").setOnPreferenceClickListener {
            openInBrowser("http://simplenote.com")
            true
        }

        requirePreference<Preference>("pref_key_about").setOnPreferenceClickListener {
            startActivity(Intent(activity, AboutActivity::class.java))
            true
        }

        val importPreference = requirePreference<Preference>("pref_key_import")
        importPreference.setOnPreferenceClickListener {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.SETTINGS_IMPORT_NOTES,
                AnalyticsTracker.CATEGORY_NOTE,
                "preferences_import_data_button"
            )

            if (PreferencesStreams.isImportRunning) {
                toast(R.string.import_in_progress)
                return@setOnPreferenceClickListener true
            }

            launchImportPicker()
            true
        }

        val exportPreference = requirePreference<Preference>("pref_key_export")
        exportPreference.setOnPreferenceClickListener {
            if (PreferencesStreams.isExportRunning) {
                return@setOnPreferenceClickListener true
            }

            launchExportPicker()
            true
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    PreferencesStreams.importState.collect { state ->
                        updateTransferPreference(
                            preference = importPreference,
                            state = state,
                            idleSummaryRes = R.string.import_setting_summary,
                            runningSummaryRes = R.string.import_in_progress_summary,
                        )
                    }
                }
                launch {
                    PreferencesStreams.exportState.collect { state ->
                        updateTransferPreference(
                            preference = exportPreference,
                            state = state,
                            idleSummaryRes = R.string.export_setting_summary,
                            runningSummaryRes = R.string.export_in_progress_summary,
                        )
                    }
                }
            }
        }

        requirePreference<ListPreference>(PrefUtils.PREF_THEME).setOnPreferenceChangeListener { _, _ ->
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.SETTINGS_THEME_UPDATED,
                AnalyticsTracker.CATEGORY_USER,
                "theme_preference"
            )
            true
        }

        val stylePreference = requirePreference<Preference>("pref_key_style")
        stylePreference.summary = PrefUtils.getStyleNameFromIndexSelected(requireContext())
        stylePreference.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), StyleActivity::class.java))
            true
        }

        AppLanguage.bind(requirePreference("pref_key_app_language"), requireActivity())

        val sustainerIconPreference = requirePreference<SwitchPreferenceCompat>("pref_key_sustainer_icon")
        try {
            val wasSustainer = mPreferencesBucket.get(PREFERENCES_OBJECT_KEY).wasSustainer
            if (wasSustainer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                sustainerIconPreference.isVisible = true
                sustainerIconPreference.setOnPreferenceChangeListener { _, newValue ->
                    toggleSustainerAppIcon(newValue as Boolean)
                    true
                }
            }
        } catch (e: BucketObjectMissingException) {
            sustainerIconPreference.isVisible = false
        }

        val sortPreference = requirePreference<ListPreference>(PrefUtils.PREF_SORT_ORDER)
        sortPreference.setOnPreferenceChangeListener { _, newValue ->
            val index = newValue.toString().toInt()
            sortPreference.summary = sortPreference.entries[index]

            if (sortPreference.value != newValue) {
                sortOrderLabel(index)?.let(::trackSortOrder)
            }
            true
        }

        requirePreference<SwitchPreferenceCompat>("pref_key_condensed_note_list")
            .setOnPreferenceChangeListener { preference, _ ->
                if ((preference as SwitchPreferenceCompat).isChecked) {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.SETTINGS_LIST_CONDENSED_ENABLED,
                        AnalyticsTracker.CATEGORY_USER,
                        "condensed_list_preference"
                    )
                }
                true
            }

        // Add the hyperlink to the analytics summary
        val formattedSummary = String.format(
            getString(R.string.share_analytics_summary),
            "<a href=\"https://automattic.com/cookies\">",
            "</a>"
        )
        requirePreference<Preference>("pref_key_analytics_enabled_summary").summary =
            HtmlCompat.fromHtml(formattedSummary)

        analyticsSwitch = requirePreference("pref_key_analytics_switch")
        analyticsSwitch.setOnPreferenceChangeListener { _, newValue ->
            try {
                val prefs = mPreferencesBucket.get(PREFERENCES_OBJECT_KEY)
                prefs.analyticsEnabled = newValue as Boolean
                prefs.save()
            } catch (e: BucketObjectMissingException) {
                e.printStackTrace()
            }
            true
        }

        updateAnalyticsSwitchState()

        requirePreference<Preference>("pref_key_logs").setOnPreferenceClickListener {
            startActivity(
                ShareCompat.IntentBuilder(requireActivity())
                    .setText(AppLog.get())
                    .setType("text/plain")
                    .createChooserIntent()
            )
            true
        }
    }

    private fun <T : Preference> requirePreference(key: String): T = findPreference(key)!!

    private fun openInBrowser(url: String) {
        try {
            BrowserUtils.launchBrowserOrShowError(requireContext(), url)
        } catch (e: Exception) {
            toast(R.string.no_browser_available, Toast.LENGTH_LONG)
        }
    }

    private fun toggleSustainerAppIcon(enabled: Boolean) {
        val packageManager = context?.packageManager ?: return
        val componentPackage = if (BuildConfig.DEBUG) "com.automattic.simplenote.debug" else "com.automattic.simplenote"

        val enabledState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabledState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        packageManager.setComponentEnabledSetting(
            ComponentName(componentPackage, "com.automattic.simplenote.NotesActivity"),
            if (enabled) disabledState else enabledState,
            PackageManager.DONT_KILL_APP
        )

        packageManager.setComponentEnabledSetting(
            ComponentName(componentPackage, "com.automattic.simplenote.NotesActivitySustainerAlias"),
            if (enabled) enabledState else disabledState,
            PackageManager.DONT_KILL_APP
        )
    }

    private fun showProgressDialogDeleteAccount() {
        val activity = activity ?: return

        progressDialogFragment = SimplenoteProgressDialogFragment.newInstance(getString(R.string.requesting_message))
            .also { it.show(activity.supportFragmentManager, SimplenoteProgressDialogFragment.TAG) }
    }

    private fun closeProgressDialogDeleteAccount() {
        val dialog = progressDialogFragment
            ?: activity?.supportFragmentManager?.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
                as? SimplenoteProgressDialogFragment
        if (dialog != null && !dialog.isHidden) {
            dialog.dismiss()
        }
        progressDialogFragment = null
    }

    private fun showDeleteAccountDialog() {
        val context = context ?: return

        val deleteAccountHandler: DeleteAccountRequestHandler = DeleteAccountRequestHandlerImpl(this)

        val userEmail = mSimperium.user.email
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
            .setTitle(R.string.delete_account)
            .setMessage(getString(R.string.delete_account_email_message, userEmail))
            .setPositiveButton(R.string.delete_account) { _, _ ->
                if (activity == null) {
                    return@setPositiveButton
                }

                showProgressDialogDeleteAccount()

                // makeDeleteAccountRequest can throw an exception when it cannot build
                // the JSON object. In those cases, we show the error dialog since
                // it can be related to memory constraints or something else that is
                // just a transient fault
                try {
                    if (NetworkUtils.isNetworkAvailable(requireContext())) {
                        AppLog.add(AppLog.Type.ACCOUNT, "Making request to delete account")
                        val userToken = mSimperium.user.accessToken
                        AccountNetworkUtils.makeDeleteAccountRequest(userEmail, userToken, deleteAccountHandler)
                    } else {
                        AppLog.add(AppLog.Type.ACCOUNT, "No connectivity to make request to delete account")
                        closeProgressDialogDeleteAccount()
                        showDialogDeleteAccountNoConnectivity()
                    }
                } catch (exception: IllegalArgumentException) {
                    AppLog.add(
                        AppLog.Type.ACCOUNT,
                        "Error trying to make request to delete account. Error: " + exception.message
                    )
                    closeProgressDialogDeleteAccount()
                    showDialogDeleteAccountError()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
            .show()
    }

    private fun showDialogDeleteAccountNoConnectivity() {
        val activity = activity ?: return

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.error)
            .setMessage(R.string.simperium_dialog_message_network)
            .setPositiveButton(android.R.string.ok) { dialogInterface, _ -> dialogInterface.dismiss() }
            .create()
            .show()
    }

    private fun showDialogDeleteAccountError() {
        val context = context ?: return

        DialogUtils.showDialogWithEmail(context, getString(R.string.error_ocurred_message))
    }

    private fun showDeleteAccountConfirmationDialog() {
        val activity = activity ?: return

        val userEmail = mSimperium.user.email

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.request_received)
            .setMessage(getString(R.string.account_deletion_message, userEmail))
            .setPositiveButton(android.R.string.ok) { dialogInterface, _ -> dialogInterface.dismiss() }
            .create()
            .show()
    }

    private fun launchImportPicker() {
        if (!isAdded || PreferencesStreams.isImportRunning) {
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/json"))
        importLauncher.launch(intent)
    }

    private fun launchExportPicker() {
        if (!isAdded || PreferencesStreams.isExportRunning) {
            return
        }
        exportLauncher.launch(NotesExport.createDocumentIntent(requireContext()))
    }

    private fun launchExportUnsyncedPicker() {
        if (!isAdded || PreferencesStreams.isExportRunning) {
            return
        }
        exportUnsyncedLauncher.launch(NotesExport.createDocumentIntent(requireContext()))
    }

    private fun updateTransferPreference(
        preference: Preference,
        state: PreferencesStreams.TransferState,
        @StringRes idleSummaryRes: Int,
        @StringRes runningSummaryRes: Int,
    ) {
        when (state) {
            PreferencesStreams.TransferState.Idle -> {
                preference.isEnabled = true
                preference.setSummary(idleSummaryRes)
                preference.widgetLayoutResource = 0
            }
            PreferencesStreams.TransferState.Running -> {
                preference.isEnabled = false
                preference.summary = styledRunningSummary(runningSummaryRes)
                preference.widgetLayoutResource = R.layout.preference_progress_widget
            }
        }
    }

    private fun styledRunningSummary(@StringRes summaryRes: Int): CharSequence {
        val text = getString(summaryRes)
        val context = context ?: return text
        val typedValue = TypedValue()
        if (!context.theme.resolveAttribute(R.attr.colorAccent, typedValue, true)) {
            return text
        }
        val color = if (typedValue.resourceId != 0) {
            ContextCompat.getColor(context, typedValue.resourceId)
        } else {
            typedValue.data
        }
        return SpannableString(text).apply {
            setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun isSettingsVisible(): Boolean =
        isAdded && view != null && viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun onDocumentResult(
        result: ActivityResult,
        onMissingUri: () -> Unit,
        onDocument: (Uri) -> Unit,
    ) {
        val resultData = result.data
        if (result.resultCode != RESULT_OK || resultData == null) {
            return
        }

        val uri = resultData.data
        if (uri == null) {
            onMissingUri()
            return
        }

        onDocument(uri)
    }

    // LogOutTask's onPostExecute: the view lifecycle scope cancels this delivery when the view
    // dies, which is when the legacy WeakReference guard returned early.
    private fun onUnsyncedNotesChecked(hasUnsyncedNotes: Boolean) {
        // Safety first! Check if any notes are unsynced and warn the user if so.
        if (!hasUnsyncedNotes) {
            logOut()
            return
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.unsynced_notes)
            .setMessage(R.string.unsynced_notes_message)
            .setPositiveButton(R.string.log_out_anyway) { _, _ -> logOut() }
            .setNeutralButton(R.string.export_unsynced_notes) { _, _ ->
                exportUnsyncedLauncher.launch(NotesExport.createDocumentIntent(requireContext()))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun logOut() {
        // The import keeps saving notes after logout empties the store, so it has to finish first.
        if (PreferencesStreams.isImportRunning) {
            toast(R.string.import_in_progress_log_out)
            return
        }
        // Nor while an export is still reading the notes.
        if (PreferencesStreams.isExportRunning) {
            toast(R.string.export_in_progress_log_out)
            return
        }

        AppLog.add(AppLog.Type.ACTION, "Tapped logout button (PreferencesFragment)")
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.USER_SIGNED_OUT,
            AnalyticsTracker.CATEGORY_USER,
            "preferences_sign_out_button"
        )

        AuthUtils.logOut(requireContext())

        requireActivity().finish()
    }

    override fun onUserStatusChange(status: User.Status) {
        if (isAdded && status == User.Status.AUTHORIZED) {
            // User signed in
            requireActivity().runOnUiThread {
                requirePreference<Preference>("pref_key_authenticate").setTitle(R.string.log_out)
            }

            AnalyticsTracker.refreshMetadata(mSimperium.user.email)

            AnalyticsTracker.track(
                AnalyticsTracker.Stat.USER_SIGNED_IN,
                AnalyticsTracker.CATEGORY_USER,
                "signed_in_from_preferences_activity"
            )
        }
    }

    override fun onUserCreated(user: User) {
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.USER_ACCOUNT_CREATED,
            AnalyticsTracker.CATEGORY_USER,
            "account_created_from_preferences_activity"
        )
    }

    private fun exportData(uri: Uri, isUnsyncedNotes: Boolean) {
        // The resolver and application context are captured while the fragment is attached; neither the write nor
        // its message may touch fragment lifecycle, since both still happen when the fragment dies mid-export.
        val appContext = requireContext().applicationContext
        val resolver = appContext.contentResolver
        val fragmentRef = WeakReference(this)
        PreferencesStreams.exportNotes(
            lifecycleScope,
            notesRepository,
            { notes -> NotesExport.write(resolver, uri, isUnsyncedNotes, notes) },
            onToast = {},
            onFinished = { result ->
                val localizedContext = ContextCompat.getContextForLanguage(appContext)
                when (result) {
                    is PreferencesStreams.ExportResult.Success -> {
                        val message = localizedContext.resources.getQuantityString(
                            R.plurals.export_message_success_count,
                            result.noteCount,
                            result.noteCount,
                        )
                        deliverTransferFeedback(fragmentRef, appContext, message)
                    }
                    PreferencesStreams.ExportResult.Failure -> {
                        val message = localizedContext.getString(R.string.export_message_failure)
                        deliverTransferFeedback(
                            fragmentRef = fragmentRef,
                            appContext = appContext,
                            message = message,
                            retryAction = {
                                val fragment = fragmentRef.get() ?: return@deliverTransferFeedback
                                if (isUnsyncedNotes) {
                                    fragment.launchExportUnsyncedPicker()
                                } else {
                                    fragment.launchExportPicker()
                                }
                            },
                        )
                    }
                }
            },
        )
    }

    private fun importData(uri: Uri) {
        if (importNotesJob?.isActive == true) {
            return
        }

        AppLog.add(AppLog.Type.IMPORT, "Importing notes from $uri.")

        // Capture applicationContext and repositories while the fragment is attached; the import
        // itself must not hold a reference to the fragment or activity since it completes under
        // NonCancellable even if the fragment is destroyed mid-import.
        val appContext = requireContext().applicationContext
        val notesRepo = notesRepository
        val tagsRepo = tagsRepository
        val fragmentRef = WeakReference(this)

        val job = PreferencesStreams.importNotes(
            lifecycleScope,
            importNotesJob,
            { Importer.fromUri(appContext, uri, notesRepo, tagsRepo) },
            { onImportResult(fragmentRef, appContext, it) },
            onFinished = { logImportResult(it) },
        )
        if (job == null) {
            AppLog.add(AppLog.Type.IMPORT, "Another import is still running.")
            toast(R.string.import_in_progress)
            return
        }
        importNotesJob = job
    }

    private fun onImportResult(
        fragmentRef: WeakReference<PreferencesFragment>,
        appContext: Context,
        result: PreferencesStreams.ImportResult,
    ) {
        val localizedContext = ContextCompat.getContextForLanguage(appContext)
        when (result) {
            is PreferencesStreams.ImportResult.Success -> {
                val message = localizedContext.resources.getQuantityString(
                    R.plurals.import_message_success_count,
                    result.noteCount,
                    result.noteCount,
                )
                deliverTransferFeedback(fragmentRef, appContext, message)
            }
            is PreferencesStreams.ImportResult.Failure -> {
                val messageRes = when (result.reason) {
                    Importer.FailureReason.FileError -> R.string.import_error_file
                    Importer.FailureReason.ParseError -> R.string.import_error_parse
                    Importer.FailureReason.UnknownExportType -> R.string.import_unknown
                }
                val message = localizedContext.getString(messageRes)
                deliverTransferFeedback(
                    fragmentRef = fragmentRef,
                    appContext = appContext,
                    message = message,
                    retryAction = { fragmentRef.get()?.launchImportPicker() },
                )
            }
        }
    }

    private fun sortOrderLabel(index: Int): String? = when (index) {
        PrefUtils.ALPHABETICAL_ASCENDING -> PrefUtils.ALPHABETICAL_ASCENDING_LABEL
        PrefUtils.ALPHABETICAL_DESCENDING -> PrefUtils.ALPHABETICAL_DESCENDING_LABEL
        PrefUtils.DATE_CREATED_ASCENDING -> PrefUtils.DATE_CREATED_ASCENDING_LABEL
        PrefUtils.DATE_CREATED_DESCENDING -> PrefUtils.DATE_CREATED_DESCENDING_LABEL
        PrefUtils.DATE_MODIFIED_ASCENDING -> PrefUtils.DATE_MODIFIED_ASCENDING_LABEL
        PrefUtils.DATE_MODIFIED_DESCENDING -> PrefUtils.DATE_MODIFIED_DESCENDING_LABEL
        else -> null
    }

    private fun trackSortOrder(label: String) {
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.SETTINGS_SEARCH_SORT_MODE,
            AnalyticsTracker.CATEGORY_SETTING,
            label
        )
    }

    private fun updateAnalyticsSwitchState() {
        try {
            analyticsSwitch.isChecked = mPreferencesBucket.get(PREFERENCES_OBJECT_KEY).analyticsEnabled
        } catch (e: BucketObjectMissingException) {
            // The preferences object doesn't exist for this user yet, create it
            try {
                val prefs = mPreferencesBucket.newObject(PREFERENCES_OBJECT_KEY)
                prefs.analyticsEnabled = true
                prefs.save()
            } catch (bucketObjectNameInvalid: BucketObjectNameInvalid) {
                bucketObjectNameInvalid.printStackTrace()
            }
        }
    }

    private fun toast(
        @StringRes stringId: Int,
        length: Int = Toast.LENGTH_SHORT,
        context: Context = requireContext(),
    ) {
        // Before Android 13 the app language reaches screens, not the application context some of these are read with
        val text = ContextCompat.getContextForLanguage(context).getString(stringId)
        Toast.makeText(context, text, length).show()
    }

    internal class DeleteAccountRequestHandlerImpl(fragment: PreferencesFragment) : DeleteAccountRequestHandler {
        private val preferencesFragment = WeakReference(fragment)

        override fun onSuccess() {
            val fragment = preferencesFragment.get() ?: return
            val activity = fragment.activity ?: return

            AppLog.add(AppLog.Type.ACCOUNT, "Request to delete account was successful")
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_success"
            )

            activity.runOnUiThread {
                fragment.closeProgressDialogDeleteAccount()
                fragment.showDeleteAccountConfirmationDialog()
            }
        }

        override fun onFailure() {
            val fragment = preferencesFragment.get() ?: return
            val activity = fragment.activity ?: return

            AppLog.add(AppLog.Type.ACCOUNT, "Failure while calling server to delete account")
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_failure"
            )

            activity.runOnUiThread {
                fragment.closeProgressDialogDeleteAccount()
                fragment.showDialogDeleteAccountError()
            }
        }
    }

    companion object {
        private fun deliverTransferFeedback(
            fragmentRef: WeakReference<PreferencesFragment>,
            appContext: Context,
            message: String,
            retryAction: (() -> Unit)? = null,
        ) {
            val fragment = fragmentRef.get()
            val anchorView = fragment?.takeIf { it.isSettingsVisible() }?.view
            if (anchorView != null) {
                val duration = if (retryAction != null) Snackbar.LENGTH_LONG else Snackbar.LENGTH_SHORT
                val snackbar = Snackbar.make(anchorView, message, duration)
                if (retryAction != null) {
                    snackbar.setAction(R.string.try_again) { retryAction() }
                }
                snackbar.show()
            } else {
                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
            }
        }

        // Runs for every import, also when Settings closed before it ended, so it must not touch the fragment.
        private fun logImportResult(result: PreferencesStreams.ImportResult) {
            val message = when (result) {
                is PreferencesStreams.ImportResult.Success -> "Notes imported correctly!"
                is PreferencesStreams.ImportResult.Failure -> when (result.reason) {
                    Importer.FailureReason.FileError ->
                        "File error while importing note. Exception: " + result.message
                    Importer.FailureReason.ParseError ->
                        "Parse error while importing note. Exception: " + result.message
                    Importer.FailureReason.UnknownExportType ->
                        "Unknown error while importing note. Exception: " + result.message
                }
            }
            AppLog.add(AppLog.Type.IMPORT, message)
        }
    }
}
