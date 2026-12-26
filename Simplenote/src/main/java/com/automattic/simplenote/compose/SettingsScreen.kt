package com.automattic.simplenote.compose

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.automattic.simplenote.viewmodels.DeleteAccountUiState
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsPasscodeState
import com.automattic.simplenote.viewmodels.SettingsUiState
import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

/** Taps that open something or answer a dialog. The screen only sends these; whoever hosts it acts on them. */
sealed interface SettingsAction {
    data object SortOrderClicked : SettingsAction

    data object ThemeClicked : SettingsAction

    data object StyleClicked : SettingsAction

    data object AppLanguageClicked : SettingsAction

    data object FontSizeClicked : SettingsAction

    data object PasscodeToggleClicked : SettingsAction

    data object ChangePasscodeClicked : SettingsAction

    /** The host passes this to the app lock, which may veto it; the switch follows [SettingsPasscodeState]. */
    data class FingerprintUnlockChanged(val enabled: Boolean) : SettingsAction

    /** Log in or log out, whichever applies when the row is tapped. */
    data object AuthenticateClicked : SettingsAction

    data object ImportClicked : SettingsAction

    data object ExportClicked : SettingsAction

    data object DeleteAccountClicked : SettingsAction

    /** The whole share analytics summary row, not only its link, opened the cookie policy. */
    data object CookiePolicyClicked : SettingsAction {
        const val URL = "https://automattic.com/cookies"
    }

    data object AboutClicked : SettingsAction

    data object HelpClicked : SettingsAction

    data object SendLogsClicked : SettingsAction

    data object WebsiteClicked : SettingsAction

    /** A list or unsynced-notes dialog closed, by a choice, a button or back. */
    data object DialogDismissed : SettingsAction

    data object LogOutAnywayClicked : SettingsAction

    data object ExportUnsyncedNotesClicked : SettingsAction

    data object DeleteAccountConfirmed : SettingsAction

    data object DeleteAccountRetryClicked : SettingsAction

    data object DeleteAccountDismissed : SettingsAction
}

/** Test tags, named after the preferences.xml keys the rows replace. */
internal object SettingsScreenTags {
    const val LIST = "settings_list"
    const val COLUMN = "settings_column"
    const val SNACKBAR = "settings_snackbar"
    const val CONDENSED_LIST = "pref_key_condensed_note_list"
    const val SORT_ORDER = "pref_key_sort_order"
    const val SORT_TAGS = "pref_key_sort_tags_alpha"
    const val THEME = "pref_key_theme"
    const val STYLE = "pref_key_style"
    const val APP_LANGUAGE = "pref_key_app_language"
    const val SUSTAINER_ICON = "pref_key_sustainer_icon"
    const val FONT_SIZE = "pref_key_font_size"
    const val DETECT_LINKS = "pref_key_detect_links"
    const val PASSCODE_TOGGLE = "turn_passcode_on_off"
    const val CHANGE_PASSCODE = "change_passcode"
    const val FINGERPRINT_UNLOCK = "fingerprint_unlock"
    const val AUTHENTICATE = "pref_key_authenticate"
    const val IMPORT = "pref_key_import"
    const val EXPORT = "pref_key_export"
    const val DELETE_ACCOUNT = "pref_key_delete_account"
    const val ANALYTICS = "pref_key_analytics_switch"
    const val COOKIE_POLICY = "pref_key_analytics_enabled_summary"
    const val ABOUT = "pref_key_about"
    const val HELP = "pref_key_help"
    const val SEND_LOGS = "pref_key_logs"
    const val WEBSITE = "pref_key_website"
}

/** A list value and the string that names it. */
internal data class SettingsChoice(val value: Int, @StringRes val label: Int)

internal val SortOrderChoices = listOf(
    SettingsChoice(PrefUtils.DATE_MODIFIED_DESCENDING, R.string.sort_newest_modified),
    SettingsChoice(PrefUtils.DATE_MODIFIED_ASCENDING, R.string.sort_oldest_modified),
    SettingsChoice(PrefUtils.DATE_CREATED_DESCENDING, R.string.sort_newest_created),
    SettingsChoice(PrefUtils.DATE_CREATED_ASCENDING, R.string.sort_oldest_created),
    SettingsChoice(PrefUtils.ALPHABETICAL_ASCENDING, R.string.sort_alphabetical),
    SettingsChoice(PrefUtils.ALPHABETICAL_DESCENDING, R.string.sort_alphabetical_reverse),
)

