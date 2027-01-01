package com.automattic.simplenote.compose

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal object HistorySheetTags {
    const val LOADING = "history_loading"
    const val EMPTY = "history_empty"
    const val OFFLINE = "history_offline"
    const val ERROR = "history_error"
    const val DATE = "history_date"
    const val SLIDER = "history_slider"
    const val CANCEL = "history_cancel"
    const val RESTORE = "history_restore"
    const val CLOSE = "history_close"
    const val RETRY = "history_retry"
}

internal enum class HistoryStatus { LOADING, EMPTY, OFFLINE, ERROR, LOADED }

@Immutable
internal data class HistorySheetState(
    val status: HistoryStatus = HistoryStatus.LOADING,
    /** Null hides the date. */
    val date: String? = "",
    /** The older versions from 0, then the newest one at [versions]. */
    val position: Int = 0,
    val versions: Int = 0,
    val canRestore: Boolean = false,
)

// How far from a whole number a Float of the slider can be, and the most that one step of TalkBack's can ask for
private const val ROUNDING_ERROR = 0.001f
private const val ONE_STEP_AT_MOST = 1.5f

private val FocusRingSpace = 4.dp
private val FocusRingWidth = 2.dp

// The thumb's way ends half of Material's thumb inside the slider's padding
private val ThumbWayEnd = RowHorizontalPadding + 2.dp

// As much around the thumb as SeekBar keeps from the system's Back gesture
private val ThumbGestureExclusion = 48.dp

internal class HistorySheetActions(
    /** Where the slider is now, which can be ahead of what is drawn. */
    val currentPosition: () -> Int,
    val onPositionChange: (Int) -> Unit,
    val onCancel: () -> Unit,
    val onRestore: () -> Unit,
    val onRetry: () -> Unit = {},
)

