package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.R
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.ValidateTagUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AddTagViewModel @Inject constructor(
    private val tagsRepository: TagsRepository,
    private val validateTagUseCase: ValidateTagUseCase,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val _uiState = MutableLiveData<UiState>()
    val uiState: LiveData<UiState> = _uiState

    private val _event = SingleLiveEvent<Event>()
    val event: LiveData<Event> = _event

    private var validationJob: Job? = null
    private var saveJob: Job? = null
    private var latestTagName: String? = null

    fun updateUiState(tagName: String) {
        latestTagName = tagName
        validationJob?.cancel()

        when (validateTagUseCase.validateTagFormat(tagName)) {
            ValidateTagUseCase.TagValidationResult.TagEmpty ->
                _uiState.value = UiState(tagName, R.string.tag_error_empty)
            ValidateTagUseCase.TagValidationResult.TagWithSpaces ->
                _uiState.value = UiState(tagName, R.string.tag_error_spaces)
            ValidateTagUseCase.TagValidationResult.TagTooLong ->
                _uiState.value = UiState(tagName, R.string.tag_error_length)
            ValidateTagUseCase.TagValidationResult.TagExists ->
                _uiState.value = UiState(tagName, R.string.tag_error_exists)
            ValidateTagUseCase.TagValidationResult.TagIsCollaborator ->
                _uiState.value = UiState(tagName, R.string.tag_error_collaborator)
            ValidateTagUseCase.TagValidationResult.TagValid -> {
                validationJob = viewModelScope.launch {
                    val result = validateTagUseCase.isTagValid(tagName)
                    if (latestTagName != tagName) {
                        return@launch
                    }
                    _uiState.value = when (result) {
                        ValidateTagUseCase.TagValidationResult.TagEmpty ->
                            UiState(tagName, R.string.tag_error_empty)
                        ValidateTagUseCase.TagValidationResult.TagWithSpaces ->
                            UiState(tagName, R.string.tag_error_spaces)
                        ValidateTagUseCase.TagValidationResult.TagTooLong ->
                            UiState(tagName, R.string.tag_error_length)
                        ValidateTagUseCase.TagValidationResult.TagExists ->
                            UiState(tagName, R.string.tag_error_exists)
                        ValidateTagUseCase.TagValidationResult.TagIsCollaborator ->
                            UiState(tagName, R.string.tag_error_collaborator)
                        ValidateTagUseCase.TagValidationResult.TagValid ->
                            UiState(tagName)
                    }
                }
            }
        }
    }

    fun saveTag() {
        if (saveJob?.isActive == true) {
            return
        }

        validationJob?.cancel()

        // The UI state is behind what is typed while a name's existence check is still running.
        val tagName = latestTagName ?: _uiState.value?.tagName ?: ""
        // Keyboard should be closed
        _uiState.value = UiState(tagName)

        saveJob = viewModelScope.launch {
            val result = tagsRepository.saveTagAsync(tagName)
            _event.postValue(if (result) Event.FINISH else Event.SHOW_ERROR)
        }
    }

    fun start() {
        if (savedStateHandle.get<Boolean>(KEY_STARTED) == true) return

        savedStateHandle[KEY_STARTED] = true
        // Show keyboard at startup
        _uiState.value = UiState("")
        _event.postValue(Event.START)
    }

    fun reset() {
        validationJob?.cancel()
        latestTagName = null
        _uiState.value = UiState("")
    }

    fun close() {
        _event.postValue(Event.CLOSE)
    }

    data class UiState(val tagName: String, val errorMsg: Int? = null)

    enum class Event {
        START,
        CLOSE,
        FINISH,
        SHOW_ERROR
    }

    private companion object {
        const val KEY_STARTED = "started"
    }
}
