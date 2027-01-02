package com.automattic.simplenote.compose

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import kotlin.math.roundToInt

@Immutable
data class PasscodeStepProgress(
    val currentStep: Int,
    val totalSteps: Int,
)

@Immutable
data class PasscodeUiState(
    val promptMessage: String,
    val enteredLength: Int = 0,
    val pinLength: Int = 4,
    val errorMessage: String? = null,
    val shakeTrigger: Int = 0,
    val showCancel: Boolean = false,
    val stepProgress: PasscodeStepProgress? = null,
    val showBiometricButton: Boolean = false,
    val showLogOutToReset: Boolean = false,
)

object PasscodeScreenTags {
    const val CANCEL_BUTTON = "passcode_cancel_button"
    const val STEP_LABEL = "passcode_step_label"
    const val STEP_PROGRESS = "passcode_step_progress"
    const val PROMPT = "passcode_prompt"
    const val PIN_INDICATOR = "passcode_pin_indicator"
    const val ERROR_MESSAGE = "passcode_error_message"
    const val BACKSPACE_BUTTON = "passcode_backspace_button"
    const val BIOMETRIC_BUTTON = "passcode_biometric_button"
    const val LOG_OUT_TO_RESET_BUTTON = "passcode_log_out_to_reset_button"

    fun digitTag(digit: String): String = "passcode_digit_$digit"
}

/** In anything narrower, half of the width is less than the keypad needs. */
private val MinTwoColumnWidth = 472.dp

