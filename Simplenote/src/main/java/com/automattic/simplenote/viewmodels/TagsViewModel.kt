package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TagsViewModel @Inject constructor(
    private val tagsRepository: TagsRepository,
    private val getTagsUseCase: GetTagsUseCase
) : ViewModel() {
    private val _uiState = MutableLiveData<UiState>()
    val uiState: LiveData<UiState> = _uiState

    private val _event = SingleLiveEvent<TagsEvent>()
    val event: LiveData<TagsEvent> = _event

    private var jobTagsFlow: Job? = null
    private var jobTagsBeingChanged: Job? = null
    private var jobUiState: Job? = null
    private var tagsBeingChanged = emptySet<String>()
    private var activeSearchQuery: String? = null
    private var pendingSearchUpdate = false
    private var uiStateSequence = 0L

    fun start() {
        activeSearchQuery = null
        pendingSearchUpdate = false
        requestUiState()
    }

    fun startListeningTagChanges() {
        jobTagsFlow = viewModelScope.launch {
            tagsRepository.tagsChanged().collect {
                requestUiState()
            }
        }
        jobTagsBeingChanged = viewModelScope.launch {
            tagsRepository.tagsBeingChanged().collect(::showTagsBeingChanged)
        }
    }

    private fun showTagsBeingChanged(keys: Set<String>) {
        if (keys == tagsBeingChanged) {
            return
        }

        tagsBeingChanged = keys
        // Rows are disabled at once, and enabled with the new note counts.
        _uiState.value = _uiState.value?.let {
            it.copy(searchUpdate = false, tagsBeingChanged = it.tagsBeingChanged + keys)
        }
        requestUiState()
    }

    private fun requestUiState(searchUpdate: Boolean = false) {
        pendingSearchUpdate = pendingSearchUpdate || searchUpdate
        val searchQuery = activeSearchQuery
        val sequence = ++uiStateSequence
        jobUiState?.cancel()
        jobUiState = viewModelScope.launch {
            val tagItems = if (searchQuery == null) getTagsUseCase.allTags()
                else getTagsUseCase.searchTags(searchQuery)

            if (sequence == uiStateSequence) {
                val deliverSearchUpdate = pendingSearchUpdate
                pendingSearchUpdate = false
                _uiState.value = UiState(tagItems, deliverSearchUpdate, searchQuery, tagsBeingChanged)
            }
        }
    }

    fun clickAddTag() {
        _event.postValue(TagsEvent.AddTagEvent)
    }

    fun longClickAddTag() {
        _event.postValue(TagsEvent.LongAddTagEvent)
    }

    fun close() {
        _event.postValue(TagsEvent.FinishEvent)
    }

    fun closeSearch() {
        activeSearchQuery = null
        requestUiState(true)
    }

    fun search(searchQuery: String) {
        activeSearchQuery = searchQuery
        requestUiState(true)
    }

    fun stopListeningTagChanges() {
        // When the job for tagsFlow is cancelled, the awaitClose block is called
        // This remove the listeners for the tags bucket
        jobTagsFlow?.cancel()
        jobTagsBeingChanged?.cancel()
    }

    fun updateOnResult() {
        requestUiState()
    }

    fun clickEditTag(tagItem: TagItem) {
        if (isBeingChanged(tagItem)) {
            return
        }

        _event.postValue(TagsEvent.EditTagEvent(tagItem))
    }

    fun clickDeleteTag(tagItem: TagItem) {
        if (isBeingChanged(tagItem)) {
            return
        }

        if (tagItem.noteCount > 0) {
            _event.postValue(TagsEvent.DeleteTagEvent(tagItem))
            return
        }

        viewModelScope.launch {
            if (tagsRepository.isTagOnNotes(tagItem.tag)) {
                _event.postValue(TagsEvent.DeleteTagEvent(tagItem))
            } else {
                tagsRepository.deleteTag(tagItem.tag)
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.TAG_MENU_DELETED,
                    AnalyticsTracker.CATEGORY_TAG,
                    "list_trash_button"
                )
                _event.postValue(TagsEvent.TagDeletedUndoEvent(tagItem.tag.name))
            }
        }
    }

    fun undoDeleteTag(tagName: String) {
        viewModelScope.launch {
            if (tagsRepository.saveTag(tagName)) {
                requestUiState()
            }
        }
    }

    fun longClickDeleteTag(tagItem: TagItem) {
        _event.postValue(TagsEvent.LongDeleteTagEvent(tagItem))
    }

    fun deleteTag(tagItem: TagItem) {
        viewModelScope.launch {
            tagsRepository.deleteTag(tagItem.tag)
            AnalyticsTracker.track(
                    AnalyticsTracker.Stat.TAG_MENU_DELETED,
                    AnalyticsTracker.CATEGORY_TAG,
                    "list_trash_button"
            )
        }
    }

    private fun isBeingChanged(tagItem: TagItem) =
        tagItem.tag.simperiumKey in _uiState.value?.tagsBeingChanged.orEmpty()

    data class UiState(
        val tagItems: List<TagItem>,
        val searchUpdate: Boolean = false,
        val searchQuery: String? = null,
        val tagsBeingChanged: Set<String> = emptySet(),
    )
}

sealed class TagsEvent {
    object AddTagEvent : TagsEvent()
    object LongAddTagEvent : TagsEvent()
    object FinishEvent : TagsEvent()
    data class EditTagEvent(val tagItem: TagItem) : TagsEvent()
    data class DeleteTagEvent(val tagItem: TagItem) : TagsEvent()
    data class TagDeletedUndoEvent(val tagName: String) : TagsEvent()
    // The one sanctioned change to this frozen ViewModel: the event used to leak the long-pressed
    // View through the VM; it now carries the tapped TagItem and the activity anchors the
    // haptic/toast itself.
    data class LongDeleteTagEvent(val tagItem: TagItem) : TagsEvent()
}
