package com.automattic.simplenote

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ShareCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.compose.SettingsAction
import com.automattic.simplenote.compose.SettingsScreen
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils.disableScreenshotsIfLocked
import com.automattic.simplenote.utils.locale.AppLanguage
import com.automattic.simplenote.viewmodels.DeleteAccountViewModel
import com.automattic.simplenote.viewmodels.SettingsDialog
import com.automattic.simplenote.viewmodels.SettingsViewModel
import com.simperium.Simperium
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.wordpress.passcodelock.PasscodeSettingsController
import javax.inject.Inject

@AndroidEntryPoint
class PreferencesActivity : ThemedAppCompatActivity() {
    @Inject
    internal lateinit var simperium: Simperium

    @Inject
    internal lateinit var transfers: SettingsTransfers

    private val viewModel: SettingsViewModel by viewModels()
    private val deleteAccountViewModel: DeleteAccountViewModel by viewModels()
    private val passcodeSettings = PasscodeSettingsController()
    private val snackbarHostState = SnackbarHostState()
    private var appLanguage by mutableStateOf("")
    private var importNotesJob: Job? = null
    private var isLoggingOut = false

    // A transfer holds this only weakly, so it has to live as long as the activity.
    private val transferScreen = SettingsTransfers.Screen(::showTransferMessage)

