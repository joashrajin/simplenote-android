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
import kotlinx.coroutines.flow.conflate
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
    private var sortAlphabetically = false
    private var pendingSearchUpdate = false
    private var uiStateSequence = 0L
    private var cachedAllTags: List<TagItem>? = null
    private var refreshInFlight = false
    private var wasAway = false

    fun start(sortAlphabetically: Boolean = false) {
        wasAway = false
        this.sortAlphabetically = sortAlphabetically
        activeSearchQuery = null
        pendingSearchUpdate = false
        requestUiState(forceRefresh = true)
    }

    fun updateSortOrder(sortAlphabetically: Boolean) {
        if (this.sortAlphabetically != sortAlphabetically) {
            this.sortAlphabetically = sortAlphabetically
            requestUiState(forceRefresh = true)
        }
    }

    fun startListeningTagChanges() {
        jobTagsFlow?.cancel()
        jobTagsFlow = viewModelScope.launch {
            tagsRepository.tagsChanged().conflate().collect {
                requestUiState(forceRefresh = true)
                jobUiState?.join()
            }
        }
        jobTagsBeingChanged?.cancel()
        jobTagsBeingChanged = viewModelScope.launch {
            tagsRepository.tagsBeingChanged().collect(::showTagsBeingChanged)
        }
        // Notes changed while the screen was away move the counts without changing a tag.
        if (wasAway) {
            wasAway = false
            requestUiState(forceRefresh = true)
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
        requestUiState(forceRefresh = true)
    }

    private fun requestUiState(searchUpdate: Boolean = false, forceRefresh: Boolean = false) {
        pendingSearchUpdate = pendingSearchUpdate || searchUpdate
        val searchQuery = activeSearchQuery
        val sortAlpha = sortAlphabetically
        val cachedSnapshot = cachedAllTags
        if (!forceRefresh && !refreshInFlight && cachedSnapshot != null) {
            jobUiState?.cancel()
            uiStateSequence++
            val tagItems = if (searchQuery == null) {
                cachedSnapshot
            } else {
                filterTagItems(cachedSnapshot, searchQuery)
            }
            val deliverSearchUpdate = pendingSearchUpdate
            pendingSearchUpdate = false
            _uiState.value = UiState(tagItems, deliverSearchUpdate, searchQuery, tagsBeingChanged)
            return
        }

        val sequence = ++uiStateSequence
        val shouldRefreshSnapshot = searchQuery == null || cachedSnapshot != null
        refreshInFlight = shouldRefreshSnapshot
        jobUiState?.cancel()
        jobUiState = viewModelScope.launch {
            try {
                val tagItems = if (shouldRefreshSnapshot) {
                    val allTags = getTagsUseCase.allTags(sortAlpha)
                    cachedAllTags = allTags
                    if (searchQuery == null) allTags else filterTagItems(allTags, searchQuery)
                } else {
                    getTagsUseCase.searchTags(searchQuery, sortAlpha)
                }

                if (sequence == uiStateSequence) {
                    val deliverSearchUpdate = pendingSearchUpdate
                    pendingSearchUpdate = false
                    _uiState.value = UiState(tagItems, deliverSearchUpdate, searchQuery, tagsBeingChanged)
                }
            } finally {
                if (sequence == uiStateSequence) {
                    refreshInFlight = false
                }
            }
        }
    }

    private fun filterTagItems(tagItems: List<TagItem>, query: String): List<TagItem> {
        return tagItems.filter { it.tag.name.contains(query, ignoreCase = true) }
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
        requestUiState(searchUpdate = true)
    }

    fun search(searchQuery: String) {
        activeSearchQuery = searchQuery
        requestUiState(searchUpdate = true)
    }

    fun stopListeningTagChanges() {
        wasAway = true
        // When the job for tagsFlow is cancelled, the awaitClose block is called
        // This remove the listeners for the tags bucket
        jobTagsFlow?.cancel()
        jobTagsBeingChanged?.cancel()
    }

    fun updateOnResult() {
        requestUiState(forceRefresh = true)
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
                deleteTag(tagItem)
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
    // The one sanctioned change to this frozen ViewModel: the event used to leak the long-pressed
    // View through the VM; it now carries the tapped TagItem and the activity anchors the
    // haptic/toast itself.
    data class LongDeleteTagEvent(val tagItem: TagItem) : TagsEvent()
}
