package com.automattic.simplenote.viewmodels

import android.database.sqlite.SQLiteFullException
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteIndexer
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.repositories.TextSearch
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Calendar

@ExperimentalCoroutinesApi
class NoteListViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(StandardTestDispatcher())

    private val notesRepository = FakeNotesRepository()
    private val preferencesRepository = FakePreferencesRepository()
    private val tagsRepository = FakeTagsRepository()
    private val viewModelStore = ViewModelStore()

    private val viewModel by lazy {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = NoteListViewModel(
                notesRepository,
                preferencesRepository,
                tagsRepository,
                coroutinesTestRule.testDispatcher,
            ) as T
        }
        ViewModelProvider(viewModelStore, factory)[NoteListViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    private fun advanceUntilIdle() = coroutinesTestRule.testDispatcher.scheduler.advanceUntilIdle()

    private fun runCurrent() = coroutinesTestRule.testDispatcher.scheduler.runCurrent()

    private fun advanceTimeBy(millis: Long) = coroutinesTestRule.testDispatcher.scheduler.advanceTimeBy(millis)

    private fun suggestionPairs() = requireNotNull(viewModel.suggestions.value).suggestions
        .map { suggestion -> suggestion.name to suggestion.type }

    @Test
    fun refreshBuildsAPinnedFirstRequestForEveryFilterWhenNotSearching() {
        preferencesRepository.sort = SortOrder.CREATED_ASC
        val filters = listOf(
            NoteFilter.AllNotes,
            NoteFilter.Trash,
            NoteFilter.Untagged,
            NoteFilter.InTag("shopping"),
        )

        for (filter in filters) {
            notesRepository.results.add(NoteQueryResult.InvalidQuery)
            viewModel.refreshList(filter, false)
            advanceUntilIdle()
        }

        assertEquals(
            filters.map { filter ->
                NoteSearchRequest(filter, null, SortOrder.CREATED_ASC, pinnedFirst = true)
            },
            notesRepository.requests
        )
        assertEquals(NoteFilter.InTag("shopping"), viewModel.filter)
    }

    @Test
    fun notesResultIsMappedClosedAndDeliveredWithNavFlagAndOneShotLatch() {
        val created = Calendar.getInstance().apply { timeInMillis = 1_700_000_000_000L }
        val modified = Calendar.getInstance().apply { timeInMillis = 1_700_000_500_000L }
        val note = mockNote(
            key = "note-1",
            creationDate = created,
            modificationDate = modified,
            isPinned = true,
            publishedUrl = "http://simp.ly/p/abc",
            hasCollaborators = true,
            isDeleted = false,
            isMarkdownEnabled = true,
            isPreviewEnabled = true,
        )
        val cursor = cursorWithRows(
            listOf(
                CursorRow(
                    key = "note-1",
                    note = note,
                    title = "Shopping list",
                    contentPreview = "Milk and eggs",
                )
            ),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(cursor, null))

        viewModel.refreshList(NoteFilter.AllNotes, true)
        advanceUntilIdle()

        val update = requireNotNull(viewModel.noteList.value)
        assertEquals(
            listOf(
                NoteListItem(
                    simperiumKey = "note-1",
                    title = "Shopping list",
                    contentPreview = "Milk and eggs",
                    matchedTitle = null,
                    matchedContent = null,
                    matchOffsets = null,
                    hasMatchColumns = false,
                    creationDateMillis = 1_700_000_000_000L,
                    modificationDateMillis = 1_700_000_500_000L,
                    isPinned = true,
                    isPublished = true,
                    hasCollaborators = true,
                    isDeleted = false,
                    isMarkdownEnabled = true,
                    isPreviewEnabled = true,
                )
            ),
            update.items
        )
        assertNull(update.searchSnapshot)
        assertTrue(update.isFromNavSelect)
        assertTrue(update.consumeSideEffects())
        assertFalse("Side effects must run once per refresh delivery", update.consumeSideEffects())
        verify(cursor).close()
    }

    @Test
    fun searchCursorRowsPreserveMatchColumnsAndCloseCursor() {
        val note = mockNote(key = "match-1", isPinned = false)
        val cursor = cursorWithRows(
            listOf(
                CursorRow(
                    key = "match-1",
                    note = note,
                    title = "Project plan",
                    contentPreview = "Ship the recycler migration",
                    matchedTitle = "Project <match>plan</match>",
                    matchedContent = "Ship the <match>recycler</match> migration",
                    matchOffsets = "0 0 8 4 1 0 9 8",
                )
            ),
            includeSearchColumns = true,
        )
        notesRepository.results.add(NoteQueryResult.Notes(cursor, "plan recycler"))

        viewModel.searchNotes("plan recycler", isSubmit = true)
        advanceUntilIdle()

        val update = requireNotNull(viewModel.noteList.value)
        assertEquals("plan recycler", update.searchSnapshot)
        assertEquals(1, update.items.size)
        val item = update.items.single()
        assertEquals("match-1", item.simperiumKey)
        assertTrue(item.hasMatchColumns)
        assertEquals("Project <match>plan</match>", item.matchedTitle)
        assertEquals("Ship the <match>recycler</match> migration", item.matchedContent)
        assertEquals("0 0 8 4 1 0 9 8", item.matchOffsets)
        verify(cursor).close()
    }

    @Test
    fun projectedCursorRowsPopulateAllMetadataWithoutCallingGetObject() = runTest(coroutinesTestRule.testDispatcher) {
        val cursor = projectedCursorWithRows(
            listOf(
                ProjectedCursorRow(
                    key = "indexed-1",
                    title = "Indexed Title",
                    contentPreview = "Indexed preview body",
                    createdMillis = 1_700_000_000_000L,
                    modifiedMillis = 1_700_000_500_000L,
                    isPinned = true,
                    isPublished = true,
                    hasCollaborators = true,
                    isDeleted = false,
                    isMarkdownEnabled = true,
                    isPreviewEnabled = true,
                )
            )
        )

        val items = viewModel.readCursorItems(cursor)

        assertEquals(
            listOf(
                NoteListItem(
                    simperiumKey = "indexed-1",
                    title = "Indexed Title",
                    contentPreview = "Indexed preview body",
                    matchedTitle = null,
                    matchedContent = null,
                    matchOffsets = null,
                    hasMatchColumns = false,
                    creationDateMillis = 1_700_000_000_000L,
                    modificationDateMillis = 1_700_000_500_000L,
                    isPinned = true,
                    isPublished = true,
                    hasCollaborators = true,
                    isDeleted = false,
                    isMarkdownEnabled = true,
                    isPreviewEnabled = true,
                )
            ),
            items,
        )
        verify(cursor, never()).getObject()
        verify(cursor).close()
    }

    @Test
    fun nullNewIndexColumnFallsBackToGetObjectPerRow() = runTest(coroutinesTestRule.testDispatcher) {
        val fallbackNote = mockNote(
            key = "legacy-1",
            isPinned = true,
            publishedUrl = "http://simp.ly/p/legacy",
            hasCollaborators = true,
            isDeleted = false,
            isMarkdownEnabled = true,
            isPreviewEnabled = false,
        )
        val cursor = projectedCursorWithRows(
            listOf(
                ProjectedCursorRow(
                    key = "legacy-1",
                    title = "Legacy Title",
                    contentPreview = "Legacy preview",
                    createdMillis = 1_700_000_000_000L,
                    modifiedMillis = 1_700_000_500_000L,
                    isPinned = true,
                    isPublished = null,
                    hasCollaborators = null,
                    isDeleted = false,
                    isMarkdownEnabled = null,
                    isPreviewEnabled = null,
                    fallbackNote = fallbackNote,
                )
            )
        )

        val items = viewModel.readCursorItems(cursor)

        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("legacy-1", item.simperiumKey)
        assertEquals("Legacy Title", item.title)
        assertTrue(item.isPublished)
        assertTrue(item.hasCollaborators)
        assertTrue(item.isMarkdownEnabled)
        assertFalse(item.isPreviewEnabled)
        verify(cursor).getObject()
        verify(cursor).close()
    }

    @Test
    fun aLinkWithoutTheTagStillMarksTheListRow() = runTest(coroutinesTestRule.testDispatcher) {
        val unpublishing = Note("unpublishing").apply { setProperty(Note.PUBLISH_URL_PROPERTY, "abc123") }
        val indexed = NoteIndexer().index(unpublishing).first { it.name == Note.PUBLISHED_INDEX_NAME }.value
        val cursor = projectedCursorWithRows(listOf(indexedRow("unpublishing")))
        doReturn(indexed as? Int ?: 0).whenever(cursor).getInt(7)

        assertTrue(viewModel.readCursorItems(cursor).single().isPublished)
        verify(cursor, never()).getObject()
    }

    @Test
    fun aNoteWithNeitherDateShowsTheNotesOwnDatesNotTheIndexedZero() = runTest(coroutinesTestRule.testDispatcher) {
        val row = indexedRow("undated").copy(createdMillis = 0L, modifiedMillis = 0L, fallbackNote = Note("undated"))
        val before = System.currentTimeMillis() - 1_000

        val item = viewModel.readCursorItems(projectedCursorWithRows(listOf(row))).single()

        assertTrue("created ${item.creationDateMillis}", item.creationDateMillis!! >= before)
        assertTrue("modified ${item.modificationDateMillis}", item.modificationDateMillis!! >= before)
    }

    @Test
    fun invalidQueryIsDeliveredAsEmptyListWithNullSearchSnapshot() {
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.searchNotes("t/", isSubmit = false)

        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        val update = requireNotNull(viewModel.noteList.value)
        assertEquals(emptyList<NoteListItem>(), update.items)
        assertNull(update.searchSnapshot)
        assertFalse(update.isFromNavSelect)
    }

    @Test
    fun consecutiveRefreshesCloseEveryCursorImmediately() {
        val firstCursor = emptyCursor()
        notesRepository.results.add(NoteQueryResult.Notes(firstCursor, null))
        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        val secondCursor = emptyCursor()
        notesRepository.results.add(NoteQueryResult.Notes(secondCursor, null))
        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        verify(firstCursor).close()
        verify(secondCursor).close()
    }

    @Test
    fun cursorIsClosedEvenWhenReadingRowsThrows() = runTest(coroutinesTestRule.testDispatcher) {
        val failingCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(failingCursor.count).thenReturn(1)
        whenever(failingCursor.getColumnIndex(any())).thenReturn(-1)
        whenever(failingCursor.moveToNext()).thenReturn(true)
        whenever(failingCursor.getObject()).thenThrow(IllegalStateException("corrupt row"))

        try {
            viewModel.readCursorItems(failingCursor)
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // Expected from test cursor failure.
        }

        verify(failingCursor).close()
    }

    @Test
    fun theListIsReadAgainWhenItsRowsChangedDuringTheRead() {
        val failingCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(failingCursor.getColumnIndex(any())).thenReturn(-1)
        whenever(failingCursor.moveToNext()).thenReturn(true)
        whenever(failingCursor.getObject()).thenThrow(IllegalStateException("Couldn't read row 33, col 2"))
        val cursor = cursorWithRows(
            listOf(CursorRow(key = "note", note = mockNote("note"), title = "Note", contentPreview = "")),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(failingCursor, null))
        notesRepository.results.add(NoteQueryResult.Notes(cursor, null))

        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        assertEquals(listOf("note"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
        assertEquals(2, notesRepository.requests.size)
        verify(failingCursor).close()
        verify(cursor).close()
    }

    @Test
    fun aNewerRefreshCancelsTheSuspendedOneAndOnlyTheNewerResultArrives() {
        val gate = CompletableDeferred<NoteQueryResult>()
        notesRepository.gates.add(gate)
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()
        assertNull("First refresh must still be suspended", viewModel.noteList.value)

        val secondCursor = cursorWithRows(
            listOf(CursorRow(key = "newer", note = mockNote("newer"), title = "Newer", contentPreview = "Body")),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(secondCursor, null))
        viewModel.refreshList(NoteFilter.Trash, false)
        advanceUntilIdle()

        assertEquals(1, notesRepository.cancelledSearches)
        assertEquals(listOf("newer"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
        verify(secondCursor).close()

        gate.complete(NoteQueryResult.InvalidQuery)
        advanceUntilIdle()
        assertEquals(listOf("newer"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
    }

    @Test
    fun aStaleResultThatSurvivesCancellationIsClosedAndNeverDelivered() {
        val staleCursor = cursorWithRows(
            listOf(CursorRow(key = "stale", note = mockNote("stale"), title = "Stale", contentPreview = "")),
            includeSearchColumns = false,
        )
        val gate = CompletableDeferred<NoteQueryResult>()
        notesRepository.gates.add(gate)
        notesRepository.resultSwallowingCancellation = NoteQueryResult.Notes(staleCursor, null)
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()

        val newerCursor = cursorWithRows(
            listOf(CursorRow(key = "fresh", note = mockNote("fresh"), title = "Fresh", contentPreview = "")),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(newerCursor, null))
        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        assertEquals(listOf("fresh"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
        verify(staleCursor).close()
        verify(newerCursor).close()
    }

    @Test
    fun aSearchCoversAllNotesWhereverItStartsAndStaysThatWayThroughASync() {
        preferencesRepository.sort = SortOrder.MODIFIED_ASC
        for (place in listOf(NoteFilter.InTag("shopping"), NoteFilter.Untagged, NoteFilter.Trash)) {
            viewModel.stopSearching()
            viewModel.clearSearchQuery()
            notesRepository.results.add(NoteQueryResult.InvalidQuery)
            viewModel.refreshList(place, false)
            advanceUntilIdle()
            notesRepository.requests.clear()

            notesRepository.results.add(NoteQueryResult.InvalidQuery)
            viewModel.searchNotes("hello", isSubmit = true)
            advanceUntilIdle()
            // What a sync or a save does.
            notesRepository.results.add(NoteQueryResult.InvalidQuery)
            viewModel.refreshList(place, false)
            advanceUntilIdle()

            val allNotes = NoteSearchRequest(NoteFilter.AllNotes, "hello", SortOrder.MODIFIED_ASC, pinnedFirst = false)
            assertEquals(listOf(allNotes, allNotes), notesRepository.requests)
        }
    }

    @Test
    fun aNarrowedSearchIsWidenedToAllNotesAgain() {
        preferencesRepository.sort = SortOrder.MODIFIED_ASC
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.refreshList(NoteFilter.InTag("shopping"), false)
        advanceUntilIdle()

        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.searchNotes("hello tag:x", isSubmit = true)
        advanceUntilIdle()

        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.setSearchScope(NoteFilter.InTag("shopping"))
        advanceUntilIdle()

        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.clearSearchScope()
        advanceUntilIdle()

        assertEquals(
            listOf(
                NoteSearchRequest(NoteFilter.InTag("shopping"), null, SortOrder.MODIFIED_ASC, pinnedFirst = true),
                NoteSearchRequest(NoteFilter.AllNotes, "hello tag:x", SortOrder.MODIFIED_ASC, pinnedFirst = false),
                NoteSearchRequest(
                    NoteFilter.InTag("shopping"), "hello tag:x", SortOrder.MODIFIED_ASC, pinnedFirst = false,
                ),
                NoteSearchRequest(NoteFilter.AllNotes, "hello tag:x", SortOrder.MODIFIED_ASC, pinnedFirst = false),
            ),
            notesRepository.requests
        )
        assertEquals(NoteFilter.InTag("shopping"), viewModel.filter)
        assertEquals(NoteFilter.AllNotes, viewModel.searchScope.value)
    }

    @Test
    fun activeSearchRefreshesPreserveSearchScopeUntilCleared() {
        preferencesRepository.sort = SortOrder.CREATED_ASC
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.refreshList(NoteFilter.InTag("shopping"), false)
        advanceUntilIdle()

        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.searchNotes("hello tag:x", isSubmit = true)
        advanceUntilIdle()

        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.setSearchScope(NoteFilter.InTag("shopping"))
        advanceUntilIdle()

        val filters = listOf(NoteFilter.InTag("shopping"), NoteFilter.Trash)
        for (filter in filters) {
            notesRepository.results.add(NoteQueryResult.InvalidQuery)
            viewModel.refreshList(filter, true)
            advanceUntilIdle()
        }

        assertEquals(
            listOf(
                NoteSearchRequest(NoteFilter.InTag("shopping"), null, SortOrder.CREATED_ASC, pinnedFirst = true),
                NoteSearchRequest(NoteFilter.AllNotes, "hello tag:x", SortOrder.CREATED_ASC, pinnedFirst = false),
                NoteSearchRequest(
                    NoteFilter.InTag("shopping"), "hello tag:x", SortOrder.CREATED_ASC, pinnedFirst = false,
                ),
                NoteSearchRequest(
                    NoteFilter.InTag("shopping"), "hello tag:x", SortOrder.CREATED_ASC, pinnedFirst = false,
                ),
                NoteSearchRequest(
                    NoteFilter.InTag("shopping"), "hello tag:x", SortOrder.CREATED_ASC, pinnedFirst = false,
                ),
            ),
            notesRepository.requests
        )
        assertEquals(NoteFilter.Trash, viewModel.filter)
        assertFalse(requireNotNull(viewModel.noteList.value).isFromNavSelect)
    }

    @Test
    fun stoppingSearchRestoresSelectedFilterAndPinnedOrderingBeforeClearingTheQuery() {
        val filter = NoteFilter.InTag("shopping")
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.refreshList(filter, false)
        advanceUntilIdle()

        viewModel.searchNotes("hello", isSubmit = false)
        viewModel.stopSearching()
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.refreshList(filter, false)
        advanceUntilIdle()

        viewModel.clearSearchQuery()
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        viewModel.refreshList(filter, false)
        advanceUntilIdle()

        assertEquals(
            listOf(
                NoteSearchRequest(filter, null, SortOrder.MODIFIED_DESC, pinnedFirst = true),
                NoteSearchRequest(filter, "hello", SortOrder.MODIFIED_DESC, pinnedFirst = true),
                NoteSearchRequest(filter, null, SortOrder.MODIFIED_DESC, pinnedFirst = true),
            ),
            notesRepository.requests
        )
    }

    @Test
    fun typingDebouncesLiveSearchAndCancelsSupersededKeystrokes() {
        notesRepository.echoSearchSnapshot = true

        viewModel.searchNotes("m", isSubmit = false)
        coroutinesTestRule.testDispatcher.scheduler.advanceTimeBy(100)
        runCurrent()
        assertEquals(emptyList<NoteSearchRequest>(), notesRepository.requests)

        viewModel.searchNotes("me", isSubmit = false)
        coroutinesTestRule.testDispatcher.scheduler.advanceTimeBy(100)
        runCurrent()
        assertEquals(emptyList<NoteSearchRequest>(), notesRepository.requests)

        viewModel.searchNotes("meeting", isSubmit = false)
        coroutinesTestRule.testDispatcher.scheduler.advanceTimeBy(NoteListViewModel.SEARCH_DEBOUNCE_MS)
        advanceUntilIdle()

        assertEquals(
            listOf(NoteSearchRequest(NoteFilter.AllNotes, "meeting", SortOrder.MODIFIED_DESC, pinnedFirst = false)),
            notesRepository.requests,
        )
        assertEquals("meeting", requireNotNull(viewModel.noteList.value).searchSnapshot)
        assertTrue(viewModel.isSearching)
        assertEquals("meeting", viewModel.searchString)
    }

    @Test
    fun aWordSearchShowsItsFirstRowsAndThenAllOfThem() {
        val search = FakeTextSearch(numberedKeys(1_100))
        notesRepository.textSearches.add(search)
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        runCurrent()
        assertEquals(listOf(50), shown.map { it.items.size })
        assertTrue(shown.single().isPartial)

        advanceUntilIdle()
        assertEquals(listOf(50, 1_100), shown.map { it.items.size })
        assertFalse(shown.last().isPartial)
        assertEquals(search.keys, shown.last().items.map { it.simperiumKey })
        assertEquals(shown.first().request, shown.last().request)
        assertEquals(listOf(50, 500, 500, 50), search.reads.map { it.size })
    }

    @Test
    fun theRestOfAShortSearchIsReadWithoutAPause() {
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(500)))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        runCurrent()

        assertEquals(listOf(50, 500), shown.map { it.items.size })
        assertTrue(shown.first().isPartial)
        assertFalse(shown.last().isPartial)
    }

    @Test
    fun theRestOfALongerSearchIsReadAfterThePause() {
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(501)))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        advanceTimeBy(299)
        assertEquals(listOf(50), shown.map { it.items.size })

        advanceUntilIdle()
        assertEquals(listOf(50, 501), shown.map { it.items.size })
    }

    @Test
    fun aSearchThatFitsTheFirstRowsIsShownOnce() {
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(50)))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()

        assertEquals(listOf(50), shown.map { it.items.size })
        assertFalse(shown.single().isPartial)
    }

    @Test
    fun theRestOfALongSearchIsNotReadWhileKeysKeepComing() {
        val first = FakeTextSearch(numberedKeys(600))
        notesRepository.textSearches.add(first)
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(10)))

        viewModel.searchNotes("n", isSubmit = true)
        advanceTimeBy(250)
        viewModel.searchNotes("ne", isSubmit = true)
        advanceUntilIdle()

        assertEquals(1, first.reads.size)
        assertEquals(10, viewModel.noteList.value?.items?.size)
    }

    @Test
    fun aNewKeyDoesNotWaitForTheRestOfTheLastSearch() {
        val never = CompletableDeferred<Unit>()
        val first = FakeTextSearch(numberedKeys(120), restGate = never)
        notesRepository.textSearches.add(first)
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(10)))

        viewModel.searchNotes("n", isSubmit = true)
        advanceUntilIdle()
        assertEquals(2, first.reads.size)
        viewModel.searchNotes("ne", isSubmit = true)
        advanceUntilIdle()

        assertEquals(10, viewModel.noteList.value?.items?.size)
        assertEquals(1, first.cancelledReads)
    }

    @Test
    fun syncsDuringASearchNeverCutItShortAndOneIsLetFinish() {
        val gates = List(2) { CompletableDeferred<Unit>() }
        val first = FakeTextSearch(numberedKeys(120), restGate = CompletableDeferred())
        val second = FakeTextSearch(numberedKeys(121), firstGate = gates[0])
        val third = FakeTextSearch(numberedKeys(122), firstGate = gates[1])
        notesRepository.textSearches.addAll(listOf(first, second, third))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()
        // A sync drops the read in progress once.
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()
        // The next waits for it.
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()
        gates[0].complete(Unit)
        runCurrent()

        assertEquals(listOf(50, 121), shown.map { it.items.size })
        gates[1].complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(50, 121, 122), shown.map { it.items.size })
    }

    @Test
    fun rowsKeepTheOrderOfTheSearchAndOneThatStoppedMatchingIsLeftOut() {
        val search = FakeTextSearch(numberedKeys(120)) { keys ->
            // As the database may give them: in any order, one twice, one gone.
            (keys.reversed() + keys.first()).filter { it != "n0070" }
        }
        notesRepository.textSearches.add(search)

        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()

        assertEquals(search.keys - "n0070", viewModel.noteList.value?.items?.map { it.simperiumKey })
    }

    @Test
    fun aSearchWithAPartThatCannotBeReadIsThenReadWhole() {
        val keys = numberedKeys(120)
        notesRepository.textSearches.add(
            FakeTextSearch(keys) { asked ->
                check(asked.first() == keys.first()) { "Couldn't read row 0, col 0 from CursorWindow" }
                asked
            }
        )
        val another = FakeTextSearch(keys)
        notesRepository.textSearches.add(another)
        val rows = keys.map { CursorRow(key = it, note = mockNote(it), title = it, contentPreview = "") }
        notesRepository.results.add(NoteQueryResult.Notes(cursorWithRows(rows, includeSearchColumns = false), "needle"))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()

        assertEquals(listOf(50, 120), shown.map { it.items.size })
        assertFalse(shown.last().isPartial)
        assertEquals(1, notesRepository.requests.size)
        assertTrue(another.reads.isEmpty())
    }

    @Test
    fun theSearchKeyLeavesTheReadOfTheSameResultsRunning() {
        val rest = CompletableDeferred<Unit>()
        val search = FakeTextSearch(numberedKeys(120), restGate = rest)
        notesRepository.textSearches.add(search)
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(10)))
        val shown = shownLists()

        viewModel.searchNotes("needle", isSubmit = false)
        advanceUntilIdle()
        viewModel.searchNotes("needle", isSubmit = true)
        runCurrent()
        rest.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(50, 120), shown.map { it.items.size })
        assertEquals(0, search.cancelledReads)
        assertEquals(1, notesRepository.textSearches.size)
    }

    @Test
    fun theSearchKeyStartsAReadThatIsStillWaitingAtOnce() {
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(10)))
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(20)))

        viewModel.searchNotes("needle", isSubmit = false)
        runCurrent()
        viewModel.searchNotes("needle", isSubmit = true)
        runCurrent()
        assertEquals(10, viewModel.noteList.value?.items?.size)
        advanceUntilIdle()

        assertEquals(1, notesRepository.textSearches.size)
    }

    @Test
    fun theSearchKeyReadsAgainAfterTheSortOrderChanged() {
        val first = FakeTextSearch(numberedKeys(120), restGate = CompletableDeferred())
        notesRepository.textSearches.add(first)
        notesRepository.textSearches.add(FakeTextSearch(numberedKeys(10)))

        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()
        preferencesRepository.sort = SortOrder.MODIFIED_ASC
        viewModel.searchNotes("needle", isSubmit = true)
        advanceUntilIdle()

        assertEquals(10, viewModel.noteList.value?.items?.size)
        assertEquals(1, first.cancelledReads)
    }

    private fun numberedKeys(count: Int) = List(count) { "n%04d".format(it) }

    private fun shownLists(): List<NoteListUpdate> {
        val shown = mutableListOf<NoteListUpdate>()
        viewModel.noteList.observeForever { shown += it }
        return shown
    }

    // [firstGate] holds the first read back and [restGate] the later ones.
    private inner class FakeTextSearch(
        override val keys: List<String>,
        private val firstGate: CompletableDeferred<Unit>? = null,
        private val restGate: CompletableDeferred<Unit>? = null,
        private val found: (List<String>) -> List<String> = { it },
    ) : TextSearch {
        val reads = mutableListOf<List<String>>()
        var cancelledReads = 0

        override suspend fun rows(keys: List<String>): Bucket.ObjectCursor<Note> {
            reads.add(keys)
            try {
                (if (reads.size == 1) firstGate else restGate)?.await()
            } catch (exception: CancellationException) {
                cancelledReads++
                throw exception
            }
            return cursorWithRows(
                found(keys).map { CursorRow(key = it, note = mockNote(it), title = it, contentPreview = "") },
                includeSearchColumns = false,
            )
        }
    }

    @Test
    fun oneQueryRunsAtATimeAndASupersededOneNeverStarts() {
        notesRepository.isBlocking = true
        val gate = CompletableDeferred<NoteQueryResult>()
        notesRepository.gates.add(gate)
        repeat(2) { notesRepository.results.add(NoteQueryResult.InvalidQuery) }

        for (query in listOf("a", "ab", "abc")) {
            viewModel.searchNotes(query, isSubmit = true)
            runCurrent()
        }
        assertEquals(listOf("a"), notesRepository.requests.map { it.rawSearch })

        gate.complete(NoteQueryResult.InvalidQuery)
        advanceUntilIdle()
        assertEquals(listOf("a", "abc"), notesRepository.requests.map { it.rawSearch })
    }

    @Test
    fun syncsThatKeepOvertakingTheQueryDoNotKeepTheListFromShowing() {
        notesRepository.isBlocking = true
        val gates = List(3) { CompletableDeferred<NoteQueryResult>() }
        notesRepository.gates.addAll(gates)
        fun found(key: String) = NoteQueryResult.Notes(
            cursorWithRows(
                listOf(CursorRow(key = key, note = mockNote(key), title = key, contentPreview = "")),
                includeSearchColumns = false,
            ),
            null,
        )
        fun sync() {
            viewModel.refreshList(NoteFilter.AllNotes, false)
            runCurrent()
        }

        sync()
        sync()
        gates[0].complete(found("first"))
        runCurrent()
        sync()
        gates[1].complete(found("second"))
        runCurrent()

        assertEquals(listOf("second"), viewModel.noteList.value?.items?.map { it.simperiumKey })

        gates[2].complete(found("third"))
        advanceUntilIdle()
        assertEquals(listOf("third"), viewModel.noteList.value?.items?.map { it.simperiumKey })
    }

    @Test
    fun openingSearchDropsADrawerPicksQueryEvenWhenItWasLeftToFinish() {
        notesRepository.isBlocking = true
        val gates = List(2) { CompletableDeferred<NoteQueryResult>() }
        notesRepository.gates.addAll(gates)
        notesRepository.results.add(NoteQueryResult.InvalidQuery)
        val shown = mutableListOf<NoteListUpdate>()
        viewModel.noteList.observeForever { shown += it }

        // A sync's query, which the drawer pick overtakes, so that nothing drops the pick's own.
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()
        viewModel.refreshList(NoteFilter.AllNotes, true)
        runCurrent()
        gates[0].complete(NoteQueryResult.InvalidQuery)
        runCurrent()
        viewModel.searchNotes("", isSubmit = false)
        gates[1].complete(NoteQueryResult.InvalidQuery)
        advanceUntilIdle()

        // The pick's would open a note beside the search.
        assertEquals(listOf(false), shown.map { it.isFromNavSelect })
    }

    @Test
    fun aSearchWithNothingTypedReadsTheNormalList() {
        preferencesRepository.sort = SortOrder.MODIFIED_ASC
        repeat(2) { notesRepository.results.add(NoteQueryResult.InvalidQuery) }

        viewModel.searchNotes("", isSubmit = false)
        advanceUntilIdle()
        viewModel.searchNotes("  ", isSubmit = false)
        advanceUntilIdle()

        assertEquals(listOf(true, true), notesRepository.requests.map { it.pinnedFirst })
    }

    @Test
    fun aRecentSearchIsStoredWithoutTheSpacesAroundIt() {
        viewModel.addRecentSearch(" tag:work ", 0)
        advanceUntilIdle()

        assertEquals(listOf("tag:work" to 0), preferencesRepository.addedRecents)
    }

    @Test
    fun aSearchRefreshSupersedesAnInFlightPlainRefresh() {
        val gate = CompletableDeferred<NoteQueryResult>()
        notesRepository.gates.add(gate)
        viewModel.refreshList(NoteFilter.AllNotes, false)
        runCurrent()

        val searchCursor = cursorWithRows(
            listOf(CursorRow(key = "found", note = mockNote("found"), title = "Found", contentPreview = "")),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(searchCursor, "hello"))
        viewModel.searchNotes("hello", isSubmit = true)
        advanceUntilIdle()

        assertEquals(1, notesRepository.cancelledSearches)
        assertEquals("hello", requireNotNull(viewModel.noteList.value).searchSnapshot)
        assertEquals(listOf("found"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
        verify(searchCursor).close()
    }

    @Test
    fun anOrdinaryRefreshSupersedesAnInFlightSearchWithoutChangingItsQueryShape() {
        val gate = CompletableDeferred<NoteQueryResult>()
        notesRepository.gates.add(gate)
        viewModel.searchNotes("hello", isSubmit = true)
        runCurrent()

        val plainCursor = cursorWithRows(
            listOf(CursorRow(key = "plain", note = mockNote("plain"), title = "Plain", contentPreview = "")),
            includeSearchColumns = false,
        )
        notesRepository.results.add(NoteQueryResult.Notes(plainCursor, "hello"))
        viewModel.refreshList(NoteFilter.InTag("shopping"), false)
        advanceUntilIdle()

        assertEquals(1, notesRepository.cancelledSearches)
        assertEquals(listOf("plain"), requireNotNull(viewModel.noteList.value).items.map { it.simperiumKey })
        assertEquals(
            NoteSearchRequest(NoteFilter.AllNotes, "hello", SortOrder.MODIFIED_DESC, pinnedFirst = false),
            notesRepository.requests.last()
        )
        verify(plainCursor).close()
    }

    @Test
    fun theDeliveredSnapshotTracksTheRequestNotTheLiveSearchState() {
        notesRepository.echoSearchSnapshot = true

        viewModel.searchNotes("hello", isSubmit = true)
        advanceUntilIdle()
        assertEquals("hello", requireNotNull(viewModel.noteList.value).searchSnapshot)

        viewModel.stopSearching()
        viewModel.clearSearchQuery()
        viewModel.refreshList(NoteFilter.AllNotes, false)
        advanceUntilIdle()

        assertNull(requireNotNull(viewModel.noteList.value).searchSnapshot)
    }

    @Test
    fun searchStateFollowsTheLegacyFieldSemantics() {
        assertFalse(viewModel.isSearching)
        assertFalse(viewModel.hasSearchQuery())

        viewModel.searchNotes("", isSubmit = false)
        assertTrue(viewModel.isSearching)
        assertFalse("An empty query is not a search query", viewModel.hasSearchQuery())

        viewModel.searchNotes("hello", isSubmit = false)
        assertTrue(viewModel.hasSearchQuery())

        viewModel.stopSearching()
        assertFalse(viewModel.isSearching)
        assertTrue("Stopping search mode keeps the query until it is cleared", viewModel.hasSearchQuery())

        viewModel.clearSearchQuery()
        assertFalse(viewModel.hasSearchQuery())
        assertNull(viewModel.searchString)
    }

    @Test
    fun anEmptyQueryFeedsTheRecentSearches() {
        notesRepository.echoSearchSnapshot = true
        preferencesRepository.recents = listOf("alpha", "beta")

        viewModel.searchNotes("", isSubmit = false)
        advanceUntilIdle()

        assertTrue(requireNotNull(viewModel.suggestions.value).isRecentSearches)
        assertEquals(
            listOf("alpha" to Suggestion.Type.HISTORY, "beta" to Suggestion.Type.HISTORY),
            suggestionPairs()
        )
    }

    @Test
    fun anEmptyQueryWithNoHistoryFallsBackToTopTagChips() {
        notesRepository.echoSearchSnapshot = true
        preferencesRepository.recents = emptyList()
        tagsRepository.suggestions = listOf("work", "meetings", "team")

        viewModel.searchNotes("", isSubmit = false)
        advanceUntilIdle()

        assertFalse(requireNotNull(viewModel.suggestions.value).isRecentSearches)
        assertEquals("tag:", tagsRepository.queries.single())
        assertEquals(
            listOf(
                "work" to Suggestion.Type.TAG,
                "meetings" to Suggestion.Type.TAG,
                "team" to Suggestion.Type.TAG,
            ),
            suggestionPairs()
        )
    }

    @Test
    fun aTypedQueryFeedsMatchingTagChips() {
        notesRepository.echoSearchSnapshot = true
        tagsRepository.suggestions = listOf("grocery", "groceries")

        viewModel.searchNotes("gro", isSubmit = false)
        advanceUntilIdle()

        assertEquals("gro", tagsRepository.queries.single())
        assertFalse(requireNotNull(viewModel.suggestions.value).isRecentSearches)
        assertEquals(
            listOf(
                "grocery" to Suggestion.Type.TAG,
                "groceries" to Suggestion.Type.TAG,
            ),
            suggestionPairs()
        )
    }

    @Test
    fun aNewerSuggestionLoadSupersedesTheInFlightOne() {
        notesRepository.echoSearchSnapshot = true
        val gate = CompletableDeferred<List<String>>()
        tagsRepository.gates.add(gate)
        viewModel.searchNotes("a", isSubmit = false)
        advanceTimeBy(NoteListViewModel.SEARCH_DEBOUNCE_MS)
        runCurrent()

        tagsRepository.suggestions = listOf("about")
        viewModel.searchNotes("ab", isSubmit = false)
        advanceUntilIdle()

        assertEquals(
            listOf("about" to Suggestion.Type.TAG),
            suggestionPairs()
        )

        gate.complete(listOf("aardvark"))
        advanceUntilIdle()
        assertEquals(
            listOf("about" to Suggestion.Type.TAG),
            suggestionPairs()
        )
    }

    @Test
    fun typingFiveCharactersWithinDebounceWindowInvokesSuggestTagsOnce() {
        notesRepository.echoSearchSnapshot = true
        tagsRepository.suggestions = listOf("groceries", "grocery")

        val keystrokes = listOf("g", "gr", "gro", "groc", "groce")
        for (query in keystrokes) {
            viewModel.searchNotes(query, isSubmit = false)
            advanceTimeBy(25)
            runCurrent()
        }

        assertEquals(emptyList<String>(), tagsRepository.queries)

        advanceTimeBy(NoteListViewModel.SEARCH_DEBOUNCE_MS)
        advanceUntilIdle()

        assertEquals(listOf("groce"), tagsRepository.queries)
        assertEquals(
            listOf(
                "groceries" to Suggestion.Type.TAG,
                "grocery" to Suggestion.Type.TAG,
            ),
            suggestionPairs(),
        )
    }

    @Test
    fun emptySearchQueryLoadsRecentOrTopTagSuggestionsImmediatelyWithoutDebounce() {
        notesRepository.echoSearchSnapshot = true
        preferencesRepository.recents = emptyList()
        tagsRepository.suggestions = listOf("work", "home")

        viewModel.searchNotes("", isSubmit = false)
        runCurrent()

        assertEquals(listOf("tag:"), tagsRepository.queries)
        assertEquals(
            listOf("work" to Suggestion.Type.TAG, "home" to Suggestion.Type.TAG),
            suggestionPairs(),
        )
    }

    @Test
    fun stopSearchingCancelsPendingSuggestionLoadBeforeSuggestTagsRuns() {
        notesRepository.echoSearchSnapshot = true
        tagsRepository.suggestions = listOf("grocery")

        viewModel.searchNotes("gro", isSubmit = false)
        advanceTimeBy(50)
        runCurrent()
        viewModel.stopSearching()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), tagsRepository.queries)
        assertNull(viewModel.suggestions.value)
    }

    @Test
    fun stopSearchingCancelsActiveSuggestionLoadAndPreventsLateEmission() {
        notesRepository.echoSearchSnapshot = true
        val gate = CompletableDeferred<List<String>>()
        tagsRepository.gates.add(gate)

        viewModel.searchNotes("gro", isSubmit = false)
        advanceTimeBy(NoteListViewModel.SEARCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("gro"), tagsRepository.queries)

        viewModel.stopSearching()
        gate.complete(listOf("grocery"))
        advanceUntilIdle()

        assertNull(viewModel.suggestions.value)
    }

    @Test
    fun aPreferencesChangeReloadsTheRecentSearches() {
        preferencesRepository.recents = listOf("alpha")
        viewModel
        runCurrent()

        preferencesRepository.changes.tryEmit(Unit)
        advanceUntilIdle()

        assertTrue(requireNotNull(viewModel.suggestions.value).isRecentSearches)
        assertEquals(listOf("alpha" to Suggestion.Type.HISTORY), suggestionPairs())
    }

    @Test
    fun removingARecentSearchCapturesItsIndexForTheUndoRestore() {
        preferencesRepository.removeRecentSearchResult = 3

        viewModel.removeRecentSearch("beta")
        advanceUntilIdle()
        viewModel.restoreRemovedRecentSearch("beta")
        advanceUntilIdle()

        assertEquals(listOf("beta"), preferencesRepository.removedRecents)
        assertEquals(listOf("beta" to 3), preferencesRepository.addedRecents)
    }

    @Test
    fun theSubmitPathAddsTheRecentSearchAtTheTop() {
        viewModel.addRecentSearch("hello", 0)
        advanceUntilIdle()

        assertEquals(listOf("hello" to 0), preferencesRepository.addedRecents)
    }

    @Test
    fun aRecentSearchThatCannotBeStoredIsDropped() = runTest(coroutinesTestRule.testDispatcher) {
        preferencesRepository.addRecentFailure = SQLiteFullException()
        viewModel.addRecentSearch("hello", 0)
        advanceUntilIdle()

        assertEquals(emptyList<Pair<String, Int>>(), preferencesRepository.addedRecents)
    }

    @Test
    fun bulkPinPartitionsAreDelegatedBeforeTheCompletionCallback() {
        val completions = mutableListOf<String>()
        notesRepository.onMutation = { completions.add(it) }

        viewModel.pinNotes(listOf("a", "b"), listOf("c")) { completions.add("complete") }
        advanceUntilIdle()

        assertEquals(listOf("setPinned([a, b], true)", "setPinned([c], false)", "complete"), completions)
    }

    @Test
    fun bulkTrashPartitionsAreDelegatedBeforeTheCompletionCallback() {
        val completions = mutableListOf<String>()
        notesRepository.onMutation = { completions.add(it) }

        viewModel.trashNotes(listOf("x"), listOf("y", "z")) { completions.add("complete") }
        advanceUntilIdle()

        assertEquals(listOf("setTrashed([x], true)", "setTrashed([y, z], false)", "complete"), completions)
    }

    private data class CursorRow(
        val key: String,
        val note: Note,
        val title: String,
        val contentPreview: String,
        val matchedTitle: String? = null,
        val matchedContent: String? = null,
        val matchOffsets: String? = null,
    )

    private fun emptyCursor(): Bucket.ObjectCursor<Note> = cursorWithRows(emptyList(), includeSearchColumns = false)

    private fun mockNote(
        key: String,
        creationDate: Calendar = Calendar.getInstance(),
        modificationDate: Calendar = Calendar.getInstance(),
        isPinned: Boolean = false,
        publishedUrl: String = "",
        hasCollaborators: Boolean = false,
        isDeleted: Boolean = false,
        isMarkdownEnabled: Boolean = false,
        isPreviewEnabled: Boolean = false,
    ): Note {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn(key)
        whenever(note.creationDate).thenReturn(creationDate)
        whenever(note.modificationDate).thenReturn(modificationDate)
        whenever(note.isPinned).thenReturn(isPinned)
        whenever(note.publishedUrl).thenReturn(publishedUrl)
        whenever(note.hasCollaborators()).thenReturn(hasCollaborators)
        whenever(note.isDeleted).thenReturn(isDeleted)
        whenever(note.isMarkdownEnabled).thenReturn(isMarkdownEnabled)
        whenever(note.isPreviewEnabled).thenReturn(isPreviewEnabled)
        return note
    }

    private data class ProjectedCursorRow(
        val key: String,
        val title: String,
        val contentPreview: String,
        val createdMillis: Long?,
        val modifiedMillis: Long?,
        val isPinned: Boolean?,
        val isPublished: Boolean?,
        val hasCollaborators: Boolean?,
        val isDeleted: Boolean?,
        val isMarkdownEnabled: Boolean?,
        val isPreviewEnabled: Boolean?,
        val fallbackNote: Note? = null,
    )

    private fun indexedRow(key: String) = ProjectedCursorRow(
        key = key,
        title = "Title",
        contentPreview = "Preview",
        createdMillis = 1_700_000_000_000L,
        modifiedMillis = 1_700_000_500_000L,
        isPinned = false,
        isPublished = false,
        hasCollaborators = false,
        isDeleted = false,
        isMarkdownEnabled = false,
        isPreviewEnabled = false,
    )

    private fun projectedCursorWithRows(rows: List<ProjectedCursorRow>): Bucket.ObjectCursor<Note> {
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        var index = -1
        whenever(cursor.count).thenReturn(rows.size)
        whenever(cursor.getColumnIndex(any())).thenReturn(-1)
        whenever(cursor.getColumnIndex(Note.TITLE_INDEX_NAME)).thenReturn(0)
        whenever(cursor.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME)).thenReturn(1)
        whenever(cursor.getColumnIndex(Note.PINNED_INDEX_NAME)).thenReturn(2)
        whenever(cursor.getColumnIndex(Note.MODIFIED_INDEX_NAME)).thenReturn(3)
        whenever(cursor.getColumnIndex(Note.CREATED_INDEX_NAME)).thenReturn(4)
        whenever(cursor.getColumnIndex(Note.DELETED_PROPERTY)).thenReturn(5)
        whenever(cursor.getColumnIndex(Note.HAS_COLLABORATORS_INDEX_NAME)).thenReturn(6)
        whenever(cursor.getColumnIndex(Note.PUBLISHED_INDEX_NAME)).thenReturn(7)
        whenever(cursor.getColumnIndex(Note.MARKDOWN_INDEX_NAME)).thenReturn(8)
        whenever(cursor.getColumnIndex(Note.PREVIEW_INDEX_NAME)).thenReturn(9)

        whenever(cursor.moveToNext()).thenAnswer {
            index++
            index < rows.size
        }
        whenever(cursor.simperiumKey).thenAnswer { rows[index].key }
        whenever(cursor.getObject()).thenAnswer { rows[index].fallbackNote }
        whenever(cursor.isNull(any())).thenAnswer { invocation ->
            val row = rows[index]
            when (invocation.getArgument<Int>(0)) {
                2 -> row.isPinned == null
                3 -> row.modifiedMillis == null
                4 -> row.createdMillis == null
                5 -> row.isDeleted == null
                6 -> row.hasCollaborators == null
                7 -> row.isPublished == null
                8 -> row.isMarkdownEnabled == null
                9 -> row.isPreviewEnabled == null
                else -> false
            }
        }
        whenever(cursor.getString(0)).thenAnswer { rows[index].title }
        whenever(cursor.getString(1)).thenAnswer { rows[index].contentPreview }
        whenever(cursor.getInt(2)).thenAnswer { if (rows[index].isPinned == true) 1 else 0 }
        whenever(cursor.getLong(3)).thenAnswer { rows[index].modifiedMillis ?: 0L }
        whenever(cursor.getLong(4)).thenAnswer { rows[index].createdMillis ?: 0L }
        whenever(cursor.getInt(5)).thenAnswer { if (rows[index].isDeleted == true) 1 else 0 }
        whenever(cursor.getInt(6)).thenAnswer { if (rows[index].hasCollaborators == true) 1 else 0 }
        whenever(cursor.getInt(7)).thenAnswer { if (rows[index].isPublished == true) 1 else 0 }
        whenever(cursor.getInt(8)).thenAnswer { if (rows[index].isMarkdownEnabled == true) 1 else 0 }
        whenever(cursor.getInt(9)).thenAnswer { if (rows[index].isPreviewEnabled == true) 1 else 0 }
        return cursor
    }

    private fun cursorWithRows(
        rows: List<CursorRow>,
        includeSearchColumns: Boolean,
    ): Bucket.ObjectCursor<Note> {
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        var index = -1
        whenever(cursor.count).thenReturn(rows.size)
        whenever(cursor.getColumnIndex(any())).thenReturn(-1)
        whenever(cursor.getColumnIndex(Note.TITLE_INDEX_NAME)).thenReturn(0)
        whenever(cursor.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME)).thenReturn(1)
        whenever(cursor.getColumnIndex(NoteListViewModel.MATCH_OFFSETS_COLUMN))
            .thenReturn(if (includeSearchColumns) 2 else -1)
        whenever(cursor.getColumnIndex(Note.MATCHED_TITLE_INDEX_NAME))
            .thenReturn(if (includeSearchColumns) 3 else -1)
        whenever(cursor.getColumnIndex(Note.MATCHED_CONTENT_INDEX_NAME))
            .thenReturn(if (includeSearchColumns) 4 else -1)

        whenever(cursor.moveToNext()).thenAnswer {
            index++
            index < rows.size
        }
        whenever(cursor.simperiumKey).thenAnswer { rows[index].key }
        whenever(cursor.getObject()).thenAnswer { rows[index].note }
        whenever(cursor.getString(0)).thenAnswer { rows[index].title }
        whenever(cursor.getString(1)).thenAnswer { rows[index].contentPreview }
        whenever(cursor.getString(2)).thenAnswer { rows[index].matchOffsets }
        whenever(cursor.getString(3)).thenAnswer { rows[index].matchedTitle }
        whenever(cursor.getString(4)).thenAnswer { rows[index].matchedContent }
        return cursor
    }

    @Test
    fun selectionPersistsInSavedStateHandleAndRestoresInNewViewModel() {
        val handle = SavedStateHandle()
        val firstVm = NoteListViewModel(
            notesRepository,
            preferencesRepository,
            tagsRepository,
            coroutinesTestRule.testDispatcher,
            handle,
        )

        firstVm.startSelection("note-1")
        firstVm.toggleSelection("note-2")
        assertEquals(setOf("note-1", "note-2"), firstVm.currentSelectedKeys)
        assertEquals(
            arrayListOf("note-1", "note-2"),
            handle.get<ArrayList<String>>(NoteListViewModel.STATE_SELECTED_NOTE_KEYS),
        )

        val restoredVm = NoteListViewModel(
            notesRepository,
            preferencesRepository,
            tagsRepository,
            coroutinesTestRule.testDispatcher,
            handle,
        )
        assertEquals(setOf("note-1", "note-2"), restoredVm.currentSelectedKeys)

        restoredVm.pruneSelection(setOf("note-2", "note-3"))
        assertEquals(setOf("note-2"), restoredVm.currentSelectedKeys)
        assertEquals(
            arrayListOf("note-2"),
            handle.get<ArrayList<String>>(NoteListViewModel.STATE_SELECTED_NOTE_KEYS),
        )

        restoredVm.clearSelection()
        assertTrue(restoredVm.currentSelectedKeys.isEmpty())
        assertFalse(handle.contains(NoteListViewModel.STATE_SELECTED_NOTE_KEYS))
    }

    private class FakeNotesRepository : NotesRepository {
        val requests = mutableListOf<NoteSearchRequest>()
        val results = ArrayDeque<NoteQueryResult>()
        val gates = ArrayDeque<CompletableDeferred<NoteQueryResult>>()
        var resultSwallowingCancellation: NoteQueryResult? = null
        // As a real query is while it counts its rows.
        var isBlocking = false
        var echoSearchSnapshot = false
        var cancelledSearches = 0
        var onMutation: (String) -> Unit = {}

        val textSearches = ArrayDeque<TextSearch>()

        override suspend fun openTextSearch(request: NoteSearchRequest): TextSearch? =
            textSearches.removeFirstOrNull()

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
            requests.add(request)
            val gate = gates.removeFirstOrNull()
            if (gate == null) {
                if (echoSearchSnapshot) {
                    val cursor = mock<Bucket.ObjectCursor<Note>>()
                    whenever(cursor.getColumnIndex(any())).thenReturn(-1)
                    return NoteQueryResult.Notes(cursor, request.rawSearch)
                }
                return results.removeFirst()
            }
            if (isBlocking) {
                return withContext(NonCancellable) { gate.await() }
            }
            return try {
                gate.await()
            } catch (exception: CancellationException) {
                resultSwallowingCancellation ?: run {
                    cancelledSearches++
                    throw exception
                }
            }
        }

        override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> {
            onMutation("setPinned($keys, $pinned)")
            return emptyList()
        }

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
            onMutation("setTrashed($keys, $trashed)")
            return emptyList()
        }

        override suspend fun getNote(key: String): Note? = null
        override suspend fun trashedNoteCount(): Int = 0
        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult =
            NoteQueryResult.InvalidQuery

        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun hasUnsyncedNotes(): Boolean = false
        override suspend fun allNotesForExport(): List<Note> = emptyList()
        override suspend fun createNote(content: String, key: String?): Note = Note(key ?: "fake")
        override suspend fun saveNote(note: Note) = Unit
        override suspend fun emptyTrash() = Unit
        override suspend fun permanentlyDelete(key: String) = Unit
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override fun noteChanges(): Flow<NoteChange> = emptyFlow()
        override fun noteForImport(content: String): Note = Note("fake-import")
        override fun noteForImport(exportedJson: JSONObject): Note = Note("fake-import")
        override fun saveImportedNote(note: Note) = Unit
    }

    private class FakePreferencesRepository : PreferencesRepository {
        var sort: SortOrder = SortOrder.MODIFIED_DESC
        var recents: List<String> = emptyList()
        var removeRecentSearchResult = -1
        val addedRecents = mutableListOf<Pair<String, Int>>()
        val removedRecents = mutableListOf<String>()
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        override suspend fun isAnalyticsEnabled(): Boolean = true
        override fun setAnalyticsEnabled(enabled: Boolean) = Unit
        override fun openAnalyticsChoice(): Boolean = true
        override fun analyticsEnabledSnapshot(): Boolean = true
        override suspend fun recentSearches(): List<String> = recents

        var addRecentFailure: RuntimeException? = null

        override suspend fun addRecentSearch(query: String, index: Int) {
            addRecentFailure?.let { throw it }
            addedRecents.add(query to index)
        }

        override suspend fun removeRecentSearch(query: String): Int {
            removedRecents.add(query)
            return removeRecentSearchResult
        }

        override fun preferencesChanged(): Flow<Unit> = changes
        override suspend fun sortOrder(): SortOrder = sort
    }

    private class FakeTagsRepository : TagsRepository {
        var suggestions: List<String> = emptyList()
        val queries = mutableListOf<String>()
        val gates = ArrayDeque<CompletableDeferred<List<String>>>()

        override suspend fun suggestTags(query: String): List<String> {
            queries.add(query)
            val gate = gates.removeFirstOrNull() ?: return suggestions
            return gate.await()
        }

        override fun saveTag(tagName: String): Boolean = true
        override suspend fun saveTagAsync(tagName: String): Boolean = true
        override fun isTagValid(tagName: String): Boolean = true
        override suspend fun isTagMissing(tagName: String): Boolean = false
        override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean = false
        override suspend fun getCanonicalTagName(tagName: String): String = tagName
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = true
        override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
        override suspend fun allTags(): List<TagItem> = emptyList()
        override suspend fun searchTags(query: String): List<TagItem> = emptyList()
        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = flowOf(emptyList())
        override suspend fun deleteTag(tag: Tag) = Unit
        override suspend fun isTagOnNotes(tag: Tag): Boolean = false
    }
}