    // Registered as properties, always in this order, so that a result finds its launcher after the process was
    // killed. The document intents are built by hand rather than through OpenDocument/CreateDocument, which would drop
    // CATEGORY_OPENABLE.
    private val loginLauncher = registerForActivityResult(StartActivityForResult()) { }
    private val importLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = { transfers.missingUri(SettingsTransfers.Retry.IMPORT, transferScreen) },
            onDocument = ::importData,
        )
    }
    private val exportLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = { transfers.missingUri(SettingsTransfers.Retry.EXPORT, transferScreen) },
            onDocument = { uri -> exportData(uri, unsyncedOnly = false) },
        )
    }
    private val exportUnsyncedLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        onDocumentResult(
            result,
            onMissingUri = { transfers.missingUri(SettingsTransfers.Retry.EXPORT_UNSYNCED, transferScreen) },
            onDocument = { uri -> exportData(uri, unsyncedOnly = true) },
        )
    }
    private val passcodeLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        viewModel.onManagePasscodeResult(result.resultCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The screens before this one were made of fragments. Their saved state can name classes that can't be built,
        // such as an open list dialog's, so each one comes back empty and is removed.
        val fragmentFactory = supportFragmentManager.fragmentFactory
        if (savedInstanceState != null) {
            supportFragmentManager.fragmentFactory = EmptyFragmentFactory()
        }
        super.onCreate(savedInstanceState)
        removeRestoredFragments()
        supportFragmentManager.fragmentFactory = fragmentFactory

        setTitle(R.string.settings)
        viewModel.onScreenCreated()
        appLanguage = AppLanguage.currentLanguageName(this)
        setContent {
            SimplenoteTheme {
                val uiState by viewModel.uiState.collectAsState()
                val deleteAccount by deleteAccountViewModel.uiState.collectAsState()
                SettingsScreen(
                    uiState = uiState,
                    appLanguage = appLanguage,
                    onEvent = viewModel::onEvent,
                    onAction = ::onAction,
                    onNavigateUp = { onSupportNavigateUp() },
                    snackbarHostState = snackbarHostState,
                    deleteAccount = deleteAccount,
                )
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.unsyncedNotesChecks.collect(::onUnsyncedNotesChecked)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        disableScreenshotsIfLocked(this)
        appLanguage = AppLanguage.currentLanguageName(this)
        viewModel.refresh()
    }

    override fun onStop() {
        // An answer about unsynced notes is only good while this screen shows: the next tap asks again
        viewModel.cancelLogOutCheck()
        super.onStop()
    }

    private fun removeRestoredFragments() {
        val restored = supportFragmentManager.fragments
        if (restored.isEmpty()) {
            return
        }
        val transaction = supportFragmentManager.beginTransaction()
        restored.forEach { transaction.remove(it) }
        transaction.commitNow()
    }

    private fun onAction(action: SettingsAction) {
        when (action) {
            SettingsAction.SortOrderClicked -> viewModel.openDialog(SettingsDialog.SORT_ORDER)
            SettingsAction.ThemeClicked -> viewModel.openDialog(SettingsDialog.THEME)
            SettingsAction.FontSizeClicked -> viewModel.openDialog(SettingsDialog.FONT_SIZE)
            SettingsAction.DialogDismissed -> viewModel.dismissDialog()
            SettingsAction.StyleClicked -> startActivity(Intent(this, StyleActivity::class.java))
            SettingsAction.AppLanguageClicked -> AppLanguage.open(this)
            SettingsAction.PasscodeToggleClicked ->
                passcodeSettings.togglePasscodeIntent(this)?.let(passcodeLauncher::launch)
            SettingsAction.ChangePasscodeClicked ->
                passcodeLauncher.launch(passcodeSettings.changePasscodeIntent(this))
            is SettingsAction.FingerprintUnlockChanged -> viewModel.onFingerprintUnlockChanged(action.enabled)
            SettingsAction.AuthenticateClicked -> authenticate()
            SettingsAction.LogOutAnywayClicked -> logOut()
            SettingsAction.ExportUnsyncedNotesClicked ->
                exportUnsyncedLauncher.launch(NotesExport.createDocumentIntent(this))
            SettingsAction.ImportClicked -> importClicked()
            SettingsAction.ExportClicked -> launchExportPicker()
            SettingsAction.DeleteAccountClicked ->
                deleteAccountViewModel.requestConfirmation(simperium.user.email.orEmpty())
            SettingsAction.DeleteAccountConfirmed ->
                deleteAccountViewModel.submitDeleteRequest(simperium.user.email, simperium.user.accessToken)
            SettingsAction.DeleteAccountRetryClicked -> deleteAccountViewModel.retry()
            SettingsAction.DeleteAccountDismissed -> deleteAccountViewModel.dismiss()
            SettingsAction.CookiePolicyClicked -> openInBrowser(SettingsAction.CookiePolicyClicked.URL)
            SettingsAction.AboutClicked -> startActivity(Intent(this, AboutActivity::class.java))
            SettingsAction.HelpClicked -> openInBrowser("https://simplenote.com/help")
            SettingsAction.SendLogsClicked -> sendLogs()
            SettingsAction.WebsiteClicked -> openInBrowser("http://simplenote.com")
        }
    }

    private fun authenticate() {
        if (simperium.needsAuthorization()) {
            loginLauncher.launch(Intent(this, SimplenoteAuthenticationActivity::class.java))
        } else {
            if (isLoggingOut) {
                return
            }
            viewModel.requestLogOut()?.let(::toast)
        }
    }

    private fun onUnsyncedNotesChecked(hasUnsyncedNotes: Boolean) {
        // Safety first! Check if any notes are unsynced and warn the user if so.
        if (hasUnsyncedNotes) {
            viewModel.openDialog(SettingsDialog.UNSYNCED_NOTES)
        } else {
            logOut()
        }
    }

    private fun logOut() {
        if (isLoggingOut) {
            return
        }
        val refusal = viewModel.confirmLogOut()
        if (refusal != null) {
            toast(refusal)
            return
        }

        isLoggingOut = true
        AuthUtils.logOut(this) {
            isLoggingOut = false
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    private fun importClicked() {
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.SETTINGS_IMPORT_NOTES,
            AnalyticsTracker.CATEGORY_NOTE,
            "preferences_import_data_button"
        )

        if (PreferencesStreams.isImportRunning) {
            toast(R.string.import_in_progress)
            return
        }

        launchImportPicker()
    }

    private fun launchImportPicker() {
        if (PreferencesStreams.isImportRunning) {
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/json"))
        importLauncher.launch(intent)
    }

    private fun launchExportPicker() {
        if (PreferencesStreams.isExportRunning) {
            return
        }
        exportLauncher.launch(NotesExport.createDocumentIntent(this))
    }

    private fun launchExportUnsyncedPicker() {
        if (PreferencesStreams.isExportRunning) {
            return
        }
        exportUnsyncedLauncher.launch(NotesExport.createDocumentIntent(this))
    }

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

    private fun exportData(uri: Uri, unsyncedOnly: Boolean) {
        transfers.export(lifecycleScope, uri, unsyncedOnly, transferScreen)
    }

    private fun importData(uri: Uri) {
        val job = transfers.import(lifecycleScope, uri, transferScreen, importNotesJob)
        if (job == null) {
            toast(R.string.import_in_progress)
            return
        }
        importNotesJob = job
    }

    private fun showTransferMessage(message: SettingsTransfers.Message): Boolean {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return false
        }
        val retry = message.retry
        lifecycleScope.launch {
            // The newest message takes the place of the one showing instead of waiting behind it
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = message.text,
                actionLabel = retry?.let { getString(R.string.try_again) },
                duration = if (retry != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                retry?.let(::launchPicker)
            }
        }
        return true
    }

    private fun launchPicker(transfer: SettingsTransfers.Retry) = when (transfer) {
        SettingsTransfers.Retry.IMPORT -> launchImportPicker()
        SettingsTransfers.Retry.EXPORT -> launchExportPicker()
        SettingsTransfers.Retry.EXPORT_UNSYNCED -> launchExportUnsyncedPicker()
    }

    private fun sendLogs() {
        startActivity(
            ShareCompat.IntentBuilder(this)
                .setText(AppLog.get())
                .setType("text/plain")
                .createChooserIntent()
        )
    }

    private fun openInBrowser(url: String) {
        try {
            BrowserUtils.launchBrowserOrShowError(this, url)
        } catch (e: Exception) {
            toast(R.string.no_browser_available, Toast.LENGTH_LONG)
        }
    }

    private fun toast(@StringRes stringId: Int, length: Int = Toast.LENGTH_SHORT) {
        Toast.makeText(this, ContextCompat.getContextForLanguage(this).getString(stringId), length).show()
    }

    private class EmptyFragmentFactory : FragmentFactory() {
        override fun instantiate(classLoader: ClassLoader, className: String): Fragment = Fragment()
    }
}