// Light, dark and system default, by their stored values
internal val ThemeChoices = listOf(
    SettingsChoice(0, R.string.theme_light),
    SettingsChoice(1, R.string.theme_dark),
    SettingsChoice(SettingsPrefsStore.DEFAULT_THEME, R.string.theme_system),
)

internal val FontSizeChoices = listOf(
    SettingsChoice(12, R.string.font_size_extra_small),
    SettingsChoice(14, R.string.font_size_small),
    SettingsChoice(16, R.string.font_size_normal),
    SettingsChoice(18, R.string.font_size_large),
    SettingsChoice(22, R.string.font_size_extra_large),
)

/**
 * Compose port of the settings screen: the Notes, Tags, Appearance, Editor, Passcode Lock, Account,
 * Privacy and More sections in preferences.xml order. It is stateless: it draws [uiState], sends value
 * changes as [SettingsEvent]s and row clicks as [SettingsAction]s. [appLanguage] is the App language
 * summary (AppLanguage.currentLanguageName), passed in because it lives in AppCompatDelegate, and
 * [deleteAccount] is DeleteAccountViewModel's state. [SettingsDialogs] draws the open dialog.
 *
 * Every row is composed, also the ones off screen. On large screens the rows keep to the content column.
 *
 * Insets: the hosting activity goes edge to edge through ThemedAppCompatActivity; the Scaffold
 * consumes [WindowInsets.safeDrawing], as StyleScreen and TagsScreen do.
 */
@Composable
internal fun SettingsScreen(
    uiState: SettingsUiState,
    appLanguage: String,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
    onNavigateUp: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    deleteAccount: DeleteAccountUiState = DeleteAccountUiState.Idle,
) {
    SettingsDialogs(uiState, deleteAccount, onEvent, onAction)
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        // Every app style pins colorSurface to the window background the preference list showed.
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = { SimplenoteTopAppBar(stringResource(R.string.settings), onNavigateUp) },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { Snackbar(it, Modifier.testTag(SettingsScreenTags.SNACKBAR)) }
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val bottomPadding = innerPadding.calculateBottomPadding()
        BringIntoViewAbove(bottomPadding) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Outside the scroll, so that a focused row can't stop behind the top bar
                    .padding(top = innerPadding.calculateTopPadding())
                    .testTag(SettingsScreenTags.LIST)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = innerPadding.calculateStartPadding(layoutDirection),
                        end = innerPadding.calculateEndPadding(layoutDirection),
                        bottom = bottomPadding,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .contentWidth(dimensionResource(R.dimen.content_width))
                        .testTag(SettingsScreenTags.COLUMN),
                ) {
                    NotesSettingsSection(uiState, onEvent, onAction)
                    TagsSettingsSection(uiState, onEvent)
                    AppearanceSettingsSection(uiState, appLanguage, onEvent, onAction)
                    EditorSettingsSection(uiState, onEvent, onAction)
                    PasscodeSettingsSection(uiState.passcode, onAction)
                    AccountSettingsSection(uiState, onAction)
                    PrivacySettingsSection(uiState, onEvent, onAction)
                    MoreSettingsSection(onAction)
                }
            }
        }
    }
}

