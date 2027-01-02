package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.automattic.simplenote.R
import com.automattic.simplenote.viewmodels.DeleteAccountUiState
import com.automattic.simplenote.viewmodels.SettingsDialog
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsUiState

internal object SettingsDialogTags {
    const val TEXT = "settings_dialog_text"
    const val CONFIRM = "settings_dialog_confirm"
    const val NEUTRAL = "settings_dialog_neutral"
    const val DISMISS = "settings_dialog_dismiss"
}

/**
 * The settings screen's dialogs. [SettingsUiState.openDialog] and [deleteAccount] say which one shows. A choice goes
 * back as a [SettingsEvent] and a button as a [SettingsAction]; nothing else happens here. Every message scrolls, so
 * all of it can be read at large font sizes.
 */
@Composable
internal fun SettingsDialogs(
    uiState: SettingsUiState,
    deleteAccount: DeleteAccountUiState,
    onEvent: (SettingsEvent) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    // Closing comes first: writing the theme restarts the screen at once
    fun choose(event: SettingsEvent) {
        onAction(SettingsAction.DialogDismissed)
        onEvent(event)
    }
    val dismiss = { onAction(SettingsAction.DialogDismissed) }

    when (uiState.openDialog) {
        SettingsDialog.SORT_ORDER -> ListDialog(
            title = R.string.sort_order,
            choices = SortOrderChoices,
            selected = uiState.sortOrder,
            onChoose = { choose(SettingsEvent.SortOrderChanged(it)) },
            onDismiss = dismiss,
        )
        SettingsDialog.THEME -> ListDialog(
            title = R.string.theme,
            choices = ThemeChoices,
            selected = uiState.theme,
            onChoose = { choose(SettingsEvent.ThemeChanged(it)) },
            onDismiss = dismiss,
        )
        SettingsDialog.FONT_SIZE -> ListDialog(
            title = R.string.font_size,
            choices = FontSizeChoices,
            selected = uiState.fontSize,
            onChoose = { choose(SettingsEvent.FontSizeChanged(it)) },
            onDismiss = dismiss,
        )
        SettingsDialog.UNSYNCED_NOTES -> UnsyncedNotesDialog(onAction)
        null -> Unit
    }

    DeleteAccountDialog(deleteAccount, onAction)
}

