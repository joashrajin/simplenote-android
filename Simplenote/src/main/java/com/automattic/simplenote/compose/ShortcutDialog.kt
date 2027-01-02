package com.automattic.simplenote.compose

import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.automattic.simplenote.R
import com.automattic.simplenote.ShortcutDialogFragment

internal object ShortcutDialogTags {
    const val LIST = "shortcut_dialog_list"
    const val ROW = "shortcut_dialog_row"
    const val OK = "shortcut_dialog_ok"
}

@Composable
internal fun ShortcutDialog(
    mode: ShortcutDialogFragment.Mode,
    onDismiss: () -> Unit,
) {
    val shortcuts = ShortcutDialogFragment.getShortcuts(mode)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.action),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .testTag(ShortcutDialogTags.LIST),
            ) {
                shortcuts.forEach { entry ->
                    ShortcutRow(entry)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ShortcutDialogTags.OK),
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutRow(entry: ShortcutDialogFragment.ShortcutEntry) {
    val label = stringResource(entry.labelRes)
    val keys = shortcutKeyLabels(entry).map { stringResource(it) }
    val description = (listOf(label) + keys).joinToString(separator = " ")
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp)
            .testTag(ShortcutDialogTags.ROW)
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(end = 16.dp),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            keys.forEach { key ->
                ShortcutKey(key)
            }
        }
    }
}

@Composable
private fun ShortcutKey(label: String) {
    Text(
        text = label.uppercase(),
        modifier = Modifier
            .widthIn(min = 28.dp)
            .heightIn(min = 32.dp)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(4.dp),
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.onSurface,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )
}

@StringRes
internal fun shortcutKeyLabels(entry: ShortcutDialogFragment.ShortcutEntry): List<Int> = buildList {
    if (entry.modifiers and KeyEvent.META_CTRL_ON != 0) {
        add(R.string.key_multiple_ctrl)
    }
    if (entry.modifiers and KeyEvent.META_SHIFT_ON != 0) {
        add(R.string.key_multiple_shift)
    }
    add(letterKeyLabel(entry.keyCode))
}

@StringRes
private fun letterKeyLabel(keyCode: Int): Int = when (keyCode) {
    KeyEvent.KEYCODE_C -> R.string.key_single_c
    KeyEvent.KEYCODE_F -> R.string.key_single_f
    KeyEvent.KEYCODE_H -> R.string.key_single_h
    KeyEvent.KEYCODE_I -> R.string.key_single_i
    KeyEvent.KEYCODE_L -> R.string.key_single_l
    KeyEvent.KEYCODE_P -> R.string.key_single_p
    KeyEvent.KEYCODE_S -> R.string.key_single_s
    KeyEvent.KEYCODE_Z -> R.string.key_single_z
    else -> error("No shortcut key label for keyCode $keyCode")
}
