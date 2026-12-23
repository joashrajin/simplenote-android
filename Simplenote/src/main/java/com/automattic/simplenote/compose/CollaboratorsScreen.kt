package com.automattic.simplenote.compose

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // Mirrors the View world's updateSearchVisibility: the search action hides only when the
    // note genuinely has no collaborators (not when a search produced no matches).
    val searchVisible = when (val state = uiState) {
        is UiState.EmptyCollaborators -> !state.allCollaboratorsRemoved
        else -> true
    }

    fun collapseSearch() {
        searchExpanded = false
        searchQuery = ""
        viewModel.closeSearch()
    }

    // The collapsible SearchView action view consumed back presses while expanded.
    BackHandler(enabled = searchExpanded) { collapseSearch() }

    // scrollToPosition(0) on search-driven updates, as the adapter submitList callback did.
    LaunchedEffect(uiState) {
        val searchUpdate = when (val state = uiState) {
            is UiState.CollaboratorsList -> state.searchUpdate
            is UiState.EmptyCollaborators -> state.searchUpdate
            else -> false
        }
        if (searchUpdate) {
            listState.scrollToItem(0)
        }
        // Removing the last collaborator resets the ViewModel's query and hid the search menu
        // item, which collapsed the expanded SearchView; fold the field away the same way.
        if (!searchVisible && searchExpanded) {
            searchExpanded = false
            searchQuery = ""
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        // Every app style pins colorSurface to the window background this screen used to show.
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SearchableTopAppBar(
                title = stringResource(R.string.collaborators),
                searchHint = stringResource(R.string.search_collaborators_hint),
                searchContentDescription = stringResource(R.string.search_collaborators),
                searchVisible = searchVisible,
                searchExpanded = searchExpanded,
                searchQuery = searchQuery,
                onSearchQueryChange = { query ->
                    searchQuery = query
                    viewModel.search(query)
                },
                onSearchExpand = { searchExpanded = true },
                onNavigateBack = {
                    if (searchExpanded) {
                        collapseSearch()
                    } else {
                        viewModel.close()
                    }
                },
            )
        },
        floatingActionButton = {
            LongClickableAddFab(
                contentDescription = stringResource(R.string.add_collaborator),
                onClick = viewModel::clickAddCollaborator,
                onLongClick = viewModel::longClickAddCollaborator,
            )
        },
    ) { innerPadding ->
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
 * Remove-collaborator confirmation, previously an AlertDialog.Builder block in the activity.
 * Strings are unchanged: title Remove Collaborator, message, Cancel / Remove buttons.
 */
@Composable
fun RemoveCollaboratorDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remove_collaborator)) },
        text = { Text(stringResource(R.string.remove_collaborator_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.remove))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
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
    val layoutDirection = LocalLayoutDirection.current
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        // The View list scrolled edge to edge behind the navigation bar (clipToPadding=false)
        // with a padding_list_bottom floor so the last row clears the FAB; innerPadding carries
        // the system bar and IME insets the old applyInsets listener applied.
        contentPadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
            bottom = innerPadding.calculateBottomPadding() + ListBottomPadding,
        ),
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

@OptIn(ExperimentalFoundationApi::class)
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
        Box(
            modifier = Modifier
                .padding(end = 4.dp)
                .size(48.dp) // the 24dp ic_cross plus the ImageButton's padding_medium all around
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // actionBarItemBackground in the View row: an unbounded ripple.
                    indication = ripple(bounded = false, radius = 24.dp),
                    role = Role.Button,
                    onLongClick = onRemoveLongClick,
                    onClick = { onRemoveClick(collaborator) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_cross_24dp),
                contentDescription = stringResource(R.string.remove_collaborator),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
