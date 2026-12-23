package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult

/**
 * Holds what the history sheet shows. A configuration change keeps all of it. When the process is killed in the
 * background, only [noteKey] and which version was selected come back: the editor loads the versions again and
 * the sheet returns to the selected one.
 */
class HistoryBottomSheetViewModel(
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _uiState = MutableLiveData<HistoryBottomSheetUiState>(HistoryBottomSheetUiState.Idle)
    val uiState: LiveData<HistoryBottomSheetUiState> = _uiState

    private val _isNoteLoading = MutableLiveData(false)

    /** Whether the editor is still loading the sheet's note, e.g. after a rebuild. It can't save a revision then. */
    val isNoteLoading: LiveData<Boolean> = _isNoteLoading

    var note: Note? = null
        private set

    var revisions: List<Note>? = null
        private set

    var sliderPosition: Int? = null
        private set

    var didTapButton: Boolean = false
        private set

    /** The note the sheet is open for, also before a rebuilt editor has loaded it. Null once the sheet closed. */
    val noteKey: String?
        get() = savedState[KEY_NOTE_KEY]

    val isSessionActive: Boolean
        get() = note != null

    val isHistoryLoaded: Boolean
        get() = _uiState.value is HistoryBottomSheetUiState.Loaded && !revisions.isNullOrEmpty()

    /** An older version is selected, and the editor can save it. */
    val canRestore: Boolean
        get() {
            val position = sliderPosition ?: return false
            return _isNoteLoading.value != true && position < (revisions?.size ?: 0)
        }

    private var revisionsRequestGeneration: Long = 0L

    fun startSession(currentNote: Note) {
        saveSelectedVersion(null)
        savedState[KEY_NOTE_KEY] = currentNote.simperiumKey
        note = currentNote
        revisions = null
        sliderPosition = null
        didTapButton = false
        _uiState.value = HistoryBottomSheetUiState.Loading
    }

    /** The rebuilt editor loaded the note of a sheet whose versions are gone, and is about to load them again. */
    fun resumeSession(currentNote: Note) {
        note = currentNote
    }

    fun setNoteLoading(isLoading: Boolean) {
        _isNoteLoading.value = isLoading
    }

    fun beginRevisionsRequest(): Long {
        revisions = null
        sliderPosition = null
        _uiState.value = HistoryBottomSheetUiState.Loading
        return ++revisionsRequestGeneration
    }

    fun isCurrentRequest(requestGeneration: Long): Boolean = requestGeneration == revisionsRequestGeneration

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        if (!isCurrentRequest(requestGeneration)) {
            return
        }

        if (result is RevisionsResult.Success) {
            val currentNote = note ?: return
            val revisionsList = ArrayList(result.revisions)
            revisions = revisionsList
            if (revisionsList.isNotEmpty()) {
                val position = savedVersionIndex(revisionsList) ?: revisionsList.size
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
        saveSelectedVersion(currentRevisions.getOrNull(clamped))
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
        saveSelectedVersion(null)
        savedState[KEY_NOTE_KEY] = null
        revisionsRequestGeneration++
        revisions = null
        note = null
        sliderPosition = null
        _uiState.value = HistoryBottomSheetUiState.Idle
    }

    // The date alone can fit several versions: a change of tags keeps it. The content itself can be too large to save.
    private fun saveSelectedVersion(version: Note?) {
        savedState[KEY_VERSION_DATE] = version?.modificationDate?.timeInMillis
        savedState[KEY_VERSION_CONTENT_HASH] = version?.content?.hashCode()
    }

    // Null when the newest copy was selected, or when the selected version is no longer among those loaded.
    private fun savedVersionIndex(versions: List<Note>): Int? {
        val date: Long = savedState[KEY_VERSION_DATE] ?: return null
        val contentHash: Int = savedState[KEY_VERSION_CONTENT_HASH] ?: return null
        return versions
            .indexOfLast { it.modificationDate.timeInMillis == date && it.content.hashCode() == contentHash }
            .takeIf { it >= 0 }
    }

    companion object {
        private const val KEY_NOTE_KEY = "history_note_key"
        private const val KEY_VERSION_DATE = "history_version_date"
        private const val KEY_VERSION_CONTENT_HASH = "history_version_content_hash"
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