/**
 * Rows draw behind the navigation bar, and this keeps one that is brought into view, as a focused row is, above
 * [bottom].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BringIntoViewAbove(bottom: Dp, content: @Composable () -> Unit) {
    val spec = LocalBringIntoViewSpec.current
    val bottomPx = with(LocalDensity.current) { bottom.toPx() }
    val above = remember(spec, bottomPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                spec.calculateScrollDistance(offset, size, containerSize - bottomPx)
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides above, content = content)
}

@Composable
private fun NotesSettingsSection(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.notes))
        SettingsSwitchRow(
            title = stringResource(R.string.condensed_note_list),
            checked = uiState.condensedList,
            onCheckedChange = { onEvent(SettingsEvent.CondensedListChanged(it)) },
            modifier = Modifier.testTag(SettingsScreenTags.CONDENSED_LIST),
        )
        SettingsActionRow(
            title = stringResource(R.string.sort_order),
            // A stored value with no entry had an empty summary, which androidx hid
            summary = SortOrderChoices.labelFor(uiState.sortOrder),
            onClick = { onAction(SettingsAction.SortOrderClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.SORT_ORDER),
        )
    }
}

@Composable
private fun TagsSettingsSection(uiState: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.tags))
        SettingsSwitchRow(
            title = stringResource(R.string.sort_tags_alphabetically),
            checked = uiState.sortTagsAlphabetically,
            onCheckedChange = { onEvent(SettingsEvent.SortTagsAlphabeticallyChanged(it)) },
            modifier = Modifier.testTag(SettingsScreenTags.SORT_TAGS),
        )
    }
}

@Composable
private fun AppearanceSettingsSection(
    uiState: SettingsUiState,
    appLanguage: String,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.appearance))
        SettingsActionRow(
            title = stringResource(R.string.theme),
            // SafeThemeListPreference showed the default theme's name for a value with no entry.
            summary = ThemeChoices.labelFor(uiState.theme) ?: stringResource(R.string.theme_system),
            onClick = { onAction(SettingsAction.ThemeClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.THEME),
        )
        SettingsValueRow(
            title = stringResource(R.string.style),
            value = PrefUtils.getStyleNameFromIndex(LocalContext.current, uiState.styleIndex),
            onClick = { onAction(SettingsAction.StyleClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.STYLE),
        )
        SettingsValueRow(
            title = stringResource(R.string.app_language),
            value = appLanguage,
            onClick = { onAction(SettingsAction.AppLanguageClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.APP_LANGUAGE),
        )
        if (uiState.showSustainerIcon) {
            SettingsSwitchRow(
                title = stringResource(R.string.sustainer_app_icon),
                checked = uiState.sustainerIcon,
                onCheckedChange = { onEvent(SettingsEvent.SustainerIconChanged(it)) },
                modifier = Modifier.testTag(SettingsScreenTags.SUSTAINER_ICON),
            )
        }
    }
}

@Composable
private fun EditorSettingsSection(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.editor))
        SettingsActionRow(
            title = stringResource(R.string.font_size),
            summary = FontSizeChoices.labelFor(uiState.fontSize),
            onClick = { onAction(SettingsAction.FontSizeClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.FONT_SIZE),
        )
        SettingsSwitchRow(
            title = stringResource(R.string.detect_links),
            checked = uiState.detectLinks,
            onCheckedChange = { onEvent(SettingsEvent.DetectLinksChanged(it)) },
            modifier = Modifier.testTag(SettingsScreenTags.DETECT_LINKS),
        )
    }
}

@Composable
private fun PasscodeSettingsSection(passcode: SettingsPasscodeState, onAction: (SettingsAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.passcode_preference_title))
        SettingsActionRow(
            title = stringResource(
                if (passcode.isPasscodeEnabled) R.string.passcode_turn_off else R.string.passcode_turn_on
            ),
            summary = stringResource(R.string.passcode_summary),
            onClick = { onAction(SettingsAction.PasscodeToggleClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.PASSCODE_TOGGLE),
        )
        SettingsActionRow(
            title = stringResource(R.string.passcode_change_passcode),
            enabled = passcode.isPasscodeEnabled,
            onClick = { onAction(SettingsAction.ChangePasscodeClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.CHANGE_PASSCODE),
        )
        val fingerprint = passcode.fingerprint
        if (passcode.isPasscodeEnabled && fingerprint != FingerprintRow.Hidden) {
            SettingsSwitchRow(
                title = stringResource(R.string.passcode_fingerprint_unlock),
                checked = fingerprint is FingerprintRow.Available && fingerprint.isChecked,
                enabled = fingerprint is FingerprintRow.Available,
                summary = if (fingerprint == FingerprintRow.NoneEnrolled) {
                    stringResource(R.string.passcode_fingerprint_none_enrolled)
                } else {
                    null
                },
                onCheckedChange = { onAction(SettingsAction.FingerprintUnlockChanged(it)) },
                modifier = Modifier.testTag(SettingsScreenTags.FINGERPRINT_UNLOCK),
            )
        }
    }
}

@Composable
private fun AccountSettingsSection(uiState: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.account))
        SettingsActionRow(
            title = stringResource(if (uiState.isSignedIn) R.string.log_out else R.string.log_in),
            // androidx hid an empty summary.
            summary = uiState.accountEmail?.takeIf { it.isNotEmpty() },
            onClick = { onAction(SettingsAction.AuthenticateClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.AUTHENTICATE),
        )
        TransferRow(
            title = stringResource(R.string.import_setting),
            isRunning = uiState.isImportRunning,
            idleSummary = stringResource(R.string.import_setting_summary),
            runningSummary = stringResource(R.string.import_in_progress_summary),
            onClick = { onAction(SettingsAction.ImportClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.IMPORT),
        )
        TransferRow(
            title = stringResource(R.string.export_setting),
            isRunning = uiState.isExportRunning,
            idleSummary = stringResource(R.string.export_setting_summary),
            runningSummary = stringResource(R.string.export_in_progress_summary),
            onClick = { onAction(SettingsAction.ExportClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.EXPORT),
        )
        if (uiState.isSignedIn) {
            SettingsDestructiveRow(
                title = stringResource(R.string.delete_account),
                onClick = { onAction(SettingsAction.DeleteAccountClicked) },
                modifier = Modifier.testTag(SettingsScreenTags.DELETE_ACCOUNT),
            )
        }
    }
}

@Composable
private fun PrivacySettingsSection(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.privacy))
        SettingsSwitchRow(
            title = stringResource(R.string.share_analytics),
            checked = uiState.analyticsEnabled,
            onCheckedChange = { onEvent(SettingsEvent.AnalyticsChanged(it)) },
            modifier = Modifier.testTag(SettingsScreenTags.ANALYTICS),
        )
        CookiePolicyRow(
            onClick = { onAction(SettingsAction.CookiePolicyClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.COOKIE_POLICY),
        )
    }
}

@Composable
private fun MoreSettingsSection(onAction: (SettingsAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.more))
        SettingsActionRow(
            title = stringResource(R.string.about),
            onClick = { onAction(SettingsAction.AboutClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.ABOUT),
        )
        SettingsActionRow(
            title = stringResource(R.string.settings_item_get_help),
            onClick = { onAction(SettingsAction.HelpClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.HELP),
        )
        SettingsActionRow(
            title = stringResource(R.string.send_logs),
            onClick = { onAction(SettingsAction.SendLogsClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.SEND_LOGS),
        )
        SettingsActionRow(
            title = stringResource(R.string.website),
            onClick = { onAction(SettingsAction.WebsiteClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.WEBSITE),
        )
    }
}

/**
 * The share analytics summary: a title-less row whose "Learn more" was a link. The whole row opened the cookie policy
 * through its preference intent, so the whole row is the button here and the link is only styled as one.
 */
