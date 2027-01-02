package com.automattic.simplenote.compose

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.automattic.simplenote.R
import com.automattic.simplenote.viewmodels.AddCollaboratorViewModel

/**
 * Compose replacement for AddCollaboratorFragment: an email field with inline validation,
 * driven by [AddCollaboratorViewModel] through the hosting activity.
 *
 * The draft email and inline [errorRes] are hoisted into [AddCollaboratorViewModel]'s
 * SavedStateHandle-backed state so open dialogs survive configuration changes. Accept and the soft
 * keyboard Done action both trigger [onAddCollaborator] without dismissing; the ViewModel closes
 * the dialog only when the submission completes or is cancelled.
 */
@Composable
fun AddCollaboratorDialog(
    collaborator: String,
    @StringRes errorRes: Int?,
    onTextChanged: (String) -> Unit,
    onAddCollaborator: (String) -> Unit,
    onDismiss: () -> Unit,
    properties: DialogProperties = DialogProperties(securePolicy = SecureFlagPolicy.Inherit),
) {
    val focusRequester = remember { FocusRequester() }
    // A String value would put the cursor of a restored draft at its start.
    var field by remember { mutableStateOf(TextFieldValue(collaborator, TextRange(collaborator.length))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = properties,
        title = { Text(stringResource(R.string.add_collaborator)) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    val isTextChanged = it.text != field.text
                    field = it
                    if (isTextChanged) onTextChanged(it.text)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                label = { Text(stringResource(R.string.email_address)) },
                isError = errorRes != null,
                supportingText = errorRes?.let { error -> { Text(stringResource(error)) } },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onAddCollaborator(collaborator) },
                ),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onAddCollaborator(collaborator) }) {
                Text(stringResource(R.string.accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    // The fragment requested focus and raised the keyboard after a Handler delay; focusing the
    // field once the dialog is composed does the same without the timing hack.
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
}
