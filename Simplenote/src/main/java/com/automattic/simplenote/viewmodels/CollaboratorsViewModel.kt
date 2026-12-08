package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.CollaboratorsActionResult
import com.automattic.simplenote.repositories.CollaboratorsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CollaboratorsViewModel @Inject constructor(
    private val collaboratorsRepository: CollaboratorsRepository
) : ViewModel() {
    private val _uiState = MutableLiveData<UiState>()
    val uiState: LiveData<UiState> = _uiState

    private val _event = SingleLiveEvent<Event>()
    val event: LiveData<Event> = _event

    private var noteId: String? = null

    private var jobCollaborators: Job? = null
    private var queryJob: Job? = null

    private var searchQuery: String? = null

    fun loadCollaborators(noteId: String) {
        this.noteId = noteId
        searchQuery = null
        launchQuery(noteId, searchUpdate = false)
    }

    private fun launchQuery(noteId: String, searchUpdate: Boolean) {
        queryJob?.cancel()
        queryJob = viewModelScope.launch {
            updateUiState(noteId, searchUpdate)
        }
    }

    private suspend fun updateUiState(noteId: String, searchUpdate: Boolean = false) {
        when (val result = collaboratorsRepository.getCollaborators(noteId, searchQuery)) {
            is CollaboratorsActionResult.CollaboratorsList ->
                _uiState.value = when (result.collaborators.isEmpty()) {
                    true -> UiState.EmptyCollaborators(allCollaboratorsRemoved = searchQuery.isNullOrEmpty(), searchUpdate)
                    false -> UiState.CollaboratorsList(result.collaborators, searchUpdate, searchQuery)
                }
            is CollaboratorsActionResult.NoteDeleted -> _uiState.value = UiState.NoteDeleted
            is CollaboratorsActionResult.NoteInTrash -> _uiState.value = UiState.NoteInTrash
        }
    }

    fun startListeningChanges() {
        val currentNoteId = noteId ?: return
        jobCollaborators?.cancel()
        jobCollaborators = viewModelScope.launch {
            collaboratorsRepository.collaboratorsChanged(currentNoteId).collect {
                updateUiState(currentNoteId)
            }
        }
    }

    fun stopListeningChanges() {
        jobCollaborators?.cancel()
        jobCollaborators = null
    }

    fun clickAddCollaborator() {
        val currentNoteId = noteId ?: return
        _event.value = Event.AddCollaboratorEvent(currentNoteId)
    }

    fun longClickAddCollaborator() {
        _event.postValue(Event.LongAddCollaboratorEvent)
    }

    fun clickRemoveCollaborator(collaborator: String) {
        _event.value = Event.RemoveCollaboratorEvent(collaborator)
    }

    fun longClickRemoveCollaborator() {
        _event.postValue(Event.LongRemoveCollaboratorEvent)
    }

    fun close() {
        _event.value = Event.CloseCollaboratorsEvent
    }

    fun closeSearch() {
        val currentNoteId = noteId ?: return
        searchQuery = null
        launchQuery(currentNoteId, searchUpdate = false)
    }

    fun search(searchQuery: String) {
        val currentNoteId = noteId ?: return
        this.searchQuery = searchQuery
        launchQuery(currentNoteId, searchUpdate = true)
    }

    fun removeCollaborator(collaborator: String) {
        val currentNoteId = noteId ?: return
        viewModelScope.launch {
            when (val result = collaboratorsRepository.removeCollaborator(currentNoteId, collaborator)) {
                is CollaboratorsActionResult.CollaboratorsList -> {
                    when {
                        result.collaborators.isEmpty() -> {
                            searchQuery = null
                            _uiState.value = UiState.EmptyCollaborators(allCollaboratorsRemoved = true)
                        }
                        searchQuery.isNullOrEmpty() -> _uiState.value = UiState.CollaboratorsList(result.collaborators)
                        else -> updateUiState(currentNoteId)
                    }

                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.COLLABORATOR_REMOVED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "collaborator_removed_from_note",
                        mapOf("source" to "collaborators")
                    )
                }
                is CollaboratorsActionResult.NoteDeleted -> _uiState.value = UiState.NoteDeleted
                is CollaboratorsActionResult.NoteInTrash -> _uiState.value = UiState.NoteInTrash
            }
        }
    }

    sealed class UiState {
        object NoteInTrash : UiState()
        object NoteDeleted : UiState()
        data class EmptyCollaborators(val allCollaboratorsRemoved: Boolean, val searchUpdate: Boolean = false) : UiState()
        data class CollaboratorsList(val collaborators: List<String>, val searchUpdate: Boolean = false, val searchQuery: String? = null) : UiState()
    }

    sealed class Event {
        data class AddCollaboratorEvent(val noteId: String) : Event()
        object CloseCollaboratorsEvent : Event()
        object LongAddCollaboratorEvent : Event()
        object LongRemoveCollaboratorEvent : Event()
        data class RemoveCollaboratorEvent(val collaborator: String) : Event()
    }
}
