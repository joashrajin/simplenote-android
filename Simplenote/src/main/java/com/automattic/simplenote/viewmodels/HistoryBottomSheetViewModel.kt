package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.NetworkChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Holds what the history sheet shows and loads note revisions with in-sheet recovery states.
 * A configuration change keeps all of it. When the process is killed in the background, only
 * [noteKey] and which version was selected come back: the editor loads the versions again and
 * the sheet returns to the selected one.
 */
@HiltViewModel
class HistoryBottomSheetViewModel @Inject constructor(
    private val notesRepository: NotesRepository,
    private val networkChecker: NetworkChecker,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _uiState = MutableLiveData<HistoryUiState>(HistoryUiState.Idle)
    val uiState: LiveData<HistoryUiState> = _uiState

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
        get() = _uiState.value is HistoryUiState.Loaded && !revisions.isNullOrEmpty()

    /** An older version is selected, and the editor can save it. */
    val canRestore: Boolean
        get() {
            val position = sliderPosition ?: return false
            return _isNoteLoading.value != true && position < (revisions?.size ?: 0)
        }

    private var activeRequestId: Long? = null
    private var loadJob: Job? = null
    private var requestSequence = 0L
    private var lastNoteKey: String? = null
    private var lastNoteVersion: Int = 0
    private var lastMaxRevisions: Int = MAX_REVISIONS

    fun startSession(currentNote: Note, noteVersion: Int = currentNote.safeVersion()): Long {
        saveSelectedVersion(null)
        savedState[KEY_NOTE_KEY] = currentNote.simperiumKey
        note = currentNote
        revisions = null
        sliderPosition = null
        didTapButton = false
        return loadHistory(currentNote.simperiumKey, maxOf(currentNote.safeVersion(), noteVersion))
    }

    /** The rebuilt editor loaded the note of a sheet whose versions are gone, and is about to load them again. */
    fun resumeSession(currentNote: Note, noteVersion: Int = currentNote.safeVersion()) {
        note = currentNote
        lastNoteKey = currentNote.simperiumKey
        lastNoteVersion = maxOf(currentNote.safeVersion(), noteVersion)
    }

    fun setNoteLoading(isLoading: Boolean) {
        _isNoteLoading.value = isLoading
    }

    fun loadHistory(
        noteKey: String,
        noteVersion: Int,
        maxRevisions: Int = MAX_REVISIONS,
    ): Long {
        val requestId = ++requestSequence
        activeRequestId = requestId
        loadJob?.cancel()
        loadJob = null
        revisions = null
        sliderPosition = null
        lastNoteKey = noteKey
        lastNoteVersion = noteVersion
        lastMaxRevisions = maxRevisions

        if (noteVersion <= 1) {
            _uiState.value = HistoryUiState.Empty(requestId, noteKey)
            return requestId
        }

        if (!networkChecker.isNetworkAvailable()) {
            _uiState.value = HistoryUiState.Offline(requestId, noteKey)
            return requestId
        }

        _uiState.value = HistoryUiState.Loading(requestId, noteKey)

        loadJob = viewModelScope.launch {
            val state = try {
                when (val result = notesRepository.getRevisions(noteKey, maxRevisions)) {
                    is RevisionsResult.Success -> {
                        if (result.revisions.isEmpty()) {
                            HistoryUiState.Empty(requestId, noteKey)
                        } else {
                            val revisionsList = ArrayList(result.revisions)
                            val position = savedVersionIndex(revisionsList) ?: revisionsList.size
                            HistoryUiState.Loaded(
                                requestId = requestId,
                                noteKey = noteKey,
                                revisions = revisionsList,
                                note = note,
                                sliderPosition = position,
                            )
                        }
                    }
                    RevisionsResult.Failure,
                    RevisionsResult.Timeout -> HistoryUiState.Error(requestId, noteKey)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                HistoryUiState.Error(requestId, noteKey)
            }

            if (isActive && requestId == activeRequestId) {
                if (state is HistoryUiState.Loaded) {
                    revisions = state.revisions
                    sliderPosition = state.sliderPosition
                }
                _uiState.value = state
            }
        }

        return requestId
    }

    fun retry(): Long? {
        val key = lastNoteKey ?: note?.simperiumKey ?: return null
        val version = maxOf(lastNoteVersion, note?.safeVersion() ?: 0)
        return loadHistory(key, version, lastMaxRevisions)
    }

    fun beginRevisionsRequest(): Long {
        val requestId = ++requestSequence
        activeRequestId = requestId
        loadJob?.cancel()
        loadJob = null
        revisions = null
        sliderPosition = null
        val key = note?.simperiumKey ?: lastNoteKey.orEmpty()
        _uiState.value = HistoryUiState.Loading(requestId, key)
        return requestId
    }

    fun isCurrentRequest(requestGeneration: Long): Boolean = requestGeneration == activeRequestId

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        if (!isCurrentRequest(requestGeneration)) {
            return
        }

        val key = note?.simperiumKey ?: lastNoteKey.orEmpty()
        when (result) {
            is RevisionsResult.Success -> {
                val currentNote = note ?: return
                val revisionsList = ArrayList(result.revisions)
                revisions = revisionsList
                if (revisionsList.isNotEmpty()) {
                    val position = savedVersionIndex(revisionsList) ?: revisionsList.size
                    sliderPosition = position
                    _uiState.value = HistoryUiState.Loaded(
                        requestId = requestGeneration,
                        noteKey = key,
                        revisions = revisionsList,
                        note = currentNote,
                        sliderPosition = position,
                    )
                } else {
                    sliderPosition = null
                    _uiState.value = HistoryUiState.Empty(requestGeneration, key)
                }
            }
            RevisionsResult.Failure,
            RevisionsResult.Timeout -> {
                _uiState.value = HistoryUiState.Error(requestGeneration, key)
            }
        }
    }

    fun onSliderPositionChanged(position: Int) {
        val currentNote = note ?: return
        val currentRevisions = revisions ?: return
        val clamped = position.coerceIn(0, currentRevisions.size)
        sliderPosition = clamped
        saveSelectedVersion(currentRevisions.getOrNull(clamped))
        _uiState.value = HistoryUiState.Loaded(
            requestId = activeRequestId ?: requestSequence,
            noteKey = currentNote.simperiumKey,
            revisions = currentRevisions,
            note = currentNote,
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
        lastNoteVersion = maxOf(lastNoteVersion, updatedNote.safeVersion())
        val currentRevisions = revisions
        if (currentRevisions == null || currentRevisions.isEmpty()) {
            return true
        }

        val currentPosition = sliderPosition ?: currentRevisions.size
        val atNewestPosition = currentPosition == currentRevisions.size
        _uiState.value = HistoryUiState.Loaded(
            requestId = activeRequestId ?: requestSequence,
            noteKey = updatedNote.simperiumKey,
            revisions = currentRevisions,
            note = updatedNote,
            sliderPosition = currentPosition,
        )
        return atNewestPosition
    }

    fun markButtonTapped() {
        didTapButton = true
    }

    fun currentPreviewContent(): String? {
        val state = _uiState.value as? HistoryUiState.Loaded ?: return null
        val position = state.sliderPosition
        return if (position < state.revisions.size) {
            state.revisions[position].content
        } else {
            (state.note ?: note)?.content
        }
    }

    fun cancel(requestId: Long) {
        if (activeRequestId != requestId) {
            return
        }

        invalidateRequest()
        _uiState.value = HistoryUiState.Idle
    }

    fun onDismissed() {
        saveSelectedVersion(null)
        savedState[KEY_NOTE_KEY] = null
        invalidateRequest()
        revisions = null
        note = null
        sliderPosition = null
        _uiState.value = HistoryUiState.Idle
    }

    override fun onCleared() {
        invalidateRequest()
        _uiState.value = HistoryUiState.Idle
        super.onCleared()
    }

    private fun invalidateRequest() {
        requestSequence++
        activeRequestId = null
        loadJob?.cancel()
        loadJob = null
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

    private fun Note.safeVersion(): Int = runCatching { version }.getOrDefault(0)

    companion object {
        const val MAX_REVISIONS = 30
        private const val KEY_NOTE_KEY = "history_note_key"
        private const val KEY_VERSION_DATE = "history_version_date"
        private const val KEY_VERSION_CONTENT_HASH = "history_version_content_hash"
    }
}

sealed class HistoryUiState {
    object Idle : HistoryUiState()
    data class Loading(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Loaded(
        val requestId: Long,
        val noteKey: String,
        val revisions: List<Note>,
        val note: Note? = null,
        val sliderPosition: Int = revisions.size,
    ) : HistoryUiState()
    data class Empty(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Offline(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Error(val requestId: Long, val noteKey: String) : HistoryUiState()
}
