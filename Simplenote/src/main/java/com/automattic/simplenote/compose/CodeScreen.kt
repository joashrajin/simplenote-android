package com.automattic.simplenote.compose

import android.text.InputType
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.maxTextLength
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.core.text.htmlEncode
import com.automattic.simplenote.R
import kotlinx.coroutines.flow.drop

private const val CODE_LENGTH = 6

/**
 * The second login step, for the code that was emailed to [email]. [resendSecondsLeft] counts down while another
 * code can't be asked for yet.
 */
@Composable
internal fun CodeScreen(
    email: String,
    code: TextFieldState,
    error: String?,
    isResendEnabled: Boolean,
    resendSecondsLeft: Int?,
    onCodeChanged: () -> Unit,
    onLogIn: (code: String) -> Unit,
    onResend: () -> Unit,
    onLogInWithPassword: () -> Unit,
) {
    val currentOnCodeChanged by rememberUpdatedState(onCodeChanged)
    LaunchedEffect(code) {
        snapshotFlow { code.text.toString() }.drop(1).collect { currentOnCodeChanged() }
    }
    AuthForm {
        Text(
            text = AnnotatedString.fromHtml(
                stringResource(R.string.magic_link_confirm_code_message, "<br/><b>${email.htmlEncode()}</b>"),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(AuthTags.CODE_MESSAGE),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
        )
        CodeField(code, error)
        AuthButton(
            text = stringResource(R.string.login_screen_title),
            enabled = code.text.length >= CODE_LENGTH,
            onClick = { onLogIn(code.text.toString()) },
            modifier = Modifier.testTag(AuthTags.CODE_LOG_IN),
        )
        AuthTextButton(
            text = resendSecondsLeft
                ?.let { stringResource(R.string.magic_link_resend_code_cooldown, it) }
                ?: stringResource(R.string.magic_link_resend_code),
            enabled = isResendEnabled,
            onClick = onResend,
            modifier = Modifier.testTag(AuthTags.CODE_RESEND),
        )
        Text(
            text = stringResource(R.string.magic_link_resend_code_helper),
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
        )
        OrDivider()
        AuthTextButton(
            text = stringResource(R.string.magic_link_confirm_code_enter_pass_label),
            onClick = onLogInWithPassword,
            modifier = Modifier.testTag(AuthTags.CODE_PASSWORD),
        )
    }
}

@Composable
private fun CodeField(code: TextFieldState, error: String?) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    RestoredFocus { restoredFocus ->
        WithoutSuggestions {
            OutlinedTextField(
                state = code,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(restoredFocus)
                    // Below a disabled button is "Resend code", which the next Enter would press.
                    .enterGoesDown(focusManager, keyboard) { code.text.length >= CODE_LENGTH }
                    .testTag(AuthTags.CODE)
                    .semantics {
                        contentType = ContentType.SmsOtpCode
                        if (error != null) error(error)
                    },
                label = { Text(stringResource(R.string.magic_link_code_hint)) },
                isError = error != null,
                trailingIcon = error?.let {
                    { Icon(painterResource(R.drawable.ic_warning_24dp), contentDescription = null) }
                },
                // The line is there without an error too, so that nothing moves when one shows. It is full width, so
                // that a screen reader has it then as well and is told when it changes.
                supportingText = {
                    Text(
                        text = error.orEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                inputTransformation = CodeInput,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
            )
        }
    }
}

/** A code is no word, so the keyboard should suggest nothing, which [KeyboardOptions] can't ask for. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WithoutSuggestions(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            nextHandler.startInputMethod(
                PlatformTextInputMethodRequest { info ->
                    request.createInputConnection(info).also {
                        info.inputType = info.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                },
            )
        },
        content = content,
    )
}

/**
 * Takes six ASCII letters and digits. A code copied out of an email often brings a space or a line break, which is
 * trimmed before the length is counted.
 */
@OptIn(ExperimentalFoundationApi::class)
private object CodeInput : InputTransformation {
    override fun SemanticsPropertyReceiver.applySemantics() {
        maxTextLength = CODE_LENGTH
    }

    override fun TextFieldBuffer.transformInput() {
        // From the last change, so that the ranges of the ones before it stay true.
        for (index in changes.changeCount - 1 downTo 0) {
            val range = changes.getRange(index)
            val added = asCharSequence().substring(range.min, range.max)
            val room = CODE_LENGTH - (length - added.length)
            val kept = added.trim { it.isWhitespace() || Character.isSpaceChar(it) }
                .take(room.coerceAtLeast(0))
                .filter { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }
            if (kept.length < added.length) {
                replace(range.min, range.max, kept)
            }
        }
    }
}
