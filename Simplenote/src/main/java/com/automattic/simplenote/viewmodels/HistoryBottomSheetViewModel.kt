package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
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

@HiltViewModel
class HistoryBottomSheetViewModel @Inject constructor(
    private val notesRepository: NotesRepository,
    private val networkChecker: NetworkChecker,
) : ViewModel() {
    private val _uiState = MutableLiveData<HistoryUiState>(HistoryUiState.Idle)
    val uiState: LiveData<HistoryUiState> = _uiState

    private var activeRequestId: Long? = null
    private var loadJob: Job? = null
    private var requestSequence = 0L
    private var lastNoteKey: String? = null
    private var lastNoteVersion: Int = 0
    private var lastMaxRevisions: Int = MAX_REVISIONS

    fun loadHistory(
        noteKey: String,
        noteVersion: Int,
        maxRevisions: Int = MAX_REVISIONS,
    ): Long {
        val requestId = ++requestSequence
        activeRequestId = requestId
        loadJob?.cancel()
        loadJob = null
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
                            HistoryUiState.Loaded(requestId, noteKey, result.revisions)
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
                _uiState.value = state
            }
        }

        return requestId
    }

    fun retry(): Long? {
        val noteKey = lastNoteKey ?: return null
        return loadHistory(noteKey, lastNoteVersion, lastMaxRevisions)
    }

    fun cancel(requestId: Long) {
        if (activeRequestId != requestId) {
            return
        }

        invalidateRequest()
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

    companion object {
        const val MAX_REVISIONS = 30
    }
}

sealed class HistoryUiState {
    object Idle : HistoryUiState()
    data class Loading(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Loaded(
        val requestId: Long,
        val noteKey: String,
        val revisions: List<Note>,
    ) : HistoryUiState()
    data class Empty(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Offline(val requestId: Long, val noteKey: String) : HistoryUiState()
    data class Error(val requestId: Long, val noteKey: String) : HistoryUiState()
}
