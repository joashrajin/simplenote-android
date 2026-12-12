package com.automattic.simplenote.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsUiState

// Same title inset as StyleScreen, TagsScreen and CollaboratorsScreen, so the Compose top bars line up.
private val TitleKeylinePadding = 20.dp

/**
 * Rows of the settings screen that open a picker or another screen. The host shows the pickers
 * (still MaterialAlertDialogBuilder) and starts the screens; picked values come back to the view
 * model as [SettingsEvent]s.
 */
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

    /** Log in or log out: the host checks Simperium when the row is clicked, as PreferencesFragment did. */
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
}

/**
 * The passcode rows' state. The host reads it from the app lock (PasscodePreferenceFragmentCompat today) and reads it
 * again after the passcode screen returns and after a fingerprint change, since none of it lives in SettingsUiState.
 */
data class SettingsPasscodeState(
    val isPasscodeEnabled: Boolean,
    val fingerprint: SettingsFingerprintRow,
)

sealed interface SettingsFingerprintRow {
    /** No passcode, or no biometric hardware. */
    data object Hidden : SettingsFingerprintRow

    data class Available(val isChecked: Boolean) : SettingsFingerprintRow

    /** Visible, disabled and unchecked, with the "none enrolled" summary. */
    data object NoneEnrolled : SettingsFingerprintRow
}

/** Test tags, named after the preferences.xml keys the rows replace. */
internal object SettingsScreenTags {
    const val LIST = "settings_list"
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

/**
 * Compose port of the settings screen: the Notes, Tags, Appearance, Editor, Passcode Lock, Account,
 * Privacy and More sections in preferences.xml order. It is stateless: it draws [uiState] and
 * [passcode], sends value changes as [SettingsEvent]s and row clicks as [SettingsAction]s.
 * [appLanguage] is the App language summary (AppLanguage.currentLanguageName), passed in because it
 * lives in AppCompatDelegate, not in the settings state.
 *
 * Insets: the hosting activity goes edge to edge through ThemedAppCompatActivity; the Scaffold
 * consumes [WindowInsets.safeDrawing], as StyleScreen and TagsScreen do.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    passcode: SettingsPasscodeState,
    appLanguage: String,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
    onNavigateUp: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        // Every app style pins colorSurface to the window background the preference list showed.
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = { SettingsTopBar(onNavigateUp) },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(SettingsScreenTags.LIST),
            contentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection),
                top = innerPadding.calculateTopPadding(),
                end = innerPadding.calculateEndPadding(layoutDirection),
                bottom = innerPadding.calculateBottomPadding(),
            ),
        ) {
            item(key = "notes") { NotesSettingsSection(uiState, onEvent, onAction) }
            item(key = "tags") { TagsSettingsSection(uiState, onEvent) }
            item(key = "appearance") { AppearanceSettingsSection(uiState, appLanguage, onEvent, onAction) }
            item(key = "editor") { EditorSettingsSection(uiState, onEvent, onAction) }
            item(key = "passcode") { PasscodeSettingsSection(passcode, onAction) }
            item(key = "account") { AccountSettingsSection(uiState, onAction) }
            item(key = "privacy") { PrivacySettingsSection(uiState, onEvent, onAction) }
            item(key = "more") { MoreSettingsSection(onAction) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTopBar(onNavigateUp: () -> Unit) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.settings),
                modifier = Modifier.padding(start = TitleKeylinePadding),
            )
        },
        navigationIcon = {
            IconButton(onClick = onNavigateUp) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_left_24dp),
                    contentDescription = stringResource(androidx.appcompat.R.string.abc_action_bar_up_description),
                    tint = LocalSimplenoteColors.current.toolbarIcon,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            // The toolbar include drew on colorSurfaceContainerLow.
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

@Composable
internal fun NotesSettingsSection(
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
        ListValueRow(
            title = stringResource(R.string.sort_order),
            value = listEntry(
                entries = stringArrayResource(R.array.array_sort_order),
                entryValues = stringArrayResource(R.array.array_sort_order_values),
                value = uiState.sortOrder,
            ),
            onClick = { onAction(SettingsAction.SortOrderClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.SORT_ORDER),
        )
    }
}

@Composable
internal fun TagsSettingsSection(uiState: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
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
internal fun AppearanceSettingsSection(
    uiState: SettingsUiState,
    appLanguage: String,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    val themeEntries = stringArrayResource(R.array.array_theme_names)
    val themeValues = stringArrayResource(R.array.array_theme_values)
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.appearance))
        ListValueRow(
            title = stringResource(R.string.theme),
            // SafeThemeListPreference showed the default theme's name for a value with no entry.
            value = listEntry(themeEntries, themeValues, uiState.theme)
                ?: listEntry(themeEntries, themeValues, SettingsPrefsStore.DEFAULT_THEME)
                ?: themeEntries.first(),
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
internal fun EditorSettingsSection(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.editor))
        ListValueRow(
            title = stringResource(R.string.font_size),
            value = listEntry(
                entries = stringArrayResource(R.array.array_font_size),
                entryValues = stringArrayResource(R.array.array_font_size_values),
                value = uiState.fontSize,
            ),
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
internal fun PasscodeSettingsSection(passcode: SettingsPasscodeState, onAction: (SettingsAction) -> Unit) {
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
        if (passcode.isPasscodeEnabled && fingerprint != SettingsFingerprintRow.Hidden) {
            SettingsSwitchRow(
                title = stringResource(R.string.passcode_fingerprint_unlock),
                checked = fingerprint is SettingsFingerprintRow.Available && fingerprint.isChecked,
                enabled = fingerprint is SettingsFingerprintRow.Available,
                summary = if (fingerprint == SettingsFingerprintRow.NoneEnrolled) {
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
internal fun AccountSettingsSection(uiState: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = stringResource(R.string.account))
        SettingsActionRow(
            title = stringResource(if (uiState.isSignedIn) R.string.log_out else R.string.log_in),
            // androidx hid an empty summary.
            summary = uiState.accountEmail?.takeIf { it.isNotEmpty() },
            onClick = { onAction(SettingsAction.AuthenticateClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.AUTHENTICATE),
        )
        SettingsActionRow(
            title = stringResource(R.string.import_setting),
            onClick = { onAction(SettingsAction.ImportClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.IMPORT),
        )
        SettingsActionRow(
            title = stringResource(R.string.export_setting),
            onClick = { onAction(SettingsAction.ExportClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.EXPORT),
        )
        SettingsDestructiveRow(
            title = stringResource(R.string.delete_account),
            onClick = { onAction(SettingsAction.DeleteAccountClicked) },
            modifier = Modifier.testTag(SettingsScreenTags.DELETE_ACCOUNT),
        )
    }
}

@Composable
internal fun PrivacySettingsSection(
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
internal fun MoreSettingsSection(onAction: (SettingsAction) -> Unit) {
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
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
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

/**
 * A ListPreference row. A stored value with no entry had an empty summary, which androidx hides,
 * so that row shows its title alone.
 */
@Composable
private fun ListValueRow(title: String, value: String?, onClick: () -> Unit, modifier: Modifier) {
    if (value != null) {
        SettingsValueRow(title = title, value = value, onClick = onClick, modifier = modifier)
    } else {
        SettingsActionRow(title = title, onClick = onClick, modifier = modifier)
    }
}

/** The entry ListPreference shows for [value]: the one at the index of its entry value. */
internal fun listEntry(entries: Array<String>, entryValues: Array<String>, value: Int): String? =
    entries.getOrNull(entryValues.indexOf(value.toString()))
