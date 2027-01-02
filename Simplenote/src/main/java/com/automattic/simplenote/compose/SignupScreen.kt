package com.automattic.simplenote.compose

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.automattic.simplenote.R

@Composable
internal fun SignupScreen(
    email: TextFieldState,
    onSignUp: (email: String) -> Unit,
    onTermsClick: () -> Unit,
) {
    AuthForm {
        AuthEmailField(email, onSubmit = onSignUp, modifier = Modifier.testTag(AuthTags.EMAIL))
        AuthButton(
            text = stringResource(R.string.simperium_button_signup),
            enabled = isValidEmail(email.text),
            onClick = { onSignUp(email.emailAddress()) },
            modifier = Modifier.testTag(AuthTags.ACTION),
        )
        AuthLinkRow(R.string.simperium_footer_signup, onTermsClick, Modifier.testTag(AuthTags.LINK))
    }
}
