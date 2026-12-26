package com.automattic.simplenote.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R

/*
 * Shared rows for the Compose settings screen, one per androidx.preference row type it replaces:
 * PreferenceCategory -> [SettingsCategoryHeader], Preference -> [SettingsActionRow],
 * ListPreference -> [SettingsValueRow], SwitchPreferenceCompat -> [SettingsSwitchRow], the red delete-account
 * Preference -> [SettingsDestructiveRow], a running import or export -> [SettingsProgressRow] and a
 * ListPreference's dialog -> [SettingsChoiceDialog]. None of them holds state: the screen owns the values.
 *
 * Every row expects to be composed inside [SimplenoteTheme].
 */

internal val RowHorizontalPadding = 16.dp
internal val RowVerticalPadding = 12.dp
internal val RowMinHeight = 56.dp

@Composable
fun SettingsCategoryHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = RowHorizontalPadding, end = RowHorizontalPadding, top = 24.dp, bottom = 8.dp)
            .semantics { heading() },
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
    )
}

/** A row that opens something: another screen, a link, a share sheet or a confirmation. */
@Composable
fun SettingsActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        enabled = enabled,
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        leading = leading,
    )
}

/** A row that shows the current choice of a list, such as sort order or theme; [onClick] opens the picker. */
@Composable
fun SettingsValueRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SettingsActionRow(title = title, onClick = onClick, modifier = modifier, summary = value, enabled = enabled)
}

/** The whole row toggles, like SwitchPreferenceCompat; the switch itself only shows the state. */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = {
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        },
    )
}

/** The delete-account row: same layout as [SettingsActionRow], in the red the XML row uses. */
@Composable
fun SettingsDestructiveRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        enabled = enabled,
        titleColor = colorResource(R.color.text_button_red),
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    )
}

/** A row for work that is running: it can't be tapped, and its summary says what is going on. */
@Composable
fun SettingsProgressRow(title: String, summary: String, modifier: Modifier = Modifier) {
    SettingsRowLayout(
        title = title,
        summary = summary,
        enabled = false,
        summaryColor = MaterialTheme.colorScheme.primary,
        modifier = modifier.clickable(enabled = false, role = Role.Button, onClick = {}),
        trailing = {
            // The summary already says what is running, so TalkBack skips the spinner
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp).clearAndSetSemantics {},
                strokeWidth = 2.dp,
            )
        },
    )
}

/** One of [options], by radio button. Tapping a row chooses it; the only button is Cancel. */
@Composable
internal fun SettingsChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    // In a short window the selected row can start below the visible part
    val selectedRow = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        // The dialog's window has not laid the rows out yet on the first composition
        withFrameNanos { }
        selectedRow.bringIntoView()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .testTag(SettingsDialogTags.TEXT)
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                options.forEachIndexed { index, option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (index == selectedIndex) {
                                    Modifier.bringIntoViewRequester(selectedRow)
                                } else {
                                    Modifier
                                },
                            )
                            .selectable(
                                selected = index == selectedIndex,
                                role = Role.RadioButton,
                                onClick = { onSelect(index) },
                            )
                            .heightIn(min = 48.dp)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = index == selectedIndex, onClick = null)
                        Spacer(modifier = Modifier.width(RowHorizontalPadding))
                        Text(
                            text = option,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun SettingsRowLayout(
    title: String,
    summary: String?,
    enabled: Boolean,
    modifier: Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    summaryColor: Color? = null,
    trailing: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val contentAlpha = if (enabled) 1f else DisabledAlpha
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(RowHorizontalPadding))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = titleColor.copy(alpha = titleColor.alpha * contentAlpha),
                style = MaterialTheme.typography.bodyLarge,
            )
            if (!summary.isNullOrBlank()) {
                val idleColor = MaterialTheme.colorScheme.onSurfaceVariant
                Text(
                    text = summary,
                    color = summaryColor ?: idleColor.copy(alpha = idleColor.alpha * contentAlpha),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(RowHorizontalPadding))
            trailing()
        }
    }
}

// Material 3's disabled content opacity.
private const val DisabledAlpha = 0.38f