@Composable
private fun ListDialog(
    title: Int,
    choices: List<SettingsChoice>,
    selected: Int,
    onChoose: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    SettingsChoiceDialog(
        title = stringResource(title),
        options = choices.map { stringResource(it.label) },
        selectedIndex = choices.indexOfFirst { it.value == selected },
        onSelect = { onChoose(choices[it].value) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun UnsyncedNotesDialog(onAction: (SettingsAction) -> Unit) {
    fun close(action: SettingsAction) {
        onAction(SettingsAction.DialogDismissed)
        onAction(action)
    }
    MessageDialog(
        title = stringResource(R.string.unsynced_notes),
        onDismiss = { onAction(SettingsAction.DialogDismissed) },
        // Three buttons with long labels wrap; stacked, they would leave no height for the message in landscape
        buttons = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                DialogButton(R.string.cancel, SettingsDialogTags.DISMISS) {
                    onAction(SettingsAction.DialogDismissed)
                }
                DialogButton(R.string.export_unsynced_notes, SettingsDialogTags.NEUTRAL) {
                    close(SettingsAction.ExportUnsyncedNotesClicked)
                }
                DialogButton(
                    R.string.log_out_anyway,
                    SettingsDialogTags.CONFIRM,
                    color = MaterialTheme.colorScheme.error,
                ) {
                    close(SettingsAction.LogOutAnywayClicked)
                }
            }
        },
    ) {
        Text(stringResource(R.string.unsynced_notes_message))
    }
}

@Composable
private fun DeleteAccountDialog(state: DeleteAccountUiState, onAction: (SettingsAction) -> Unit) {
    val dismiss = { onAction(SettingsAction.DeleteAccountDismissed) }
    val retry = { onAction(SettingsAction.DeleteAccountRetryClicked) }
    when (state) {
        DeleteAccountUiState.Idle -> Unit
        is DeleteAccountUiState.Confirming -> MessageDialog(
            title = stringResource(R.string.delete_account),
            onDismiss = dismiss,
            buttons = {
                DialogButton(
                    R.string.delete_account,
                    SettingsDialogTags.CONFIRM,
                    color = MaterialTheme.colorScheme.error,
                ) {
                    onAction(SettingsAction.DeleteAccountConfirmed)
                }
            },
            dismissButton = { DialogButton(R.string.cancel, SettingsDialogTags.DISMISS, onClick = dismiss) },
        ) {
            Text(stringResource(R.string.delete_account_email_message, state.email))
        }
        DeleteAccountUiState.Submitting -> ProgressDialog()
        is DeleteAccountUiState.Success -> MessageDialog(
            title = stringResource(R.string.request_received),
            onDismiss = dismiss,
            buttons = { DialogButton(android.R.string.ok, SettingsDialogTags.CONFIRM, onClick = dismiss) },
        ) {
            Text(stringResource(R.string.account_deletion_message, state.email))
        }
        // A retry that fails opens a new dialog. The same one would show and announce nothing.
        is DeleteAccountUiState.Offline -> key(state.attempt) {
            RetryDialog(retry, dismiss) { Text(stringResource(R.string.simperium_dialog_message_network)) }
        }
        is DeleteAccountUiState.Error -> key(state.attempt) {
            RetryDialog(retry, dismiss, hasLink = true) { Text(errorMessage()) }
        }
    }
}

@Composable
private fun RetryDialog(
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    hasLink: Boolean = false,
    message: @Composable ColumnScope.() -> Unit,
) {
    MessageDialog(
        title = stringResource(R.string.error),
        onDismiss = onDismiss,
        buttons = { DialogButton(R.string.retry, SettingsDialogTags.CONFIRM, onClick = onRetry) },
        dismissButton = { DialogButton(R.string.cancel, SettingsDialogTags.DISMISS, onClick = onDismiss) },
        hasLink = hasLink,
        message = message,
    )
}

/** The support address in the message stays a link to write to it. */
@Composable
private fun errorMessage(): AnnotatedString {
    // The template's other places colored the address in the View dialog
    val html = String.format(
        stringResource(R.string.error_ocurred_message),
        stringResource(R.string.support_email),
        "",
        "",
        "",
        "",
    )
    val color = MaterialTheme.colorScheme.primary
    return remember(html, color) {
        val link = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        AnnotatedString.fromHtml(html, linkStyles = link)
    }
}

/** Waits for the delete request, so it can't be closed. */
@Composable
private fun ProgressDialog() {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(
                modifier = Modifier.verticalScroll(rememberScrollState()).testTag(SettingsDialogTags.TEXT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(32.dp).clearAndSetSemantics {})
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.requesting_message))
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
}

@Composable
private fun MessageDialog(
    title: String,
    onDismiss: () -> Unit,
    buttons: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    hasLink: Boolean = false,
    message: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).testTag(SettingsDialogTags.TEXT),
                content = message,
            )
        },
        confirmButton = buttons,
        dismissButton = dismissButton,
        // Under Robolectric, text with a link never finishes measuring in a window of the platform dialog width
        modifier = if (hasLink) Modifier.padding(horizontal = 24.dp, vertical = 16.dp) else Modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !hasLink),
    )
}

@Composable
private fun DialogButton(label: Int, tag: String, color: Color = Color.Unspecified, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag),
        colors = if (color == Color.Unspecified) {
            ButtonDefaults.textButtonColors()
        } else {
            ButtonDefaults.textButtonColors(contentColor = color)
        },
    ) {
        Text(stringResource(label))
    }
}
