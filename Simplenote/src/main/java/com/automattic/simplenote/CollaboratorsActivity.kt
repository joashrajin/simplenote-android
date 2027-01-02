package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.automattic.simplenote.compose.AddCollaboratorDialog
import com.automattic.simplenote.compose.CollaboratorsScreen
import com.automattic.simplenote.compose.RemoveCollaboratorDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.toast
import com.automattic.simplenote.viewmodels.AddCollaboratorViewModel
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel.Event
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel.UiState
import dagger.hilt.android.AndroidEntryPoint
import org.wordpress.passcodelock.AppLockManager

/**
 * Compose screen hosting [CollaboratorsScreen] under [SimplenoteTheme].
 *
 * Dialog state for both add and remove confirmation lives in [AddCollaboratorViewModel] and
 * [CollaboratorsViewModel] (backed by SavedStateHandle) so open dialogs survive configuration
 * changes. SingleLiveEvent streams are observed here for haptics, toasts, and finish/navigate.
 *
 * Edge to edge is unchanged: ThemedAppCompatActivity.onCreate applies
 * SystemBarUtils.applyEdgeToEdge, and the Scaffold inside [CollaboratorsScreen] consumes
 * WindowInsets.safeDrawing in place of the deleted SystemBarUtils.applyInsets wiring.
 */
@AndroidEntryPoint
class CollaboratorsActivity : ThemedAppCompatActivity() {
    private val viewModel: CollaboratorsViewModel by viewModels()
    private val addCollaboratorViewModel: AddCollaboratorViewModel by viewModels()
    private var isPasscodeLocked by mutableStateOf(false)

    companion object {
        const val NOTE_ID_ARG = "note_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val noteId = intent.getStringExtra(NOTE_ID_ARG)
        if (noteId == null) {
            finish()
            return
        }

        setObservers()
        viewModel.loadCollaborators(noteId)
        syncPasscodeLockState()

        setContent {
            SimplenoteTheme {
                val addCollaboratorDialog by addCollaboratorViewModel.dialogState.collectAsState()
                val collaboratorToRemove by viewModel.collaboratorToRemove.collectAsState()
                val dialogProperties = DialogProperties(
                    securePolicy = if (isPasscodeLocked) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff,
                )

                CollaboratorsScreen(viewModel)

                addCollaboratorDialog?.let { dialog ->
                    AddCollaboratorDialog(
                        collaborator = dialog.email,
                        errorRes = dialog.errorRes,
                        onTextChanged = addCollaboratorViewModel::onEmailChanged,
                        onAddCollaborator = { addCollaboratorViewModel.submit() },
                        onDismiss = addCollaboratorViewModel::dismissDialog,
                        properties = dialogProperties,
                    )
                }

                collaboratorToRemove?.let { collaborator ->
                    RemoveCollaboratorDialog(
                        collaborator = collaborator,
                        onConfirm = {
                            HapticFeedbackUtils.performConfirm(window.decorView)
                            viewModel.confirmRemoveCollaborator()
                        },
                        onDismiss = viewModel::dismissRemoveCollaboratorDialog,
                        properties = dialogProperties,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncPasscodeLockState()

        viewModel.startListeningChanges()
    }

    private fun syncPasscodeLockState() {
        isPasscodeLocked = AppLockManager.getInstance().getAppLock()?.isPasswordLocked() == true
    }

    override fun onPause() {
        super.onPause()

        viewModel.stopListeningChanges()
    }

    private fun setObservers() {
        viewModel.uiState.observe(this) { uiState ->
            when (uiState) {
                is UiState.NoteDeleted -> {
                    toast(R.string.collaborators_note_deleted, Toast.LENGTH_LONG)
                    navigateToNotesList()
                }
                is UiState.NoteInTrash -> {
                    toast(R.string.collaborators_note_trashed, Toast.LENGTH_LONG)
                    navigateToNotesList()
                }
                // Rendered by CollaboratorsScreen through observeAsState().
                is UiState.CollaboratorsList, is UiState.EmptyCollaborators -> Unit
            }
        }

        viewModel.event.observe(this) { event ->
            when (event) {
                is Event.AddCollaboratorEvent -> addCollaboratorViewModel.openDialog(event.noteId)
                is Event.LongAddCollaboratorEvent -> showLongPressToast(R.string.add_collaborator)
                is Event.LongRemoveCollaboratorEvent -> showLongPressToast(R.string.remove_collaborator)
                is Event.RemoveCollaboratorEvent -> Unit
                Event.CloseCollaboratorsEvent -> finish()
            }
        }

        addCollaboratorViewModel.event.observe(this) { event ->
            when (event) {
                is AddCollaboratorViewModel.Event.CollaboratorAdded -> {
                    HapticFeedbackUtils.performConfirm(window.decorView)
                    val toastMessage = getString(R.string.tag_added_as_collaborator, event.collaborator)
                    Toast.makeText(this, toastMessage, Toast.LENGTH_LONG).show()
                }
                AddCollaboratorViewModel.Event.Close,
                AddCollaboratorViewModel.Event.NoteDeleted, // The uiState observer handles the note.
                AddCollaboratorViewModel.Event.NoteInTrash -> Unit
                AddCollaboratorViewModel.Event.InvalidCollaborator,
                AddCollaboratorViewModel.Event.CollaboratorCurrentUser,
                AddCollaboratorViewModel.Event.CollaboratorAlreadyExists -> {
                    HapticFeedbackUtils.performReject(window.decorView)
                }
            }
        }
    }

    private fun showLongPressToast(@StringRes message: Int) {
        // The View world performed the haptic on the FAB; the decor view is its stand-in.
        if (window.decorView.isHapticFeedbackEnabled) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        toast(message)
    }

    private fun navigateToNotesList() {
        val intent = IntentUtils.maybeAliasedIntent(applicationContext)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        startActivity(intent)
    }
}
