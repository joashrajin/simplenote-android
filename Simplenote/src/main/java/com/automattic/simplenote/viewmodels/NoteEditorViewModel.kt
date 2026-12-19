package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.usecases.ValidateTagUseCase
import com.automattic.simplenote.usecases.ValidateTagUseCase.TagValidationResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class NoteEditorViewModel @Inject constructor(
    private val getTagsUseCase: GetTagsUseCase,
    private val validateTagUseCase: ValidateTagUseCase,
    private val tagsRepository: TagsRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private var _uiState = MutableLiveData<UiState>()
    val uiState: LiveData<UiState> = _uiState

    private val _event = SingleLiveEvent<NoteEditorEvent>()
    val event: LiveData<NoteEditorEvent> = _event

    private val tagMutationMutex = Mutex()

    fun update(note: Note) {
        val tags = getTagsUseCase.getTags(note)
        _uiState.value = UiState(tags)
    }

    fun addTag(tagName: String, note: Note) {
        if (tagName.isEmpty() || tagName.any { it.isWhitespace() }) {
            _event.value = NoteEditorEvent.InvalidTag
            return
        }

        viewModelScope.launch {
            val (canonicalTag, validationResult) = withContext(NonCancellable + ioDispatcher) {
                tagMutationMutex.withLock {
                    val canonical = tagsRepository.getCanonicalTagName(tagName)
                    val result = validateTagUseCase.isTagValid(canonical)
                    when (result) {
                        TagValidationResult.TagIsCollaborator,
                        TagValidationResult.TagExists,
                        TagValidationResult.TagValid -> note.addTag(canonical)
                        TagValidationResult.TagEmpty,
                        TagValidationResult.TagTooLong,
                        TagValidationResult.TagWithSpaces -> Unit
                    }
                    canonical to result
                }
            }

            when (validationResult) {
                TagValidationResult.TagEmpty,
                TagValidationResult.TagTooLong,
                TagValidationResult.TagWithSpaces -> _event.value = NoteEditorEvent.InvalidTag
                TagValidationResult.TagIsCollaborator -> {
                    update(note)
                    AnalyticsTracker.track(
                        Stat.COLLABORATOR_ADDED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "collaborator_added_to_note",
                        mapOf("source" to "editor")
                    )
                    _event.value = NoteEditorEvent.TagAsCollaborator(canonicalTag)
                }
                TagValidationResult.TagExists,
                TagValidationResult.TagValid -> {
                    update(note)
                    AnalyticsTracker.track(
                        Stat.EDITOR_TAG_ADDED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "tag_added_to_note"
                    )
                }
            }
        }
    }

    fun removeTag(tagName: String, note: Note) {
        viewModelScope.launch {
            withContext(NonCancellable + ioDispatcher) {
                tagMutationMutex.withLock {
                    note.removeTag(tagName)
                }
            }

            update(note)

            AnalyticsTracker.track(
                Stat.EDITOR_TAG_REMOVED,
                AnalyticsTracker.CATEGORY_NOTE,
                "tag_removed_from_note"
            )
        }
    }

    data class UiState(val tags: List<String>)

    sealed class NoteEditorEvent {
        object InvalidTag : NoteEditorEvent()
        data class TagAsCollaborator(val collaborator: String) : NoteEditorEvent()
    }

}