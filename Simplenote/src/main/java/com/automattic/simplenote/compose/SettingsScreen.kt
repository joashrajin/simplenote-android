package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
}

/**
 * Compose port of the settings screen, part 1: the Notes, Tags, Appearance and Editor sections in
 * preferences.xml order. It is stateless: it draws [uiState], sends value changes as
 * [SettingsEvent]s and row clicks as [SettingsAction]s. [appLanguage] is the App language summary
 * (AppLanguage.currentLanguageName), passed in because it lives in AppCompatDelegate, not in the
 * settings state.
 *
 * Insets: the hosting activity goes edge to edge through ThemedAppCompatActivity; the Scaffold
 * consumes [WindowInsets.safeDrawing], as StyleScreen and TagsScreen do.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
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