@Composable
private fun CookiePolicyRow(onClick: () -> Unit, modifier: Modifier) {
    val linkColor = MaterialTheme.colorScheme.primary
    val summary = cookiePolicySummary(
        template = stringResource(R.string.share_analytics_summary),
        linkStyle = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
    )
    Text(
        text = summary,
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = RowMinHeight)
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** share_analytics_summary with its %1$s and %2$s link markers replaced by [linkStyle] around the link text. */
internal fun cookiePolicySummary(template: String, linkStyle: SpanStyle): AnnotatedString {
    val start = template.indexOf(LINK_START)
    val end = template.indexOf(LINK_END)
    if (start < 0 || end < start) {
        return AnnotatedString(template.replace(LINK_START, "").replace(LINK_END, ""))
    }
    return buildAnnotatedString {
        append(template.substring(0, start))
        withStyle(linkStyle) { append(template.substring(start + LINK_START.length, end)) }
        append(template.substring(end + LINK_END.length))
    }
}

private const val LINK_START = "%1\$s"
private const val LINK_END = "%2\$s"

/** An import or export row, which can't be tapped while its work runs. */
@Composable
private fun TransferRow(
    title: String,
    isRunning: Boolean,
    idleSummary: String,
    runningSummary: String,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    if (isRunning) {
        SettingsProgressRow(title = title, summary = runningSummary, modifier = modifier)
    } else {
        SettingsActionRow(title = title, summary = idleSummary, onClick = onClick, modifier = modifier)
    }
}

@Composable
private fun List<SettingsChoice>.labelFor(value: Int): String? =
    firstOrNull { it.value == value }?.let { stringResource(it.label) }
