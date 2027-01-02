package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.automattic.simplenote.R

/** The first login step. [restoredNotesNotice] says what logging in does to notes that wait for their account. */
@Composable
internal fun SignInScreen(
    email: TextFieldState,
    restoredNotesNotice: String?,
    onLogIn: (email: String) -> Unit,
    onLogInManually: (email: String) -> Unit,
    onLogInWithWordPress: () -> Unit,
) {
    AuthForm {
        if (restoredNotesNotice != null) {
            Text(
                text = restoredNotesNotice,
                modifier = Modifier.testTag(AuthTags.NOTICE),
                // The size the landing screen gives the same warning.
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, lineHeight = 28.sp),
            )
        }
        AuthEmailField(email, onSubmit = onLogIn, modifier = Modifier.testTag(AuthTags.EMAIL))
        AuthButton(
            text = stringResource(R.string.magic_link_login),
            enabled = isValidEmail(email.text),
            onClick = { onLogIn(email.emailAddress()) },
            modifier = Modifier.testTag(AuthTags.ACTION),
        )
        AuthLinkRow(
            textRes = R.string.signin_login_with_email_manually,
            onClick = { onLogInManually(email.emailAddress()) },
            modifier = Modifier.testTag(AuthTags.LINK),
        )
        OrDivider()
        OutlinedButton(
            onClick = onLogInWithWordPress,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(AuthTags.WORDPRESS),
            // The default label is grey, which reads as disabled next to the disabled email button.
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Text(stringResource(R.string.simperium_button_login_other), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun OrDivider() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            text = stringResource(R.string.magic_link_login_with_wordpress_or_break),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}