@Composable
internal fun HistorySheet(state: HistorySheetState, actions: HistorySheetActions) {
    SheetColumn {
        when (state.status) {
            HistoryStatus.LOADED,
            HistoryStatus.LOADING -> {
                Box(contentAlignment = Alignment.Center) {
                    Versions(
                        state = state,
                        actions = actions,
                        modifier = if (state.status == HistoryStatus.LOADED) Modifier else Modifier.takesRoomOnly(),
                    )
                    if (state.status == HistoryStatus.LOADING) {
                        CircularProgressIndicator(modifier = Modifier.testTag(HistorySheetTags.LOADING))
                        TextButton(
                            onClick = actions.onCancel,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(horizontal = 8.dp)
                                .testTag(HistorySheetTags.CLOSE),
                        ) {
                            Text(stringResource(R.string.history_close))
                        }
                    }
                }
            }
            HistoryStatus.EMPTY -> RecoveryState(
                tag = HistorySheetTags.EMPTY,
                iconRes = R.drawable.ic_history_24dp,
                titleRes = R.string.history_empty_title,
                messageRes = R.string.history_empty_message,
                onClose = actions.onCancel,
                onRetry = null,
            )
            HistoryStatus.OFFLINE -> RecoveryState(
                tag = HistorySheetTags.OFFLINE,
                iconRes = R.drawable.ic_cloud_off_24dp,
                titleRes = R.string.history_offline_title,
                messageRes = R.string.history_offline_message,
                onClose = actions.onCancel,
                onRetry = actions.onRetry,
            )
            HistoryStatus.ERROR -> RecoveryState(
                tag = HistorySheetTags.ERROR,
                iconRes = R.drawable.ic_warning_24dp,
                titleRes = R.string.history_error_title,
                messageRes = R.string.history_error_message,
                onClose = actions.onCancel,
                onRetry = actions.onRetry,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecoveryState(
    tag: String,
    @DrawableRes iconRes: Int,
    @StringRes titleRes: Int,
    @StringRes messageRes: Int,
    onClose: () -> Unit,
    onRetry: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(titleRes),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(messageRes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            TextButton(onClick = onClose, modifier = Modifier.testTag(HistorySheetTags.CLOSE)) {
                Text(stringResource(R.string.history_close))
            }
            if (onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.testTag(HistorySheetTags.RETRY)) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

// Neither drawn, touched nor read, but as high as when loaded, so that the sheet does not jump when the versions arrive
private fun Modifier.takesRoomOnly(): Modifier = clearAndSetSemantics {}.layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Versions(state: HistorySheetState, actions: HistorySheetActions, modifier: Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        state.date?.let { date ->
            Text(
                text = date,
                modifier = Modifier
                    .testTag(HistorySheetTags.DATE)
                    .fillMaxWidth()
                    .heightIn(min = RowMinHeight)
                    .wrapContentHeight()
                    .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        // Material ignores a touch beside the slider, where SeekBar took one, so drags that start there are taken here.
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        Box(
            modifier = Modifier
                .dragFromSides(state.versions, isRtl, actions.onPositionChange)
                .padding(horizontal = RowHorizontalPadding),
        ) {
            VersionSlider(state, actions)
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            TextButton(onClick = actions.onCancel, modifier = Modifier.testTag(HistorySheetTags.CANCEL)) {
                Text(stringResource(R.string.cancel))
            }
            TextButton(
                onClick = actions.onRestore,
                modifier = Modifier.testTag(HistorySheetTags.RESTORE),
                enabled = state.canRestore,
            ) {
                Text(stringResource(R.string.restore))
            }
        }
    }
}

/** One stop for each version. Only the user's moves reach [actions], never a change of [state]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionSlider(state: HistorySheetState, actions: HistorySheetActions) {
    val name = stringResource(R.string.history)
    val forwards = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val focusManager = LocalFocusManager.current
    val inputModeManager = LocalInputModeManager.current
    val interactionSource = remember { MutableInteractionSource() }
    var isFocused by remember { mutableStateOf(false) }
    val focusColor = MaterialTheme.colorScheme.primary
    val exclusionRadius = with(LocalDensity.current) { ThumbGestureExclusion.toPx() / 2 }
    // A slider with a single older version has no steps, so keys and TalkBack move it by whole positions here.
    Slider(
        value = state.position.toFloat(),
        onValueChange = { actions.onPositionChange(it.roundToInt()) },
        modifier = Modifier
            .testTag(HistorySheetTags.SLIDER)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                val isDown = event.type == KeyEventType.KeyDown
                val step = when (event.key) {
                    Key.DirectionRight, Key.Plus, Key.Equals, Key.NumPadAdd -> forwards
                    Key.DirectionLeft, Key.Minus, Key.NumPadSubtract -> -forwards
                    // Up and down leave the slider for the date's and the buttons' side of the sheet.
                    Key.DirectionUp -> {
                        if (isDown) focusManager.moveFocus(FocusDirection.Up)
                        return@onPreviewKeyEvent true
                    }
                    Key.DirectionDown -> {
                        if (isDown) focusManager.moveFocus(FocusDirection.Down)
                        return@onPreviewKeyEvent true
                    }
                    else -> return@onPreviewKeyEvent false
                }
                if (isDown) {
                    actions.onPositionChange((actions.currentPosition() + step).coerceIn(0, state.versions))
                }
                true
            }
            .semantics {
                // Not a content description: Compose gives that a node of its own, since the thumb under this one has
                // semantics, and TalkBack would stop on the name apart from the slider
                text = AnnotatedString(name)
                state.date?.let { stateDescription = it }
                // TalkBack steps from the drawn value, which may not be a whole number or the current position
                setProgress { target ->
                    val current = actions.currentPosition()
                    val asked = target - state.position
                    val isOneStep = abs(asked) > ROUNDING_ERROR && abs(asked) < ONE_STEP_AT_MOST
                    val position = if (isOneStep) current + sign(asked).toInt() else target.roundToInt()
                    val reached = position.coerceIn(0, state.versions)
                    if (reached != current) {
                        actions.onPositionChange(reached)
                    }
                    reached != current
                }
            },
        valueRange = 0f..state.versions.coerceAtLeast(1).toFloat(),
        steps = (state.versions - 1).coerceAtLeast(0),
        interactionSource = interactionSource,
        // Material marks no focus on a slider
        thumb = {
            SliderDefaults.Thumb(
                interactionSource = interactionSource,
                // Without the exclusion, a drag away from an end of the slider is the system's Back gesture
                modifier = Modifier
                    .systemGestureExclusion {
                        Rect(Offset(it.size.width / 2f, it.size.height / 2f), exclusionRadius)
                    }
                    .drawBehind {
                        if (isFocused && inputModeManager.inputMode == InputMode.Keyboard) {
                            drawFocusRing(focusColor)
                        }
                    },
            )
        },
        track = { SliderDefaults.Track(sliderState = it, drawStopIndicator = null, drawTick = { _, _ -> }) },
    )
}

/** Moves the slider with a drag that the slider itself has not taken, which is one that starts beside it. */
private fun Modifier.dragFromSides(versions: Int, isReversed: Boolean, onPositionChange: (Int) -> Unit): Modifier =
    pointerInput(versions, isReversed, onPositionChange) {
        detectHorizontalDragGestures { change, _ ->
            val end = ThumbWayEnd.toPx()
            val fraction = ((change.position.x - end) / (size.width - 2 * end)).coerceIn(0f, 1f)
            onPositionChange(((if (isReversed) 1 - fraction else fraction) * versions).roundToInt())
        }
    }

private fun DrawScope.drawFocusRing(color: Color) {
    val space = FocusRingSpace.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(-space, -space),
        size = Size(size.width + space * 2, size.height + space * 2),
        cornerRadius = CornerRadius(size.width / 2 + space),
        style = Stroke(FocusRingWidth.toPx()),
    )
}
