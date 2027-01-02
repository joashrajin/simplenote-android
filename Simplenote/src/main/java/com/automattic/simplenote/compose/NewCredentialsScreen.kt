package com.automattic.simplenote.compose

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.fillableData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.core.text.htmlEncode
import com.automattic.simplenote.R

private const val STATE_EMAIL = "STATE_EMAIL"
private const val STATE_EMAIL_SELECTION = "STATE_EMAIL_SELECTION"
private const val STATE_EMAIL_MARKED = "STATE_EMAIL_MARKED"
private const val STATE_EMAIL_REVEALED = "STATE_EMAIL_FIELD_REVEALED"
private const val STATE_PASSWORD = "STATE_PASSWORD"
private const val STATE_PASSWORD_SELECTION = "STATE_PASSWORD_SELECTION"
private const val STATE_PASSWORD_MARKED = "STATE_PASSWORD_MARKED"
private const val STATE_PASSWORD_SHOWN = "STATE_PASSWORD_SHOWN"
private const val HIDDEN_LETTER = "\u2022"

/**
 * The fields of the password screen and how they are shown. The activity keeps them, so they are there before the
 * screen is drawn, and saves them.
 */
internal class CredentialsForm {
    val email = TextFieldState()
    val password = TextFieldState()

    /** A marked field says what is wrong with it, for as long as something is. */
    var isEmailMarked by mutableStateOf(false)
    var isPasswordMarked by mutableStateOf(false)
    var isPasswordShown by mutableStateOf(false)

    /** True once the address that was only named has been asked to be changed. */
    var isEmailRevealed by mutableStateOf(false)

    fun save(outState: Bundle) {
        outState.putString(STATE_EMAIL, email.text.toString())
        outState.putIntArray(STATE_EMAIL_SELECTION, intArrayOf(email.selection.start, email.selection.end))
        outState.putBoolean(STATE_EMAIL_MARKED, isEmailMarked)
        outState.putBoolean(STATE_EMAIL_REVEALED, isEmailRevealed)
        outState.putString(STATE_PASSWORD, password.text.toString())
        outState.putIntArray(STATE_PASSWORD_SELECTION, intArrayOf(password.selection.start, password.selection.end))
        outState.putBoolean(STATE_PASSWORD_MARKED, isPasswordMarked)
        outState.putBoolean(STATE_PASSWORD_SHOWN, isPasswordShown)
    }

    fun restore(savedState: Bundle) {
        email.restore(savedState.getString(STATE_EMAIL, ""), savedState.getIntArray(STATE_EMAIL_SELECTION))
        isEmailMarked = savedState.getBoolean(STATE_EMAIL_MARKED)
        isEmailRevealed = savedState.getBoolean(STATE_EMAIL_REVEALED)
        password.restore(savedState.getString(STATE_PASSWORD, ""), savedState.getIntArray(STATE_PASSWORD_SELECTION))
        isPasswordMarked = savedState.getBoolean(STATE_PASSWORD_MARKED)
        isPasswordShown = savedState.getBoolean(STATE_PASSWORD_SHOWN)
    }

    private fun TextFieldState.restore(text: String, saved: IntArray?) = edit {
        replace(0, length, text)
        val (start, end) = saved ?: intArrayOf(text.length, text.length)
        selection = TextRange(start, end)
    }
}

/**
 * Logging in, or signing up, with a password. While [accountEmail] is given, the screen names that address in place of
 * the email field, until it is asked to be changed.
 */
@Composable
internal fun NewCredentialsScreen(
    form: CredentialsForm,
    isLogin: Boolean,
    minimumPasswordLength: Int,
    accountEmail: String?,
    onNavigateBack: () -> Unit,
    onSubmit: () -> Unit,
    onFooterClick: () -> Unit,
) {
    val title = stringResource(if (isLogin) R.string.simperium_button_login else R.string.simperium_button_signup)
    val isEmailValid = { isValidEmail(form.email.text) }
    val isPasswordLongEnough = { form.password.text.length >= minimumPasswordLength }
    val emailFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    var isChangingEmail by remember { mutableStateOf(false) }
    val isEmailShown = accountEmail == null || form.isEmailRevealed

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { SimplenoteTopAppBar(title = title, onNavigateBack = onNavigateBack) },
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            AuthForm {
                if (isEmailShown) {
                    EmailField(
                        form = form,
                        focusRequester = emailFocus,
                        onNext = { passwordFocus.requestFocus() },
                    )
                } else {
                    AccountEmail(
                        email = accountEmail.orEmpty(),
                        onChange = {
                            form.isEmailRevealed = true
                            isChangingEmail = true
                        },
                    )
                }
                PasswordField(
                    form = form,
                    isLogin = isLogin,
                    minimumLength = minimumPasswordLength,
                    focusRequester = passwordFocus,
                    canSubmit = { isEmailValid() && isPasswordLongEnough() },
                    onSubmit = onSubmit,
                    onRejected = {
                        form.isEmailMarked = !isEmailValid()
                        form.isPasswordMarked = !isPasswordLongEnough()
                    },
                )
                AuthButton(
                    text = title,
                    enabled = isEmailValid() && isPasswordLongEnough(),
                    onClick = onSubmit,
                    modifier = Modifier.testTag(AuthTags.ACTION),
                )
                AuthLinkRow(
                    textRes = if (isLogin) R.string.simperium_footer_login else R.string.simperium_footer_signup,
                    onClick = onFooterClick,
                    modifier = Modifier.testTag(AuthTags.LINK),
                )
            }
        }
    }

    if (isChangingEmail) {
        LaunchedEffect(Unit) {
            emailFocus.requestFocus()
            // The password was left by this, not by anyone going on from it.
            if (form.password.text.isEmpty()) {
                form.isPasswordMarked = false
            }
            isChangingEmail = false
        }
    }
}

