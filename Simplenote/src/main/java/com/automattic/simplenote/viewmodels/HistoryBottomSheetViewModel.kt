package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult

class HistoryBottomSheetViewModel : ViewModel() {
    private val _uiState = MutableLiveData<HistoryBottomSheetUiState>(HistoryBottomSheetUiState.Idle)
    val uiState: LiveData<HistoryBottomSheetUiState> = _uiState

    var note: Note? = null
        private set

    var revisions: List<Note>? = null
        private set

    var sliderPosition: Int? = null
        private set

    var didTapButton: Boolean = false
        private set

    val isSessionActive: Boolean
        get() = note != null

    val isHistoryLoaded: Boolean
        get() = _uiState.value is HistoryBottomSheetUiState.Loaded && !revisions.isNullOrEmpty()

    private var revisionsRequestGeneration: Long = 0L

    fun startSession(currentNote: Note) {
        note = currentNote
        revisions = null
        sliderPosition = null
        didTapButton = false
        _uiState.value = HistoryBottomSheetUiState.Loading
    }

    fun beginRevisionsRequest(): Long {
        revisions = null
        sliderPosition = null
        _uiState.value = HistoryBottomSheetUiState.Loading
        return ++revisionsRequestGeneration
    }

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        if (requestGeneration != revisionsRequestGeneration) {
            return
        }

        if (result is RevisionsResult.Success) {
            val currentNote = note ?: return
            val revisionsList = ArrayList(result.revisions)
            revisions = revisionsList
            if (revisionsList.isNotEmpty()) {
                val position = revisionsList.size
                sliderPosition = position
                _uiState.value = HistoryBottomSheetUiState.Loaded(
                    note = currentNote,
                    revisions = revisionsList,
                    sliderPosition = position,
                )
            } else {
                sliderPosition = null
                _uiState.value = HistoryBottomSheetUiState.Loading
            }
        } else {
            _uiState.value = HistoryBottomSheetUiState.Error
        }
    }

    fun onSliderPositionChanged(position: Int) {
        val currentNote = note ?: return
        val currentRevisions = revisions ?: return
        val clamped = position.coerceIn(0, currentRevisions.size)
        sliderPosition = clamped
        _uiState.value = HistoryBottomSheetUiState.Loaded(
            note = currentNote,
            revisions = currentRevisions,
            sliderPosition = clamped,
        )
    }

    /**
     * Updates the newest note copy when a remote sync arrives while the sheet is open.
     * Returns true if the editor should immediately display [updatedNote]'s content
     * (revisions not yet loaded or slider at the newest position).
     */
    fun onNoteUpdated(updatedNote: Note): Boolean {
        if (note == null) {
            return false
        }

        note = updatedNote
        val currentRevisions = revisions
        if (currentRevisions == null) {
            return true
        }

        val currentPosition = sliderPosition ?: currentRevisions.size
        val atNewestPosition = currentPosition == currentRevisions.size
        _uiState.value = HistoryBottomSheetUiState.Loaded(
            note = updatedNote,
            revisions = currentRevisions,
            sliderPosition = currentPosition,
        )
        return atNewestPosition
    }

    fun markButtonTapped() {
        didTapButton = true
    }

    fun currentPreviewContent(): String? {
        val state = _uiState.value as? HistoryBottomSheetUiState.Loaded ?: return null
        val position = state.sliderPosition
        return if (position < state.revisions.size) {
            state.revisions[position].content
        } else {
            state.note.content
        }
    }

    fun onDismissed() {
        revisionsRequestGeneration++
        revisions = null
        note = null
        sliderPosition = null
        _uiState.value = HistoryBottomSheetUiState.Idle
    }
}

sealed class HistoryBottomSheetUiState {
    object Idle : HistoryBottomSheetUiState()
    object Loading : HistoryBottomSheetUiState()
    data class Loaded(
        val note: Note,
        val revisions: List<Note>,
        val sliderPosition: Int,
    ) : HistoryBottomSheetUiState()
    object Error : HistoryBottomSheetUiState()
}
