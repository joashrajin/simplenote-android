package com.automattic.simplenote

import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.automattic.simplenote.compose.AddTagDialog
import com.automattic.simplenote.compose.DeleteTagDialog
import com.automattic.simplenote.compose.RenameTagDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.compose.TagsScreen
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.utils.DialogUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.toast
import com.automattic.simplenote.viewmodels.AddTagViewModel
import com.automattic.simplenote.viewmodels.TagDialogEvent
import com.automattic.simplenote.viewmodels.TagDialogViewModel
import com.automattic.simplenote.viewmodels.TagsEvent
import com.automattic.simplenote.viewmodels.TagsEvent.AddTagEvent
import com.automattic.simplenote.viewmodels.TagsEvent.DeleteTagEvent
import com.automattic.simplenote.viewmodels.TagsEvent.EditTagEvent
import com.automattic.simplenote.viewmodels.TagsEvent.FinishEvent
import com.automattic.simplenote.viewmodels.TagsEvent.LongAddTagEvent
import com.automattic.simplenote.viewmodels.TagsEvent.LongDeleteTagEvent
import com.automattic.simplenote.viewmodels.TagsViewModel
import dagger.hilt.android.AndroidEntryPoint

/**
 * Hosts the Compose [TagsScreen] and its Material 3 dialogs ([AddTagDialog], [RenameTagDialog],
 * [DeleteTagDialog]) under [SimplenoteTheme].
 *
 * Edge to edge is unchanged: ThemedAppCompatActivity.onCreate applies
 * SystemBarUtils.applyEdgeToEdge, and the Scaffold inside [TagsScreen] consumes
 * WindowInsets.safeDrawing.
 */
@AndroidEntryPoint
class TagsActivity : ThemedAppCompatActivity() {
    private val viewModel: TagsViewModel by viewModels()
    private val addTagViewModel: AddTagViewModel by viewModels()
    private val tagDialogViewModel: TagDialogViewModel by viewModels()

    private var showAddTagDialog by mutableStateOf(false)
    private var tagToEdit by mutableStateOf<TagItem?>(null)
    private var tagConflict by mutableStateOf<TagDialogEvent.ConflictEvent?>(null)
    private var tagToDelete by mutableStateOf<TagItem?>(null)

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setObservers()
        viewModel.start(PrefUtils.getBoolPref(this, PrefUtils.PREF_SORT_TAGS_ALPHA))

        setContent {
            SimplenoteTheme {
                TagsScreen(viewModel)

                if (showAddTagDialog) {
                    val addState by addTagViewModel.uiState.observeAsState()
                    AddTagDialog(
                        tagName = addState?.tagName.orEmpty(),
                        errorMsg = addState?.errorMsg,
                        onTagNameChange = addTagViewModel::updateUiState,
                        onSave = addTagViewModel::saveTag,
                        onDismiss = addTagViewModel::close,
                    )
                }

                tagToEdit?.let { tagItem ->
                    val editState by tagDialogViewModel.uiState.observeAsState()
                    RenameTagDialog(
                        tagName = editState?.tagName ?: tagItem.tag.name,
                        errorMsg = editState?.errorMsg,
                        conflict = tagConflict,
                        onTagNameChange = tagDialogViewModel::updateUiState,
                        onSave = tagDialogViewModel::renameTagIfValid,
                        onConfirmMerge = tagDialogViewModel::renameTag,
                        onBackFromConflict = { tagConflict = null },
                        onDismiss = tagDialogViewModel::close,
                        isRenaming = editState?.isRenaming == true,
                    )
                }

                tagToDelete?.let { tagItem ->
                    DeleteTagDialog(
                        onConfirm = {
                            HapticFeedbackUtils.performConfirm(window.decorView)
                            tagToDelete = null
                            viewModel.deleteTag(tagItem)
                        },
                        onDismiss = { tagToDelete = null },
                    )
                }
            }
        }
    }

    private fun setObservers() {
        viewModel.event.observe(this) { event: TagsEvent ->
            when (event) {
                is AddTagEvent -> {
                    addTagViewModel.reset()
                    showAddTagDialog = true
                }
                is LongAddTagEvent -> showLongPressToast(R.string.add_tag)
                is FinishEvent -> finish()
                is EditTagEvent -> {
                    tagConflict = null
                    tagDialogViewModel.start(event.tagItem.tag)
                    tagToEdit = event.tagItem
                }
                is DeleteTagEvent -> tagToDelete = event.tagItem
                is LongDeleteTagEvent -> showLongPressToast(R.string.delete_tag)
            }
        }

        addTagViewModel.event.observe(this) { event: AddTagViewModel.Event? ->
            when (event) {
                AddTagViewModel.Event.CLOSE -> showAddTagDialog = false
                AddTagViewModel.Event.FINISH -> {
                    HapticFeedbackUtils.performConfirm(window.decorView)
                    showAddTagDialog = false
                    viewModel.updateOnResult()
                }
                AddTagViewModel.Event.SHOW_ERROR -> {
                    HapticFeedbackUtils.performReject(window.decorView)
                    DialogUtils.showDialogWithEmail(this, getString(R.string.dialog_tag_error_message))
                }
                else -> {}
            }
        }

        tagDialogViewModel.event.observe(this) { event: TagDialogEvent ->
            when (event) {
                TagDialogEvent.CloseEvent -> {
                    tagToEdit = null
                    tagConflict = null
                }
                TagDialogEvent.FinishEvent -> {
                    HapticFeedbackUtils.performConfirm(window.decorView)
                    tagToEdit = null
                    tagConflict = null
                    viewModel.updateOnResult()
                }
                TagDialogEvent.ShowErrorEvent -> {
                    HapticFeedbackUtils.performReject(window.decorView)
                    DialogUtils.showDialogWithEmail(this, getString(R.string.rename_tag_message))
                }
                is TagDialogEvent.ConflictEvent -> {
                    tagConflict = event
                }
            }
        }
    }

    private fun showLongPressToast(@StringRes message: Int) {
        if (window.decorView.isHapticFeedbackEnabled) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        toast(message)
    }

    override fun onResume() {
        super.onResume()
        DisplayUtils.disableScreenshotsIfLocked(this)
        viewModel.updateSortOrder(PrefUtils.getBoolPref(this, PrefUtils.PREF_SORT_TAGS_ALPHA))
        viewModel.startListeningTagChanges()
    }

    public override fun onPause() {
        super.onPause()
        viewModel.stopListeningTagChanges()
    }
}
