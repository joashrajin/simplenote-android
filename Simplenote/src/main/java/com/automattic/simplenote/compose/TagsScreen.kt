package com.automattic.simplenote.compose

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.automattic.simplenote.R
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.viewmodels.TagDialogEvent
import com.automattic.simplenote.viewmodels.TagsViewModel

// Material 3's opacity for disabled content.
private const val DISABLED_ALPHA = 0.38f

/**
 * Compose port of the Tags screen, driven by the frozen [TagsViewModel] (whose single sanctioned
 * change replaced the View payload of LongDeleteTagEvent with the tapped [TagItem]).
 *
 * Rendering is a pure function of [TagsViewModel.uiState] (consumed via `observeAsState()`);
 * clicks call straight into the same ViewModel entry points the View world used. Events
 * ([TagsViewModel.event]) stay observed in [com.automattic.simplenote.TagsActivity], which owns
 * the toasts, finish, and visibility of the Compose Add, Rename, and Delete tag dialogs.
 *
 * Insets: the hosting activity still goes edge to edge through ThemedAppCompatActivity
 * (SystemBarUtils.applyEdgeToEdge); the Scaffold consumes [WindowInsets.safeDrawing], which
 * reproduces the SystemBarUtils.applyInsets + FAB inset-listener wiring the View layout needed.
 */
@Composable
fun TagsScreen(viewModel: TagsViewModel) {
    val uiState by viewModel.uiState.observeAsState()
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    fun collapseSearch() {
        searchExpanded = false
        searchQuery = ""
        viewModel.closeSearch()
    }

    // The collapsible SearchView action view consumed back presses while expanded.
    BackHandler(enabled = searchExpanded) { collapseSearch() }

    // scrollToPosition(0) on search-driven updates, as the adapter submitList callback did.
    LaunchedEffect(uiState) {
        if (uiState?.searchUpdate == true) {
            listState.scrollToItem(0)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        // Every app style pins colorSurface to the window background this screen used to show.
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SearchableTopAppBar(
                title = stringResource(R.string.edit_tags),
                searchHint = stringResource(R.string.search_tags_hint),
                searchContentDescription = stringResource(R.string.search_tags),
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
                contentDescription = stringResource(R.string.add_tag),
                onClick = viewModel::clickAddTag,
                onLongClick = viewModel::longClickAddTag,
            )
        },
    ) { innerPadding ->
        val state = uiState
        when {
            // Initial null state: the first UiState lands when start()'s coroutine completes; the
            // View world's RecyclerView also started empty with the empty view visible.
            state == null || state.tagItems.isEmpty() -> {
                val searchEmpty = state?.searchQuery != null
                SimplenoteEmptyView(
                    iconRes = if (searchEmpty) R.drawable.ic_search_24dp else R.drawable.ic_tag_24dp,
                    title = stringResource(if (searchEmpty) R.string.empty_tags_search else R.string.empty_tags),
                    // Only the search-results variant hid its image in small landscape; the default kept it.
                    hideImageInSmallLandscape = searchEmpty,
                    modifier = Modifier.padding(innerPadding),
                )
            }
            else -> TagsList(
                tagItems = state.tagItems,
                tagsBeingChanged = state.tagsBeingChanged,
                listState = listState,
                innerPadding = innerPadding,
                onEditClick = viewModel::clickEditTag,
                onDeleteClick = viewModel::clickDeleteTag,
                onDeleteLongClick = viewModel::longClickDeleteTag,
            )
        }
    }
}

/**
 * Material 3 Compose add-tag dialog with inline validation and plain-text IME Done submission.
 */
@Composable
fun AddTagDialog(
    tagName: String,
    @StringRes errorMsg: Int?,
    onTagNameChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var localTagName by remember { mutableStateOf(tagName) }
    LaunchedEffect(tagName) { localTagName = tagName }
    val canSave = localTagName.isNotEmpty() && errorMsg == null
    val focusRequester = remember { FocusRequester() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_tag)) },
        text = {
            OutlinedTextField(
                value = localTagName,
                onValueChange = { updated ->
                    localTagName = updated
                    onTagNameChange(updated)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                label = { Text(stringResource(R.string.tag_name)) },
                isError = errorMsg != null,
                supportingText = errorMsg?.let { errorRes ->
                    { Text(stringResource(errorRes)) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canSave) {
                            onSave()
                        }
                    },
                ),
            )
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = canSave) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/**
 * Material 3 Compose rename-tag dialog with inline validation, plain-text IME Done submission,
 * and an in-dialog conflict merge confirmation state.
 */
