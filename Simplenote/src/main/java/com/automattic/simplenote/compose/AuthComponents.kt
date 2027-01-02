package com.automattic.simplenote.compose

import android.content.res.Configuration
import android.util.Patterns
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.automattic.simplenote.R

/** Test tags, which are also the resource ids that UiAutomator sees. */
internal object AuthTags {
    const val EMAIL = "input_email"
    const val ACTION = "auth_action"
    const val LINK = "auth_link"
    const val NOTICE = "restored_notes_notice"
    const val WORDPRESS = "auth_wordpress"
    const val SENT_MESSAGE = "email_confirmation_text"
    const val SENT_RESEND = "resend_email_button"
    const val SENT_CHANGE = "change_email_button"
    const val SENT_SUPPORT = "support_text"
    const val CODE_MESSAGE = "magic_link_enter_code_message"
    const val CODE = "confirmation_code_textfield"
    const val CODE_LOG_IN = "confirmation_code_button"
    const val CODE_RESEND = "resend_code_button"
    const val CODE_PASSWORD = "login_with_password_button"
    const val PASSWORD = "input_password"
    const val PASSWORD_TOGGLE = "password_toggle"
    const val ACCOUNT_MESSAGE = "login_with_password_email_message"
    const val ACCOUNT_CHANGE = "login_with_password_change_email"
}

private const val LINK_START = "\u0001"
private const val LINK_END = "\u0002"

private const val NOT_FOCUSED = 0
private const val FOCUSED = 1
private const val FOCUSED_WITH_KEYBOARD = 2

internal fun isValidEmail(text: CharSequence): Boolean = Patterns.EMAIL_ADDRESS.matcher(text.trim()).matches()

/** The address as it is sent: without the spaces that a paste or a keyboard suggestion can leave around it. */
internal fun TextFieldState.emailAddress(): String = text.toString().trim()

/**
 * The column of the screens on the way to an account. It scrolls, and on large screens it keeps to the content column.
 * A [centred] one is also in the middle of the height that it doesn't fill.
 *
 * Insets: the hosting activity pads its fragment container for the system bars and the keyboard.
 */
@Composable
internal fun AuthForm(centred: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val contentWidth = dimensionResource(R.dimen.content_width)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = if (centred) Arrangement.Center else Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .contentWidth(contentWidth)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** [onSubmit] gets the address when the keyboard's Done is pressed on a valid one. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AuthEmailField(state: TextFieldState, onSubmit: (email: String) -> Unit, modifier: Modifier = Modifier) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // An address that Done could not send is marked until it is edited. Losing the focus does not mark it: the field
    // reports that it has none as soon as it is attached.
    var rejected by rememberSaveable { mutableStateOf(false) }
    val clearsError = remember { InputTransformation { if (changes.changeCount > 0) rejected = false } }
    // Undo changes the text without an edit that clears the mark, so a valid address is never shown as wrong.
    val error = if (rejected && !isValidEmail(state.text)) stringResource(R.string.simperium_error_email) else null
    RestoredFocus { restoredFocus ->
        OutlinedTextField(
            state = state,
            modifier = modifier
                .fillMaxWidth()
                .then(restoredFocus)
                .enterGoesDown(focusManager, keyboard)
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
            onKeyboardAction = KeyboardActionHandler { performDefaultAction ->
                val email = state.emailAddress()
                when {
                    isValidEmail(email) -> {
                        performDefaultAction()
                        onSubmit(email)
                    }
                    email.isEmpty() -> performDefaultAction()
                    else -> rejected = true
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done,
            ),
        )
    }
}

/**
 * For the field of a screen: typing goes on in it after the screen turns. The field takes the modifier that [content]
 * is given.
 */
@Composable
internal fun RestoredFocus(content: @Composable (Modifier) -> Unit) {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    // The saver keeps a copy, not the state: the screen loses focus while it is torn down, after it was saved.
    // Without a hardware keyboard on the new screen, focus is taken again only if the keyboard was up, so a closed
    // one stays closed.
    var focused by rememberSaveable(
        stateSaver = Saver<Boolean, Int>(
            save = { hasFocus ->
                when {
                    !hasFocus -> NOT_FOCUSED
                    view.isKeyboardShown() -> FOCUSED_WITH_KEYBOARD
                    else -> FOCUSED
                }
            },
            restore = { it == FOCUSED_WITH_KEYBOARD || it == FOCUSED && configuration.hasHardwareKeyboard() },
        ),
    ) { mutableStateOf(false) }
    // Read now: the field reports that it has no focus as soon as it is attached.
    val wasFocused = remember { focused }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (wasFocused) {
            focusRequester.requestFocus()
        }
    }
    content(
        Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused },
    )
}

/**
 * Enter on a hardware keyboard goes on to the button, as it did from a text view. In touch mode nothing there can
 * take the focus, and while [canGoDown] is false there is nothing to go to; then it closes the keyboard like Done.
 */
internal fun Modifier.enterGoesDown(
    focusManager: FocusManager,
    keyboard: SoftwareKeyboardController?,
    canGoDown: () -> Boolean = { true },
): Modifier = onEnterKey {
    if (!canGoDown() || !focusManager.moveFocusDown()) {
        keyboard?.hide()
    }
}

internal fun FocusManager.moveFocusDown(): Boolean = moveFocus(FocusDirection.Down)

/**
 * Enter on a hardware keyboard does [action], once the key is let go, and what has the focus never sees it. A field
 * with a button inside says with [isForField] when the key is its own rather than the button's.
 */
internal fun Modifier.onEnterKey(
    isForField: () -> Boolean = { true },
    action: () -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    val isEnter = (event.key == Key.Enter || event.key == Key.NumPadEnter) && isForField()
    if (isEnter && event.type == KeyEventType.KeyUp) {
        action()
    }
    isEnter
}

@Composable
internal fun OrDivider() {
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

/**
 * The line under a field for its error. It is there without one too, so that nothing moves when one shows, and full
 * width, so that a screen reader has it then as well and is told when it changes.
 */
@Composable
internal fun FieldError(error: String?) {
    Text(
        text = error.orEmpty(),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** The mark at the end of a field that has an error, which the line under it says. */
@Composable
internal fun FieldErrorIcon() {
    Icon(painterResource(R.drawable.ic_warning_24dp), contentDescription = null)
}

private fun Configuration.hasHardwareKeyboard(): Boolean =
    keyboard != Configuration.KEYBOARD_NOKEYS && keyboard != Configuration.KEYBOARD_UNDEFINED &&
        hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES

private fun View.isKeyboardShown(): Boolean =
    ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

@Composable
internal fun AuthButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        enabled = enabled,
    ) {
        Text(text, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun AuthTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TextButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        enabled = enabled,
    ) {
        Text(text, textAlign = TextAlign.Center)
    }
}

/**
 * A whole row that opens something, read as one sentence with its link part marked. [textRes] takes four arguments:
 * the link starts at the first and ends at the fourth.
 */
@Composable
internal fun AuthLinkRow(@StringRes textRes: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val linkStyle = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
    val text = stringResource(textRes, LINK_START, "", "", LINK_END)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = withLink(text, linkStyle),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun withLink(text: String, linkStyle: SpanStyle): AnnotatedString = buildAnnotatedString {
    text.split(LINK_START, LINK_END).forEachIndexed { index, part ->
        if (index == 1) {
            withStyle(linkStyle) { append(part) }
        } else {
            append(part)
        }
    }
}
