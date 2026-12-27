package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal object HistorySheetTags {
    const val LOADING = "history_loading"
    const val ERROR = "history_error"
    const val DATE = "history_date"
    const val SLIDER = "history_slider"
    const val CANCEL = "history_cancel"
    const val RESTORE = "history_restore"
}

internal enum class HistoryStatus { LOADING, ERROR, LOADED }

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

internal class HistorySheetActions(
    val onPositionChange: (Int) -> Unit,
    val onCancel: () -> Unit,
    val onRestore: () -> Unit,
)

@Composable
internal fun HistorySheet(state: HistorySheetState, actions: HistorySheetActions) {
    SheetColumn {
        Box(contentAlignment = Alignment.Center) {
            Versions(
                state = state,
                actions = actions,
                modifier = if (state.status == HistoryStatus.LOADED) Modifier else Modifier.takesRoomOnly(),
            )
            when (state.status) {
                HistoryStatus.LOADING ->
                    CircularProgressIndicator(modifier = Modifier.testTag(HistorySheetTags.LOADING))
                HistoryStatus.ERROR -> Text(
                    text = stringResource(R.string.error_history),
                    modifier = Modifier
                        .padding(horizontal = RowHorizontalPadding)
                        .testTag(HistorySheetTags.ERROR),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
                HistoryStatus.LOADED -> Unit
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
        VersionSlider(state, actions.onPositionChange)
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

/** One stop for each version. Only the user's moves reach [onPositionChange], never a change of [state]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionSlider(state: HistorySheetState, onPositionChange: (Int) -> Unit) {
    val name = stringResource(R.string.history)
    val forwards = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val focusManager = LocalFocusManager.current
    // A slider with a single older version has no steps, so keys and TalkBack move it by whole positions here.
    Slider(
        value = state.position.toFloat(),
        onValueChange = { onPositionChange(it.roundToInt()) },
        modifier = Modifier
            .padding(horizontal = RowHorizontalPadding)
            .testTag(HistorySheetTags.SLIDER)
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
                    onPositionChange((state.position + step).coerceIn(0, state.versions))
                }
                true
            }
            .semantics {
                contentDescription = name
                state.date?.let { stateDescription = it }
                setProgress { target ->
                    val whole = if (target > state.position) ceil(target) else floor(target)
                    val position = whole.toInt().coerceIn(0, state.versions)
                    if (position != state.position) {
                        onPositionChange(position)
                    }
                    position != state.position
                }
            },
        valueRange = 0f..state.versions.coerceAtLeast(1).toFloat(),
        steps = (state.versions - 1).coerceAtLeast(0),
        track = { SliderDefaults.Track(sliderState = it, drawStopIndicator = null, drawTick = { _, _ -> }) },
    )
}
