package com.automattic.simplenote.compose

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.automattic.simplenote.R

internal object InfoSheetTags {
    const val ROW = "info_row"
    const val REFERENCE = "info_reference"
}

@Immutable
internal data class InfoSheetState(
    /** Null hides the sync row. */
    val synced: String? = null,
    val modified: String = "",
    val created: String = "",
    val words: String = "",
    val characters: String = "",
    val references: List<InfoReference> = emptyList(),
)

/** A note that links to the one the sheet is about. */
@Immutable
internal data class InfoReference(val key: String, val title: String, val summary: String)

@Composable
internal fun InfoSheet(state: InfoSheetState, onReference: (String) -> Unit) {
    SheetColumn {
        state.synced?.let { InfoRow(stringResource(R.string.synced), it) }
        InfoRow(stringResource(R.string.modified), state.modified)
        InfoRow(stringResource(R.string.created), state.created)
        InfoRow(stringResource(R.string.words), state.words)
        InfoRow(stringResource(R.string.characters), state.characters)

        if (state.references.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsCategoryHeader(title = stringResource(R.string.references))
            state.references.forEach { reference ->
                SettingsActionRow(
                    title = reference.title,
                    summary = reference.summary,
                    onClick = { onReference(reference.key) },
                    modifier = Modifier.testTag(InfoSheetTags.REFERENCE),
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    SheetValueRow(label = label, value = value, modifier = Modifier.testTag(InfoSheetTags.ROW))
}
