package com.automattic.simplenote.viewmodels

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.MAX_READ_ATTEMPTS
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.NoteMarks
import com.automattic.simplenote.models.OldIndexMarks
import com.automattic.simplenote.models.READ_RETRY_DELAY_MILLIS
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.models.isCausedByChangedRows
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.repositories.TextSearch
import com.automattic.simplenote.repositories.permanentlyDeleteUnlessRestored
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Owns the note list refresh pipeline, search state ([searchString]/[isSearching]), bulk pin and
 * trash writes, and suggestion feeds. Cursors returned by [NotesRepository.search] are mapped to
 * immutable [NoteListItem] snapshots on [ioDispatcher] and closed immediately inside `use {}`, so
 * no open cursor crosses to the UI layer.
 */
@HiltViewModel
class NoteListViewModel @Inject constructor(
    private val notesRepository: NotesRepository,
    private val preferencesRepository: PreferencesRepository,
    private val tagsRepository: TagsRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    private val _noteList = MutableLiveData<NoteListUpdate>()
    val noteList: LiveData<NoteListUpdate> = _noteList

    private val _suggestions = MutableLiveData<SuggestionsUpdate>()
    val suggestions: LiveData<SuggestionsUpdate> = _suggestions

    private val _searchScope = MutableLiveData<NoteFilter>(NoteFilter.AllNotes)
    val searchScope: LiveData<NoteFilter> = _searchScope

    // Changed in place: the list holds this set.
    private val selection = LinkedHashSet(
        savedStateHandle.get<ArrayList<String>>(STATE_SELECTED_NOTE_KEYS).orEmpty(),
    )
    val currentSelectedKeys: Set<String>
        get() = selection

    var filter: NoteFilter = NoteFilter.AllNotes
        private set

    var searchString: String? = null
        private set

    var isSearching: Boolean = false
        private set

    /** What a search is narrowed to. Every search starts on all notes, wherever it was opened. */
    val activeSearchFilter: NoteFilter
        get() = _searchScope.value ?: NoteFilter.AllNotes

    private var refreshJob: Job? = null
    private var refreshSequence = 0L
    // The refresh whose query is running, and which list it reads.
    private var queryJob: Job? = null
    private var queriedList: List<Any>? = null
    private var queriedSort: SortOrder? = null
    private var isQueryDropped = false
    // The list picked in the drawer, until it comes. Its first note opens with it, whichever refresh brings it.
    private var pickedList: List<Any>? = null
    // Set once that list has opened its first note, or a note was opened or typed into instead.
    private var isPickEnded = false
    private val loadMutex = Mutex()
    private var suggestionsJob: Job? = null
    private val recentSearchMutex = Mutex()
    private var removedRecentSearchIndex = 0

    init {
        viewModelScope.launch {
            preferencesRepository.preferencesChanged().collect {
                if (!isSearching || searchString.isNullOrEmpty()) {
                    loadRecentOrTopTagSuggestions()
                }
            }
        }
    }

    /**
     * Replaces RefreshListTask. Outside search mode, reproduces queryNotes: the selected filter,
     * pinned ordering first, then the preferred sort. While search mode is active, callbacks
     * preserve the active search scope established by [refreshListForSearch].
     */
    fun refreshList(filter: NoteFilter, fromNavSelect: Boolean) {
        this.filter = filter
        if (isSearching) {
            refreshListForSearch()
        } else {
            launchRefresh(filter, pinnedFirst = true, fromNavSelect = fromNavSelect)
        }
    }

    fun refreshListForSearch(debounce: Boolean = false) {
        launchRefresh(
            filter = activeSearchFilter,
            // With nothing typed yet it is still the normal list, pinned notes first.
            pinnedFirst = searchString.isNullOrBlank(),
            fromNavSelect = false,
            debounceMs = if (debounce) SEARCH_DEBOUNCE_MS else 0L,
        )
    }

    fun clearSearchScope() = setSearchScope(NoteFilter.AllNotes)

    fun setSearchScope(scope: NoteFilter) {
        _searchScope.value = scope
        if (isSearching) {
            refreshListForSearch(debounce = false)
        }
    }

    private fun launchRefresh(
        filter: NoteFilter,
        pinnedFirst: Boolean,
        fromNavSelect: Boolean,
        debounceMs: Long = 0L,
    ) {
        val search = searchString
        val openTag = if (isSearching) SearchQueryBuilder.openTag(search) else null
        val list = listKey(filter, pinnedFirst)
        val sequence = ++refreshSequence
        dropSuperseded(list)
        pickedList = list.takeIf { fromNavSelect || it == pickedList }
        if (fromNavSelect) isPickEnded = false
        refreshJob = viewModelScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val sort = preferencesRepository.sortOrder()
            // A name that is a tag means that tag. Any other may be only the start of one.
            val isLastTagPrefix = openTag != null && tagsRepository.isTagMissing(openTag)
            val request = NoteSearchRequest(filter, search, sort, pinnedFirst, isLastTagPrefix)

            // A query can't be interrupted, so they run one at a time, and one cancelled while waiting never starts.
            loadMutex.withLock {
                if (sequence == refreshSequence) {
                    queryJob = coroutineContext.job
                    queriedList = list
                    queriedSort = sort
                    val isPicked = list == pickedList
                    val update = loadListRetrying(request, isPicked)
                    if (isPicked) pickedList = null
                    queryJob = null
                    isQueryDropped = false
                    _noteList.value = update
                }
            }
        }
    }

    fun endPick() {
        isPickEnded = true
    }

    // Whether the picked list, which has now come, may still open its first note. Asked once.
    fun takePick(): Boolean = (!isPickEnded).also { isPickEnded = true }

    // A search is another list even over the same notes, or a drawer pick could finish into it and open a note.
    private fun listKey(filter: NoteFilter, pinnedFirst: Boolean) =
        listOf(filter, searchString.orEmpty(), pinnedFirst, isSearching)

    // The keyboard's search key must not start over a read of these very results, which can take seconds.
    private fun refreshForSubmit() {
        val list = listKey(activeSearchFilter, pinnedFirst = searchString.isNullOrBlank())
        if (queryJob?.isActive != true || queriedList != list) {
            refreshListForSearch()
            return
        }
        val sort = queriedSort
        viewModelScope.launch {
            if (preferencesRepository.sortOrder() != sort) {
                refreshListForSearch()
            }
        }
    }

    private fun dropSuperseded(list: List<Any>) {
        val running = queryJob?.takeIf { it.isActive }
        // Syncs can come faster than a slow query. Dropping each for the next would leave the list unchanged until
        // they stop, so a list drops one running query and shows the one after it.
        if (running != null && (list != queriedList || !isQueryDropped)) {
            isQueryDropped = list == queriedList
            running.cancel()
        }
        // The new refresh covers one that is still waiting.
        if (refreshJob !== running) {
            refreshJob?.cancel()
        }
    }

    private suspend fun loadListRetrying(request: NoteSearchRequest, fromNavSelect: Boolean): NoteListUpdate {
        var attempt = 1
        while (true) {
            try {
                // Read in parts only once: a part of long rows can fail every time a note in it is indexed again.
                return loadList(request, fromNavSelect, inParts = attempt == 1)
            } catch (exception: RuntimeException) {
                if (!exception.isCausedByChangedRows() || attempt++ == MAX_READ_ATTEMPTS) {
                    throw exception
                }
                delay(READ_RETRY_DELAY_MILLIS)
            }
        }
    }

    private suspend fun loadList(request: NoteSearchRequest, fromNavSelect: Boolean, inParts: Boolean): NoteListUpdate {
        // Which list this is. No query and a blank one read the same notes.
        val list = request.copy(rawSearch = request.rawSearch.orEmpty().ifBlank { "" })
        val textSearch = if (inParts) notesRepository.openTextSearch(request) else null
        if (textSearch != null) {
            return loadInParts(textSearch, request.rawSearch, list, fromNavSelect)
        }
        val result = notesRepository.search(request)
        // Nothing of a cancelled refresh is shown, even if its read came back.
        if (!currentCoroutineContext().isActive) {
            (result as? NoteQueryResult.Notes)?.cursor?.close()
            currentCoroutineContext().ensureActive()
        }
        return when (result) {
            is NoteQueryResult.Notes ->
                NoteListUpdate(readCursorItems(result.cursor), result.searchSnapshot, fromNavSelect, list)

            NoteQueryResult.InvalidQuery -> NoteListUpdate(emptyList(), null, fromNavSelect, list)
        }
    }

    private suspend fun loadInParts(
        search: TextSearch,
        searchSnapshot: String?,
        list: NoteSearchRequest,
        fromNavSelect: Boolean,
    ): NoteListUpdate {
        val keys = search.keys
        val items = ArrayList<NoteListItem>(keys.size)
        val oldIndexMarks = OldIndexMarks()
        var firstRows = 0
        // A list that isn't showing yet shows its first rows at once. One that is stays until all of it is read again.
        if (_noteList.value?.request != list && keys.size > FIRST_ROWS) {
            firstRows = FIRST_ROWS
            items += readRows(search, keys.subList(0, firstRows), oldIndexMarks)
            currentCoroutineContext().ensureActive()
            _noteList.value =
                NoteListUpdate(ArrayList(items), searchSnapshot, fromNavSelect, list, isPartial = true)
            // While keys keep coming, the rest of a long result isn't read at all. A short rest follows at once.
            if (keys.size > REST_CHUNK_ROWS) {
                delay(REST_DELAY_MILLIS)
            }
        }
        for (chunk in keys.subList(firstRows, keys.size).chunked(REST_CHUNK_ROWS)) {
            items += readRows(search, chunk, oldIndexMarks)
        }
        return NoteListUpdate(items, searchSnapshot, fromNavSelect && firstRows == 0, list)
    }

    private suspend fun readRows(search: TextSearch, keys: List<String>, marks: OldIndexMarks): List<NoteListItem> {
        val rows = readCursorItems(search.rows(keys), marks).associateBy { it.simperiumKey }
        return keys.mapNotNull(rows::get)
    }

    internal suspend fun readCursorItems(
        cursor: Bucket.ObjectCursor<Note>,
        oldMarks: OldIndexMarks = OldIndexMarks(),
    ): List<NoteListItem> {
        var enteredUse = false
        return try {
            withContext(ioDispatcher) {
                enteredUse = true
                cursor.use { activeCursor ->
                    val items = ArrayList<NoteListItem>(activeCursor.count.coerceAtLeast(0))
                    val titleIndex = activeCursor.getColumnIndex(Note.TITLE_INDEX_NAME)
                    val contentPreviewIndex = activeCursor.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME)
                    val pinnedIndex = activeCursor.getColumnIndex(Note.PINNED_INDEX_NAME)
                    val modifiedIndex = activeCursor.getColumnIndex(Note.MODIFIED_INDEX_NAME)
                    val createdIndex = activeCursor.getColumnIndex(Note.CREATED_INDEX_NAME)
                    val deletedIndex = activeCursor.getColumnIndex(Note.DELETED_PROPERTY)
                    val hasCollaboratorsIndex = activeCursor.getColumnIndex(Note.HAS_COLLABORATORS_INDEX_NAME)
                    val publishedIndex = activeCursor.getColumnIndex(Note.PUBLISHED_INDEX_NAME)
                    val markdownIndex = activeCursor.getColumnIndex(Note.MARKDOWN_INDEX_NAME)
                    val previewIndex = activeCursor.getColumnIndex(Note.PREVIEW_INDEX_NAME)
                    val matchOffsetsIndex = activeCursor.getColumnIndex(MATCH_OFFSETS_COLUMN)
                    val hasMatchColumns = matchOffsetsIndex != -1
                    val matchedTitleIndex = if (hasMatchColumns) {
                        activeCursor.getColumnIndex(Note.MATCHED_TITLE_INDEX_NAME)
                    } else {
                        -1
                    }
                    val matchedContentIndex = if (hasMatchColumns) {
                        activeCursor.getColumnIndex(Note.MATCHED_CONTENT_INDEX_NAME)
                    } else {
                        -1
                    }

                    val oldIndexMarks = lazy { oldMarks.of(activeCursor) }

                    while (activeCursor.moveToNext()) {
                        ensureActive()
                        val cursorKey = activeCursor.simperiumKey
                        val title = readStringColumn(activeCursor, titleIndex)
                        val contentPreview = readStringColumn(activeCursor, contentPreviewIndex)
                        val creationDateMillis = readDateColumn(activeCursor, createdIndex)
                        val modificationDateMillis = readDateColumn(activeCursor, modifiedIndex)
                        val isPinned = readBooleanColumn(activeCursor, pinnedIndex)
                        val isPublished = readBooleanColumn(activeCursor, publishedIndex)
                        val hasCollaborators = readBooleanColumn(activeCursor, hasCollaboratorsIndex)
                        val isDeleted = readBooleanColumn(activeCursor, deletedIndex)
                        val isMarkdownEnabled = readBooleanColumn(activeCursor, markdownIndex)
                        val isPreviewEnabled = readBooleanColumn(activeCursor, previewIndex)

                        val lacksContent = cursorKey == null ||
                            title == null ||
                            contentPreview == null ||
                            creationDateMillis == null ||
                            modificationDateMillis == null ||
                            isPinned == null ||
                            isDeleted == null
                        val lacksMarks = isPublished == null ||
                            hasCollaborators == null ||
                            isMarkdownEnabled == null ||
                            isPreviewEnabled == null

                        // Reading a note in full takes long enough that a library of them leaves the screen empty.
                        val marks = if (!lacksContent && lacksMarks) {
                            oldIndexMarks.value?.let { it[cursorKey] ?: NoteMarks() }
                        } else {
                            null
                        }
                        val note = if (lacksContent || lacksMarks && marks == null) activeCursor.getObject() else null
                        val key = cursorKey ?: note?.simperiumKey ?: continue

                        items.add(
                            NoteListItem(
                                simperiumKey = key,
                                title = title ?: note?.title.orEmpty(),
                                contentPreview = contentPreview ?: note?.contentPreview.orEmpty(),
                                matchedTitle = readStringColumn(activeCursor, matchedTitleIndex),
                                matchedContent = readStringColumn(activeCursor, matchedContentIndex),
                                matchOffsets = if (hasMatchColumns) {
                                    readStringColumn(activeCursor, matchOffsetsIndex)
                                } else {
                                    null
                                },
                                hasMatchColumns = hasMatchColumns,
                                creationDateMillis = creationDateMillis ?: note?.creationDate?.timeInMillis,
                                modificationDateMillis = modificationDateMillis ?: note?.modificationDate?.timeInMillis,
                                isPinned = isPinned ?: (note?.isPinned == true),
                                isPublished = isPublished
                                    ?: marks?.let { it.publishedState != Note.PUBLISHED_INDEX_NONE }
                                    ?: !note?.publishedUrl.isNullOrEmpty(),
                                hasCollaborators = hasCollaborators ?: marks?.hasCollaborators
                                    ?: (note?.hasCollaborators() == true),
                                isDeleted = isDeleted ?: (note?.isDeleted == true),
                                isMarkdownEnabled = isMarkdownEnabled ?: marks?.isMarkdownEnabled
                                    ?: (note?.isMarkdownEnabled == true),
                                isPreviewEnabled = isPreviewEnabled ?: marks?.isPreviewEnabled
                                    ?: (note?.isPreviewEnabled == true),
                            )
                        )
                    }
                    items
                }
            }
        } finally {
            if (!enteredUse) {
                cursor.close()
            }
        }
    }

    private fun readStringColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): String? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null

    // NoteIndexer stores 0 for a note with neither date, which the note itself reads as now.
    private fun readDateColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): Long? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index).takeIf { it != 0L } else null

    private fun readBooleanColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): Boolean? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getInt(index) != 0 else null

    fun searchNotes(searchString: String, isSubmit: Boolean) {
        isSearching = true
        this.searchString = searchString

        if (searchString.isEmpty()) {
            loadRecentOrTopTagSuggestions()
        } else {
            loadTagSuggestions(searchString, debounce = !isSubmit)
        }

        if (isSubmit) refreshForSubmit() else refreshListForSearch(debounce = true)
    }

    fun stopSearching() {
        isSearching = false
        refreshJob?.cancel()
        queryJob?.cancel()
        suggestionsJob?.cancel()
        isQueryDropped = false
        _searchScope.value = NoteFilter.AllNotes
    }

    fun clearSearchQuery() {
        searchString = null
    }

    fun hasSearchQuery(): Boolean = !searchString.isNullOrEmpty()

    fun addRecentSearch(query: String, index: Int) {
        viewModelScope.launch {
            recentSearchMutex.withLock {
                try {
                    preferencesRepository.addRecentSearch(query.trim(), index)
                } catch (exception: SQLiteException) {
                    // The first one creates the preferences, which fails when the storage is full.
                    Log.e(Simplenote.TAG, "Unable to add a recent search", exception)
                }
            }
        }
    }

    fun removeRecentSearch(query: String) {
        viewModelScope.launch {
            recentSearchMutex.withLock {
                removedRecentSearchIndex = preferencesRepository.removeRecentSearch(query)
            }
        }
    }

    fun restoreRemovedRecentSearch(query: String) {
        viewModelScope.launch {
            recentSearchMutex.withLock {
                preferencesRepository.addRecentSearch(query, removedRecentSearchIndex)
            }
        }
    }

    private fun loadRecentOrTopTagSuggestions() {
        suggestionsJob?.cancel()
        suggestionsJob = viewModelScope.launch {
            val recents = preferencesRepository.recentSearches()
            if (recents.isNotEmpty()) {
                ensureActive()
                _suggestions.value = SuggestionsUpdate(
                    recents.map { recent -> Suggestion(recent, Suggestion.Type.HISTORY) },
                    isRecentSearches = true,
                )
            } else {
                val topTags = tagsRepository.suggestTags(SearchQueryBuilder.TAG_PREFIX)
                ensureActive()
                _suggestions.value = SuggestionsUpdate(
                    topTags.map { tagName -> Suggestion(tagName, Suggestion.Type.TAG) },
                    isRecentSearches = false,
                )
            }
        }
    }

    private fun loadTagSuggestions(query: String, debounce: Boolean = true) {
        suggestionsJob?.cancel()
        suggestionsJob = viewModelScope.launch {
            if (debounce) {
                delay(SEARCH_DEBOUNCE_MS)
            }
            val tagQuery = extractTagSuggestionQuery(query)
            val suggestions = tagsRepository.suggestTags(tagQuery)
                .map { tagName -> Suggestion(tagName, Suggestion.Type.TAG) }
            ensureActive()
            _suggestions.value = SuggestionsUpdate(suggestions, isRecentSearches = false)
        }
    }

    private fun extractTagSuggestionQuery(rawQuery: String): String {
        val lastToken = rawQuery.substringAfterLast(' ')
        return when {
            lastToken.equals(SearchQueryBuilder.TAG_PREFIX, ignoreCase = false) -> SearchQueryBuilder.TAG_PREFIX
            lastToken.startsWith(SearchQueryBuilder.TAG_PREFIX) ->
                lastToken.removePrefix(SearchQueryBuilder.TAG_PREFIX)
            else -> lastToken.ifEmpty { rawQuery }
        }
    }

    fun startSelection(key: String) {
        selection.clear()
        selection.add(key)
        saveSelection()
    }

    fun toggleSelection(key: String) {
        if (!selection.remove(key)) {
            selection.add(key)
        }
        saveSelection()
    }

    fun clearSelection() {
        selection.clear()
        saveSelection()
    }

    fun pruneSelection(validKeys: Set<String>) {
        if (selection.retainAll(validKeys)) {
            saveSelection()
        }
    }

    private fun saveSelection() {
        if (selection.isEmpty()) {
            savedStateHandle.remove<ArrayList<String>>(STATE_SELECTED_NOTE_KEYS)
        } else {
            savedStateHandle[STATE_SELECTED_NOTE_KEYS] = ArrayList(selection)
        }
    }

    fun pinNotes(notesToPin: List<String>, notesToUnpin: List<String>, onComplete: Runnable) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                notesRepository.setPinned(notesToPin, true)
                notesRepository.setPinned(notesToUnpin, false)
            }
            if (isActive) {
                onComplete.run()
            }
        }
    }

    fun trashNotes(notesToTrash: List<String>, notesToRestore: List<String>, onComplete: Runnable) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                notesRepository.setTrashed(notesToTrash, true)
                notesRepository.setTrashed(notesToRestore, false)
            }
            if (isActive) {
                onComplete.run()
            }
        }
    }

    // The confirmation can sit open while another device restores a note, which is kept and handed to [onComplete].
    fun permanentlyDeleteNotes(noteIds: List<String>, onComplete: (List<Note>) -> Unit) {
        viewModelScope.launch {
            val kept = withContext(NonCancellable) {
                noteIds.mapNotNull { notesRepository.permanentlyDeleteUnlessRestored(it) }
            }
            if (isActive) {
                onComplete(kept)
            }
        }
    }

    companion object {
        const val STATE_SELECTED_NOTE_KEYS = "selected_note_keys"
        const val MATCH_OFFSETS_COLUMN = "match_offsets"
        const val SEARCH_DEBOUNCE_MS = 150L
        // More than a screen holds.
        const val FIRST_ROWS = 50
        // Longer than the pause between two typed keys.
        const val REST_DELAY_MILLIS = 300L
        // Few enough that one is read in a moment, and fits a cursor window.
        const val REST_CHUNK_ROWS = 500
    }
}

/**
 * One refresh delivery containing immutable [NoteListItem] rows. Re-submitting the list on sticky
 * LiveData redelivery is idempotent, while one-shot post-refresh side effects (nav selection,
 * trash menu refresh, pending note selection) are latched by [consumeSideEffects].
 */
class NoteListUpdate(
    val items: List<NoteListItem>,
    val searchSnapshot: String?,
    val isFromNavSelect: Boolean,
    val request: NoteSearchRequest? = null,
    /** Only the first rows of a search. All of them follow. */
    val isPartial: Boolean = false,
) {
    private val sideEffectsConsumed = AtomicBoolean(false)

    fun consumeSideEffects(): Boolean = !sideEffectsConsumed.getAndSet(true)
}

class SuggestionsUpdate(val suggestions: List<Suggestion>, val isRecentSearches: Boolean)