@Composable
fun PasscodeScreen(
    state: PasscodeUiState,
    onDigitClick: (String) -> Unit,
    onEraseClick: () -> Unit,
    onBiometricClick: () -> Unit = {},
    onCancelClick: () -> Unit = {},
    onLogOutToResetClick: () -> Unit = {},
) {
    val view = LocalView.current
    val triggerHaptic = {
        if (view.isHapticFeedbackEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            if (state.showCancel) {
                PasscodeTopBar(
                    stepProgress = state.stepProgress,
                    onCancelClick = onCancelClick,
                )
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val isCompactLandscape =
                maxHeight < 520.dp && maxWidth > maxHeight && maxWidth >= MinTwoColumnWidth
            val scrollState = rememberScrollState()

            if (isCompactLandscape) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .heightIn(min = maxHeight)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                ) {
                    PasscodeHeaderSection(
                        state = state,
                        onLogOutToResetClick = onLogOutToResetClick,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        PasscodeKeypad(
                            showBiometricButton = state.showBiometricButton,
                            buttonSize = 56.dp,
                            rowSpacing = 10.dp,
                            colSpacing = 16.dp,
                            onDigitClick = { digit ->
                                triggerHaptic()
                                onDigitClick(digit)
                            },
                            onEraseClick = {
                                triggerHaptic()
                                onEraseClick()
                            },
                            onBiometricClick = onBiometricClick,
                        )
                    }
                }
            } else {
                val isCompactPortrait = maxHeight < 640.dp
                val buttonSize = if (isCompactPortrait) 56.dp else 72.dp
                val rowSpacing = if (isCompactPortrait) 8.dp else 16.dp
                val colSpacing = if (isCompactPortrait) 18.dp else 24.dp
                val verticalPadding = if (isCompactPortrait) 8.dp else 24.dp

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .heightIn(min = maxHeight)
                        .padding(horizontal = 24.dp, vertical = verticalPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (!isCompactPortrait) {
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    PasscodeHeaderSection(
                        state = state,
                        onLogOutToResetClick = null,
                        compact = isCompactPortrait,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 360.dp)
                            .padding(vertical = if (isCompactPortrait) 8.dp else 16.dp),
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(
                            top = if (isCompactPortrait) 8.dp else 16.dp,
                            bottom = if (isCompactPortrait) 4.dp else 8.dp,
                        ),
                    ) {
                        PasscodeKeypad(
                            showBiometricButton = state.showBiometricButton,
                            buttonSize = buttonSize,
                            rowSpacing = rowSpacing,
                            colSpacing = colSpacing,
                            onDigitClick = { digit ->
                                triggerHaptic()
                                onDigitClick(digit)
                            },
                            onEraseClick = {
                                triggerHaptic()
                                onEraseClick()
                            },
                            onBiometricClick = onBiometricClick,
                        )

                        if (state.showLogOutToReset) {
                            Spacer(modifier = Modifier.height(if (isCompactPortrait) 8.dp else 16.dp))
                            LogOutToResetButton(onClick = onLogOutToResetClick)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PasscodeTopBar(
    stepProgress: PasscodeStepProgress?,
    onCancelClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancelClick,
                modifier = Modifier.testTag(PasscodeScreenTags.CANCEL_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.cancel),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (stepProgress != null && stepProgress.totalSteps > 1) {
                val stepLabel = stringResource(
                    R.string.passcode_step_progress,
                    stepProgress.currentStep,
                    stepProgress.totalSteps,
                )
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Text(
                        text = stepLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(PasscodeScreenTags.STEP_LABEL),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .width(80.dp)
                            .testTag(PasscodeScreenTags.STEP_PROGRESS),
                    ) {
                        for (step in 1..stepProgress.totalSteps) {
                            val segmentColor = if (step <= stepProgress.currentStep) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(segmentColor),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PasscodeHeaderSection(
    state: PasscodeUiState,
    onLogOutToResetClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val density = LocalDensity.current
    val shakeDistancePx = with(density) { 10.dp.toPx() }
    val shakeOffset = remember { Animatable(0f) }

    LaunchedEffect(state.shakeTrigger) {
        if (state.shakeTrigger > 0) {
            val offsets = listOf(
                -shakeDistancePx,
                shakeDistancePx,
                -shakeDistancePx * 0.7f,
                shakeDistancePx * 0.7f,
                0f,
            )
            offsets.forEach { target ->
                shakeOffset.animateTo(target, animationSpec = tween(durationMillis = 60))
            }
        }
    }

    val pinProgressDescription = stringResource(
        R.string.passcode_pin_progress,
        state.enteredLength,
        state.pinLength,
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = state.promptMessage,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(PasscodeScreenTags.PROMPT),
        )

        Spacer(modifier = Modifier.height(if (compact) 12.dp else 24.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                .semantics(mergeDescendants = true) {
                    contentDescription = pinProgressDescription
                }
                .testTag(PasscodeScreenTags.PIN_INDICATOR),
        ) {
            val hasError = state.errorMessage != null
            for (index in 0 until state.pinLength) {
                val isFilled = index < state.enteredLength
                val fillColor = if (isFilled) MaterialTheme.colorScheme.primary else Color.Transparent
                val borderColor = when {
                    isFilled -> MaterialTheme.colorScheme.primary
                    hasError -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                    else -> MaterialTheme.colorScheme.outline
                }
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(fillColor)
                        .border(width = 2.dp, color = borderColor, shape = CircleShape),
                )
            }
        }

        Spacer(modifier = Modifier.height(if (compact) 8.dp else 16.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 24.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }
                .testTag(PasscodeScreenTags.ERROR_MESSAGE),
            contentAlignment = Alignment.Center,
        ) {
            val error = state.errorMessage
            if (error != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_warning_24dp),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        if (state.showLogOutToReset && onLogOutToResetClick != null) {
            Spacer(modifier = Modifier.height(12.dp))
            LogOutToResetButton(onClick = onLogOutToResetClick)
        }
    }
}

@Composable
private fun LogOutToResetButton(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.testTag(PasscodeScreenTags.LOG_OUT_TO_RESET_BUTTON),
    ) {
        Text(
            text = stringResource(R.string.passcode_log_out_to_reset),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PasscodeKeypad(
    showBiometricButton: Boolean,
    buttonSize: Dp,
    rowSpacing: Dp,
    colSpacing: Dp,
    onDigitClick: (String) -> Unit,
    onEraseClick: () -> Unit,
    onBiometricClick: () -> Unit,
) {
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        rows.forEach { rowDigits ->
            Row(horizontalArrangement = Arrangement.spacedBy(colSpacing)) {
                rowDigits.forEach { digit ->
                    KeypadDigitButton(
                        digit = digit,
                        size = buttonSize,
                        onClick = { onDigitClick(digit) },
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(colSpacing)) {
            if (showBiometricButton) {
                KeypadIconButton(
                    iconRes = R.drawable.ic_fingerprint_white_24dp,
                    contentDescription = stringResource(R.string.passcode_description_biometric),
                    size = buttonSize,
                    tag = PasscodeScreenTags.BIOMETRIC_BUTTON,
                    onClick = onBiometricClick,
                )
            } else {
                Spacer(modifier = Modifier.size(buttonSize))
            }

            KeypadDigitButton(
                digit = "0",
                size = buttonSize,
                onClick = { onDigitClick("0") },
            )

            KeypadIconButton(
                iconRes = R.drawable.ic_backspace_white_24dp,
                contentDescription = stringResource(R.string.passcode_description_delete),
                size = buttonSize,
                tag = PasscodeScreenTags.BACKSPACE_BUTTON,
                onClick = onEraseClick,
            )
        }
    }
}

@Composable
private fun keypadContainerColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (scheme.surfaceContainer != scheme.surface) {
        scheme.surfaceContainer
    } else {
        scheme.onSurface.copy(alpha = 0.06f).compositeOver(scheme.surface)
    }
}

@Composable
private fun KeypadDigitButton(
    digit: String,
    size: Dp,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = keypadContainerColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .defaultMinSize(minWidth = size, minHeight = size)
            .testTag(PasscodeScreenTags.digitTag(digit)),
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = size, minHeight = size)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = digit,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun KeypadIconButton(
    iconRes: Int,
    contentDescription: String,
    size: Dp,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = keypadContainerColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .defaultMinSize(minWidth = size, minHeight = size)
            .testTag(tag),
    ) {
        Box(
            modifier = Modifier.defaultMinSize(minWidth = size, minHeight = size),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