@Composable
private fun AccountEmail(email: String, onChange: () -> Unit) {
    Text(
        text = AnnotatedString.fromHtml(
            stringResource(R.string.login_with_password_message, "<b>${email.htmlEncode()}</b>"),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(AuthTags.ACCOUNT_MESSAGE)
            // There is nothing to fill here, but a password manager can read whose password it is about to save.
            .semantics {
                contentType = ContentType.EmailAddress
                contentDataType = ContentDataType.Text
                FillableData.createFromText(email)?.let { fillableData = it }
            },
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
    )
    AuthTextButton(
        text = stringResource(R.string.fullscreen_review_account_button_secondary),
        onClick = onChange,
        modifier = Modifier.testTag(AuthTags.ACCOUNT_CHANGE),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmailField(form: CredentialsForm, focusRequester: FocusRequester, onNext: () -> Unit) {
    val error = if (form.isEmailMarked && !isValidEmail(form.email.text)) {
        stringResource(R.string.simperium_error_email)
    } else {
        null
    }
    val clearsError = remember(form) {
        InputTransformation { if (changes.changeCount > 0) form.isEmailMarked = false }
    }
    var hadFocus by remember { mutableStateOf(false) }
    RestoredFocus { restoredFocus ->
        OutlinedTextField(
            state = form.email,
            modifier = Modifier
                .fillMaxWidth()
                .then(restoredFocus)
                .focusRequester(focusRequester)
                .onFocusChanged {
                    // Only a change counts: the field reports that it has no focus as soon as it is attached.
                    if (it.hasFocus != hadFocus) {
                        hadFocus = it.hasFocus
                        form.isEmailMarked = !hadFocus && !isValidEmail(form.email.text)
                    }
                }
                .onEnterKey(action = onNext)
                .testTag(AuthTags.EMAIL)
                .semantics {
                    contentType = ContentType.EmailAddress
                    if (error != null) error(error)
                },
            label = { Text(stringResource(R.string.simperium_hint_email)) },
            isError = error != null,
            trailingIcon = error?.let { { FieldErrorIcon() } },
            supportingText = { FieldError(error) },
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = clearsError,
            onKeyboardAction = KeyboardActionHandler { onNext() },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
            ),
        )
    }
}

/**
 * Done sends what can be sent and otherwise marks what can't. Enter on a hardware keyboard goes on to the button, as
 * on the other screens on the way to an account.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PasswordField(
    form: CredentialsForm,
    isLogin: Boolean,
    minimumLength: Int,
    focusRequester: FocusRequester,
    canSubmit: () -> Boolean,
    onSubmit: () -> Unit,
    onRejected: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val error = if (form.isPasswordMarked && form.password.text.length < minimumLength) {
        stringResource(R.string.simperium_error_password)
    } else {
        null
    }
    val clearsError = remember(form) {
        InputTransformation { if (changes.changeCount > 0) form.isPasswordMarked = false }
    }
    var hadFocus by remember { mutableStateOf(false) }
    var isTextFocused by remember { mutableStateOf(false) }
    val length = form.password.text.length
    RestoredFocus { restoredFocus ->
        OutlinedSecureTextField(
            state = form.password,
            modifier = Modifier
                .fillMaxWidth()
                .then(restoredFocus)
                .focusRequester(focusRequester)
                .onFocusChanged {
                    isTextFocused = it.isFocused
                    if (it.hasFocus != hadFocus) {
                        hadFocus = it.hasFocus
                        form.isPasswordMarked = !hadFocus && form.password.text.length < minimumLength
                    }
                }
                .onEnterKey(isForField = { isTextFocused }) {
                    if (!canSubmit()) {
                        onRejected()
                        keyboard?.hide()
                    } else if (!focusManager.moveFocusDown()) {
                        keyboard?.hide()
                    }
                }
                .testTag(AuthTags.PASSWORD)
                .semantics {
                    contentType = if (isLogin) ContentType.Password else ContentType.NewPassword
                    // A secure field gives accessibility services the password itself, also while it shows dots.
                    if (!form.isPasswordShown) editableText = AnnotatedString(HIDDEN_LETTER.repeat(length))
                    if (error != null) error(error)
                },
            label = { Text(stringResource(R.string.simperium_hint_password)) },
            isError = error != null,
            trailingIcon = { PasswordToggle(form) },
            supportingText = { FieldError(error) },
            inputTransformation = clearsError,
            textObfuscationMode = if (form.isPasswordShown) {
                TextObfuscationMode.Visible
            } else {
                TextObfuscationMode.RevealLastTyped
            },
            onKeyboardAction = KeyboardActionHandler { performDefaultAction ->
                if (canSubmit()) {
                    performDefaultAction()
                    onSubmit()
                } else {
                    onRejected()
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
        )
    }
}

// The library's own words for its password toggle, which it translates. A string of ours would not be, at first.
@SuppressLint("PrivateResource")
@Composable
private fun PasswordToggle(form: CredentialsForm) {
    IconToggleButton(
        checked = form.isPasswordShown,
        onCheckedChange = { form.isPasswordShown = it },
        modifier = Modifier.testTag(AuthTags.PASSWORD_TOGGLE),
    ) {
        Icon(
            painter = painterResource(
                if (form.isPasswordShown) R.drawable.ic_visibility_off_24dp else R.drawable.ic_visibility_24dp,
            ),
            contentDescription = stringResource(
                com.google.android.material.R.string.password_toggle_content_description,
            ),
        )
    }
}
