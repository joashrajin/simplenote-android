package com.automattic.simplenote.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.automattic.simplenote.R
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel.UiState

/**
 * Compose port of the Collaborators screen, driven by the frozen [CollaboratorsViewModel].
 *
 * Rendering is a pure function of [CollaboratorsViewModel.uiState] (consumed via
 * `observeAsState()`); clicks call straight into the same ViewModel entry points the View world
 * used. Events ([CollaboratorsViewModel.event]) stay observed in [CollaboratorsActivity], which
 * owns the toasts, the finish/navigate calls, and the two dialogs' visibility.
 *
 * Insets: the hosting activity still goes edge to edge through ThemedAppCompatActivity
 * (SystemBarUtils.applyEdgeToEdge); the Scaffold consumes [WindowInsets.safeDrawing], which
 * reproduces the SystemBarUtils.applyInsets wiring the View layout needed — top bar below the
 * status bar, content and FAB clear of the navigation bar and the IME, cutout insets absorbed.
 */
@Composable
fun CollaboratorsScreen(viewModel: CollaboratorsViewModel) {
    val uiState by viewModel.uiState.observeAsState()

    // Mirrors the View world's updateSearchVisibility: the search action hides only when the
    // note genuinely has no collaborators (not when a search produced no matches).
    val searchVisible = when (val state = uiState) {
        is UiState.EmptyCollaborators -> !state.allCollaboratorsRemoved
        else -> true
    }
    val isSearchUpdate = when (val state = uiState) {
        is UiState.CollaboratorsList -> state.searchUpdate
        is UiState.EmptyCollaborators -> state.searchUpdate
        else -> false
    }

    SimplenoteSearchableListScaffold(
        title = stringResource(R.string.collaborators),
        searchHint = stringResource(R.string.search_collaborators_hint),
        searchContentDescription = stringResource(R.string.search_collaborators),
        addContentDescription = stringResource(R.string.add_collaborator),
        uiState = uiState,
        isSearchUpdate = isSearchUpdate,
        searchVisible = searchVisible,
        onSearchQueryChange = viewModel::search,
        onCloseSearch = viewModel::closeSearch,
        onClose = viewModel::close,
        onAddClick = viewModel::clickAddCollaborator,
        onAddLongClick = viewModel::longClickAddCollaborator,
    ) { innerPadding, listState ->
        when (val state = uiState) {
            is UiState.CollaboratorsList -> CollaboratorsList(
                collaborators = state.collaborators,
                listState = listState,
                innerPadding = innerPadding,
                onRemoveClick = viewModel::clickRemoveCollaborator,
                onRemoveLongClick = viewModel::longClickRemoveCollaborator,
            )
            is UiState.EmptyCollaborators -> {
                val searchEmpty = !state.allCollaboratorsRemoved
                SimplenoteEmptyView(
                    iconRes = if (searchEmpty) R.drawable.ic_search_24dp else R.drawable.ic_collaborate_24dp,
                    title = stringResource(
                        if (searchEmpty) R.string.no_collaborators_search else R.string.no_collaborators
                    ),
                    // The search-empty variant blanked this message (setEmptyListMessage("")).
                    subtitle = if (searchEmpty) null else stringResource(R.string.add_email_collaborator_message),
                    modifier = Modifier.padding(innerPadding),
                )
            }
            // NoteDeleted / NoteInTrash / initial null state: the activity toasts and navigates
            // away; the View world briefly kept the last adapter contents, which were empty here.
            else -> Box(
                modifier = Modifier
                    .padding(innerPadding)
                    .fillMaxSize()
            )
        }
    }
}

/**
 * Remove-collaborator confirmation, naming the selected collaborator email so the user can verify
 * which address is being removed before confirming.
 */
@Composable
fun RemoveCollaboratorDialog(
    collaborator: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    properties: DialogProperties = DialogProperties(securePolicy = SecureFlagPolicy.Inherit),
) {
    SimplenoteConfirmDialog(
        titleRes = R.string.remove_collaborator,
        message = stringResource(R.string.remove_collaborator_message_with_email, collaborator),
        confirmRes = R.string.remove,
        dismissRes = R.string.cancel,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        destructive = true,
        properties = properties,
    )
}

@Composable
private fun CollaboratorsList(
    collaborators: List<String>,
    listState: LazyListState,
    innerPadding: PaddingValues,
    onRemoveClick: (String) -> Unit,
    onRemoveLongClick: () -> Unit,
) {
    SimplenoteLazyColumn(
        listState = listState,
        innerPadding = innerPadding,
    ) {
        item(key = "collaborators_header") { SharedWithHeader() }
        // Index-qualified keys: a synced note can carry exact duplicate emails (the repository
        // does not dedupe), which the old DiffUtil adapter tolerated — a bare email key would
        // crash LazyColumn with an IllegalArgumentException.
        itemsIndexed(items = collaborators, key = { index, collaborator -> "$index:$collaborator" }) { _, collaborator ->
            CollaboratorRow(
                collaborator = collaborator,
                onRemoveClick = onRemoveClick,
                onRemoveLongClick = onRemoveLongClick,
            )
        }
    }
}

@Composable
private fun SharedWithHeader() {
    Text(
        text = stringResource(R.string.shared_with),
        modifier = Modifier.padding(start = 16.dp, top = 22.dp, end = 8.dp, bottom = 12.dp),
        // collaborators_header used colorAccent, which every app style pins to colorPrimary.
        color = MaterialTheme.colorScheme.primary,
        fontSize = 14.sp,
        lineHeight = 20.sp, // 14sp + the 6sp lineSpacingExtra of the View header
    )
}

@Composable
private fun CollaboratorRow(
    collaborator: String,
    onRemoveClick: (String) -> Unit,
    onRemoveLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = collaborator,
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp, end = 8.dp),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 16.sp,
        )
        LongClickableIconButton(
            iconRes = R.drawable.ic_cross_24dp,
            contentDescription = stringResource(R.string.remove_collaborator),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = { onRemoveClick(collaborator) },
            onLongClick = onRemoveLongClick,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}
