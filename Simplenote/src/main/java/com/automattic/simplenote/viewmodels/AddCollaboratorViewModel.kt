package com.automattic.simplenote.viewmodels

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.CollaboratorsActionResult
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.UserSession
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AddCollaboratorViewModel @Inject constructor(
    private val collaboratorsRepository: CollaboratorsRepository,
    private val accountRepository: AccountRepository,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _event = SingleLiveEvent<Event>()
    val event: LiveData<Event> = _event

    private val _dialogState = MutableStateFlow(restoreDialogState())
    val dialogState: StateFlow<DialogState?> = _dialogState.asStateFlow()

    fun openDialog(noteId: String) {
        updateDialogState(DialogState(noteId = noteId))
    }

    fun onEmailChanged(email: String) {
        val current = _dialogState.value ?: return
        updateDialogState(current.copy(email = email, errorRes = null))
    }

    fun dismissDialog() {
        updateDialogState(null)
    }

    fun submit() {
        val current = _dialogState.value ?: return
        if (current.submitting) return
        updateDialogState(current.copy(submitting = true))
        addCollaborator(current.noteId, current.email)
    }

    fun addCollaborator(noteId: String, collaborator: String) {
        val trimmedCollaborator = collaborator.trim()
        when (isCurrentUser(trimmedCollaborator)) {
            true -> {
                setDialogError(R.string.collaborator_is_current_user)
                _event.value = Event.CollaboratorCurrentUser
            }
            false -> viewModelScope.launch {
                when (collaboratorsRepository.isValidCollaborator(trimmedCollaborator)) {
                    true -> when (collaboratorsRepository.addCollaborator(noteId, trimmedCollaborator)) {
                        is CollaboratorsActionResult.CollaboratorsList -> {
                            dismissIfSubmitting()
                            _event.value = Event.CollaboratorAdded(trimmedCollaborator)

                            AnalyticsTracker.track(
                                AnalyticsTracker.Stat.COLLABORATOR_ADDED,
                                AnalyticsTracker.CATEGORY_NOTE,
                                "collaborator_added_to_note",
                                mapOf("source" to "collaborators")
                            )
                        }
                        CollaboratorsActionResult.CollaboratorAlreadyExists -> {
                            setDialogError(R.string.collaborator_already_exists)
                            _event.value = Event.CollaboratorAlreadyExists
                        }
                        CollaboratorsActionResult.NoteDeleted -> {
                            dismissIfSubmitting()
                            _event.value = Event.NoteDeleted
                        }
                        CollaboratorsActionResult.NoteInTrash -> {
                            dismissIfSubmitting()
                            _event.value = Event.NoteInTrash
                        }
                    }
                    false -> {
                        setDialogError(R.string.invalid_collaborator)
                        _event.value = Event.InvalidCollaborator
                    }
                }
            }
        }
    }

    private fun isCurrentUser(collaborator: String): Boolean {
        return when (val currentUser = accountRepository.session()) {
            is UserSession.AuthorizedUser -> currentUser.user.email.equals(collaborator, ignoreCase = true)
            is UserSession.UnauthorizedUser -> false // This should not happen.
        }
    }

    fun close() {
        dismissIfSubmitting()
        _event.value = Event.Close
    }

    private fun dismissIfSubmitting() {
        if (_dialogState.value?.submitting == true) {
            updateDialogState(null)
        }
    }

    private fun setDialogError(@StringRes errorRes: Int) {
        val current = _dialogState.value ?: return
        if (!current.submitting) return
        updateDialogState(current.copy(errorRes = errorRes, submitting = false))
    }

    private fun restoreDialogState(): DialogState? {
        val noteId = savedStateHandle.get<String>(KEY_NOTE_ID) ?: return null
        return DialogState(
            noteId = noteId,
            email = savedStateHandle.get<String>(KEY_EMAIL).orEmpty(),
            errorRes = savedStateHandle.get<Int>(KEY_ERROR_RES),
            submitting = savedStateHandle.get<Boolean>(KEY_SUBMITTING) ?: false,
        )
    }

    private fun updateDialogState(state: DialogState?) {
        if (state == null) {
            savedStateHandle.remove<String>(KEY_NOTE_ID)
            savedStateHandle.remove<String>(KEY_EMAIL)
            savedStateHandle.remove<Int>(KEY_ERROR_RES)
            savedStateHandle.remove<Boolean>(KEY_SUBMITTING)
        } else {
            savedStateHandle[KEY_NOTE_ID] = state.noteId
            savedStateHandle[KEY_EMAIL] = state.email
            if (state.errorRes == null) {
                savedStateHandle.remove<Int>(KEY_ERROR_RES)
            } else {
                savedStateHandle[KEY_ERROR_RES] = state.errorRes
            }
            savedStateHandle[KEY_SUBMITTING] = state.submitting
        }
        _dialogState.value = state
    }

    data class DialogState(
        val noteId: String,
        val email: String = "",
        @StringRes val errorRes: Int? = null,
        val submitting: Boolean = false,
    )

    sealed class Event {
        object InvalidCollaborator : Event()
        object CollaboratorCurrentUser : Event()
        object CollaboratorAlreadyExists : Event()
        data class CollaboratorAdded(val collaborator: String) : Event()
        object Close : Event()
        object NoteInTrash : Event()
        object NoteDeleted : Event()
    }

    private companion object {
        const val KEY_NOTE_ID = "add_collaborator_note_id"
        const val KEY_EMAIL = "add_collaborator_email"
        const val KEY_ERROR_RES = "add_collaborator_error_res"
        const val KEY_SUBMITTING = "add_collaborator_submitting"
    }
}
