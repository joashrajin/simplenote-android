package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R

/**
 * Says that an email is on its way. [message] and [support] are HTML. [resendSecondsLeft] counts down while the email
 * can't be sent again yet.
 */
@Composable
internal fun EmailSentScreen(
    message: String,
    support: String,
    isResendEnabled: Boolean,
    resendSecondsLeft: Int?,
    onResend: () -> Unit,
    onChangeEmail: () -> Unit,
) {
    AuthForm(centred = true) {
        Icon(
            painter = painterResource(R.drawable.ic_mail),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(72.dp),
            tint = LocalSimplenoteColors.current.emptyImage,
        )
        Text(
            text = AnnotatedString.fromHtml(message),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(AuthTags.SENT_MESSAGE),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
        )
        AuthButton(
            text = resendSecondsLeft
                ?.let { stringResource(R.string.confirmation_resend_email_cooldown, it) }
                ?: stringResource(R.string.confirmation_resend_email),
            enabled = isResendEnabled,
            onClick = onResend,
            modifier = Modifier.testTag(AuthTags.SENT_RESEND),
        )
        AuthTextButton(
            text = stringResource(R.string.confirmation_change_email),
            onClick = onChangeEmail,
            modifier = Modifier.testTag(AuthTags.SENT_CHANGE),
        )
        val linkStyles = TextLinkStyles(
            style = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline),
            // A link shows nothing of its own when a keyboard is on it.
            focusedStyle = SpanStyle(background = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
        )
        Text(
            text = AnnotatedString.fromHtml(support, linkStyles = linkStyles),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(AuthTags.SENT_SUPPORT),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