@Composable
fun RenameTagDialog(
    tagName: String,
    @StringRes errorMsg: Int?,
    conflict: TagDialogEvent.ConflictEvent?,
    onTagNameChange: (String) -> Unit,
    onSave: () -> Unit,
    onConfirmMerge: () -> Unit,
    onBackFromConflict: () -> Unit,
    onDismiss: () -> Unit,
    isRenaming: Boolean = false,
) {
    if (conflict != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.dialog_tag_conflict_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.dialog_tag_conflict_message,
                        conflict.canonicalTagName,
                        conflict.oldTagName,
                        conflict.canonicalTagName,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmMerge, enabled = !isRenaming) {
                    Text(stringResource(R.string.dialog_tag_conflict_button_positive))
                }
            },
            dismissButton = {
                TextButton(onClick = onBackFromConflict, enabled = !isRenaming) {
                    Text(stringResource(R.string.back))
                }
            },
        )
        return
    }

    val canSave = errorMsg == null && !isRenaming
    val focusRequester = remember { FocusRequester() }
    var textFieldValue by remember {
        mutableStateOf(TextFieldValue(text = tagName, selection = TextRange(tagName.length)))
    }
    if (textFieldValue.text != tagName) {
        textFieldValue = TextFieldValue(text = tagName, selection = TextRange(tagName.length))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_tag)) },
        text = {
            OutlinedTextField(
                value = textFieldValue,
                onValueChange = { updated ->
                    textFieldValue = updated
                    if (updated.text != tagName) {
                        onTagNameChange(updated.text)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                label = { Text(stringResource(R.string.tag_name)) },
                isError = errorMsg != null,
                supportingText = errorMsg?.let { errorRes ->
                    { Text(stringResource(errorRes)) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canSave) {
                            onSave()
                        }
                    },
                ),
            )
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = canSave) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/**
 * Delete-tag confirmation, previously a MaterialAlertDialogBuilder block in the activity.
 * Strings are unchanged: title Delete Tag, message, Yes / No buttons.
 */
@Composable
fun DeleteTagDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_tag)) },
        text = { Text(stringResource(R.string.confirm_delete_tag)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.no))
            }
        },
    )
}

@Composable
private fun TagsList(
    tagItems: List<TagItem>,
    tagsBeingChanged: Set<String>,
    listState: LazyListState,
    innerPadding: PaddingValues,
    onEditClick: (TagItem) -> Unit,
    onDeleteClick: (TagItem) -> Unit,
    onDeleteLongClick: (TagItem) -> Unit,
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
        // Simperium keys are the bucket's primary keys, so they are unique — the old DiffUtil
        // callback used the same identity.
        items(items = tagItems, key = { it.tag.simperiumKey }) { tagItem ->
            TagRow(
                tagItem = tagItem,
                enabled = tagItem.tag.simperiumKey !in tagsBeingChanged,
                onEditClick = onEditClick,
                onDeleteClick = onDeleteClick,
                onDeleteLongClick = onDeleteLongClick,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TagRow(
    tagItem: TagItem,
    enabled: Boolean,
    onEditClick: (TagItem) -> Unit,
    onDeleteClick: (TagItem) -> Unit,
    onDeleteLongClick: (TagItem) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp) // minimum_target
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            // selectableItemBackground on the View row
            .clickable(enabled = enabled) { onEditClick(tagItem) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = tagItem.tag.name,
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp, end = 8.dp), // padding_large / padding_small
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 18.sp, // textAppearanceMedium
        )
        if (tagItem.noteCount > 0) {
            Text(
                text = tagItem.noteCount.toString(),
                modifier = Modifier.padding(end = 8.dp), // padding_small
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 18.sp, // textAppearanceMedium
            )
        }
        Box(
            modifier = Modifier
                .size(48.dp) // the 24dp ic_trash plus the ImageButton's padding_medium all around
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // actionBarItemBackground in the View row: an unbounded ripple.
                    indication = ripple(bounded = false, radius = 24.dp),
                    enabled = enabled,
                    role = Role.Button,
                    onLongClick = { onDeleteLongClick(tagItem) },
                    onClick = { onDeleteClick(tagItem) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_trash_24dp),
                contentDescription = stringResource(R.string.delete_tag),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
