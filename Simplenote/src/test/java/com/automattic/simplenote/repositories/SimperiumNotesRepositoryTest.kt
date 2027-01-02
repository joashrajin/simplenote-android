package com.automattic.simplenote.repositories

import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.ArrayDeque
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

@ExperimentalCoroutinesApi
class SimperiumNotesRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private lateinit var notesBucket: Bucket<Note>
    private lateinit var cursor: Bucket.ObjectCursor<Note>
    private lateinit var repository: SimperiumNotesRepository

    @Before
    fun setUp() {
        notesBucket = mock()
        cursor = mock()
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(any())).thenReturn(cursor)
        repository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)
    }

    private fun searchRequest(
        filter: NoteFilter = NoteFilter.AllNotes,
        rawSearch: String? = null,
        sort: SortOrder = SortOrder.MODIFIED_DESC,
        pinnedFirst: Boolean = true,
    ) = NoteSearchRequest(filter, rawSearch, sort, pinnedFirst)

    private fun executedQuery(): Query<Note> = argumentCaptor<Query<Note>>().run {
        verify(notesBucket, atLeastOnce()).searchObjects(capture())
        lastValue
    }

    private fun conditionsOf(query: Query<Note>): List<String> = query.conditions.map { condition ->
        "${condition.key} ${condition.comparisonType.name} ${condition.subject}"
    }

    private fun includesOf(query: Query<Note>): List<String> = query.fields.map { field ->
        when (field) {
            is Query.FullTextOffsets -> "offsets:${field.name}"
            is Query.FullTextSnippet -> "snippet:${field.name}<-${field.columnName}"
            else -> field.name
        }
    }

    private fun sortersOf(query: Query<Note>): List<String> =
        query.sorters.map { sorter -> "${sorter.key} ${sorter.type.name}" }

    @Test
    fun searchReturnsNotesCarryingTheCursorAndSearchSnapshot() = runTest {
        val result = repository.search(searchRequest(rawSearch = "hello"))

        val notes = result as NoteQueryResult.Notes
        assertSame(cursor, notes.cursor)
        assertEquals("hello", notes.searchSnapshot)
        verify(cursor, never()).close()
    }

    @Test
    fun searchWithoutSearchStringCarriesTheNullSnapshot() = runTest {
        val notes = repository.search(searchRequest(rawSearch = null)) as NoteQueryResult.Notes

        assertNull(notes.searchSnapshot)
    }

    @Test
    fun searchCancellationAtTheCallerHandoffClosesTheCursor() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val handoffRepository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), ioDispatcher)

        val job = launch {
            handoffRepository.search(searchRequest(rawSearch = "hello"))
        }
        runCurrent()
        ioDispatcher.runAll()
        job.cancel()
        runCurrent()

        verify(cursor).close()
    }

    @Test
    fun searchFailureAtTheCallerHandoffDoesNotSwallowCancellation() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val handoffRepository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), ioDispatcher)
        whenever(cursor.count).thenThrow(SQLiteException())
        var reachedAfterSearch = false

        val job = launch {
            handoffRepository.search(searchRequest(rawSearch = "\""))
            reachedAfterSearch = true
        }
        runCurrent()
        ioDispatcher.runAll()
        job.cancel()
        runCurrent()

        assertFalse(reachedAfterSearch)
        verify(cursor).close()
    }

    @Test
    fun openTextSearchWithoutTextAnswersWithoutTheIoDispatcherOrAQuery() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val queued = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), ioDispatcher)

        for (rawSearch in listOf(null, "", "  ")) {
            var answer: Result<TextSearch?>? = null
            launch { answer = runCatching { queued.openTextSearch(searchRequest(rawSearch = rawSearch)) } }
            runCurrent()
            val immediate = answer
            val wasDispatched = !ioDispatcher.isEmpty()
            // So that a read that was dispatched after all ends the test rather than hanging it.
            ioDispatcher.runAll()
            runCurrent()

            assertEquals("'$rawSearch'", Result.success<TextSearch?>(null), immediate)
            assertFalse("'$rawSearch'", wasDispatched)
        }
        verify(notesBucket, never()).query()
    }

    @Test
    fun openTextSearchWithTextReadsOnTheIoDispatcher() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val queued = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), ioDispatcher)

        val job = launch { queued.openTextSearch(searchRequest(rawSearch = "hello")) }
        runCurrent()

        assertFalse(job.isCompleted)
        assertFalse(ioDispatcher.isEmpty())
        ioDispatcher.runAll()
        runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test
    fun searchExecutesTheSeamQueryShape() = runTest {
        repository.search(searchRequest(filter = NoteFilter.InTag("work"), rawSearch = "hello"))

        val query = executedQuery()
        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags EQUAL_TO work", "null MATCH hello*"),
            conditionsOf(query)
        )
        assertEquals(
            listOf(
                "offsets:match_offsets",
                "snippet:matchedTitle<-title",
                "snippet:matchedContent<-content",
                "title",
                "contentPreview",
                "pinned",
                "modified",
                "created",
                "deleted",
                "hasCollaborators",
                "published",
                "markdown",
                "preview",
            ),
            includesOf(query)
        )
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun searchFailingOnExecuteReturnsInvalidQuery() = runTest {
        whenever(notesBucket.searchObjects(any())).thenThrow(SQLiteException())

        val result = repository.search(searchRequest(rawSearch = "\""))

        assertEquals(NoteQueryResult.InvalidQuery, result)
    }

    @Test
    fun searchFailingOnLazyFillReturnsInvalidQueryAndClosesTheCursor() = runTest {
        whenever(cursor.count).thenThrow(SQLiteException())

        val result = repository.search(searchRequest(rawSearch = "\""))

        assertEquals(NoteQueryResult.InvalidQuery, result)
        verify(cursor).close()
    }

    @Test
    fun getNoteReturnsTheBucketObject() = runTest {
        val note = Note("key1")
        whenever(notesBucket.get("key1")).thenReturn(note)

        assertSame(note, repository.getNote("key1"))
        verify(notesBucket, never()).allObjects()
    }

    @Test
    fun getNoteMissingFromTheBucketFallsBackToTheObjectStoreScan() = runTest {
        whenever(notesBucket.get("key2")).thenThrow(BucketObjectMissingException())
        val match = noteWithKey("key2")
        allObjectsCursor(noteWithKey("key1"), match)

        assertSame(match, repository.getNote("key2"))
    }

    @Test
    fun getNoteAbsentFromTheBucketAndObjectStoreReturnsNull() = runTest {
        whenever(notesBucket.get("missing")).thenThrow(BucketObjectMissingException())
        val allCursor = allObjectsCursor(noteWithKey("key1"))

        assertNull(repository.getNote("missing"))
        verify(allCursor).close()
    }

    @Test
    fun getNoteFallbackScanClosesTheCursor() = runTest {
        whenever(notesBucket.get("key2")).thenThrow(BucketObjectMissingException())
        val allCursor = allObjectsCursor(noteWithKey("key1"), noteWithKey("key2"), noteWithKey("key3"))

        repository.getNote("key2")

        verify(allCursor).close()
    }

    @Test
    fun getNoteFallbackScanSkipsNullRowsAndKeepsScanning() = runTest {
        whenever(notesBucket.get("key2")).thenThrow(BucketObjectMissingException())
        val match = noteWithKey("key2")
        allObjectsCursor(noteWithKey("key1"), null, match)

        assertSame(match, repository.getNote("key2"))
    }

    @Test
    fun trashedNoteCountCountsTheAllDeletedQuery() = runTest {
        whenever(notesBucket.count(any<Query<Note>>())).thenReturn(3)

        assertEquals(3, repository.trashedNoteCount())

        val captor = argumentCaptor<Query<Note>>()
        verify(notesBucket).count(captor.capture())
        assertEquals(listOf("deleted EQUAL_TO true"), conditionsOf(captor.firstValue))
        assertEquals(emptyList<String>(), sortersOf(captor.firstValue))
    }

    @Test
    fun interlinkSuggestionsReproduceTheEditorAutocompleteShape() = runTest {
        val notes = repository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC) as NoteQueryResult.Notes

        assertSame(cursor, notes.cursor)
        assertNull(notes.searchSnapshot)
        verify(cursor, never()).close()
        val query = executedQuery()
        assertEquals(listOf("deleted NOT_EQUAL_TO true", "title LIKE %meeting%"), conditionsOf(query))
        assertEquals(listOf("pinned", "title"), includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
        assertEquals(SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT, query.limit)
    }

    @Test
    fun interlinkSuggestionsUsesSearchStatementsAllRowsWithLimitAndCancellationSignal() = runTest {
        val rawCursor = mock<Cursor>()
        whenever(rawCursor.getColumnIndexOrThrow("object_key")).thenReturn(0)
        val statements = mock<SearchStatements<Note>>()
        whenever(statements.allRows(any(), any())).thenReturn(rawCursor)
        val statementsRepository = SimperiumNotesRepository(
            notesBucket,
            SearchQueryBuilder(),
            coroutinesTestRule.testDispatcher,
            NoteSearchDatabase { statements },
        )

        val notes = statementsRepository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC)
            as NoteQueryResult.Notes

        assertNull(notes.searchSnapshot)
        verify(notesBucket, never()).searchObjects(any())
        verify(rawCursor).getColumnIndexOrThrow("object_key")
        val queryCaptor = argumentCaptor<Query<Note>>()
        val signalCaptor = argumentCaptor<CancellationSignal>()
        verify(statements).allRows(queryCaptor.capture(), signalCaptor.capture())
        val query = queryCaptor.firstValue
        assertEquals(listOf("deleted NOT_EQUAL_TO true", "title LIKE %meeting%"), conditionsOf(query))
        assertEquals(listOf("pinned", "title"), includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
        assertEquals(SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT, query.limit)
        assertFalse(signalCaptor.firstValue.isCanceled)
    }

    @Test
    fun interlinkSuggestionsPassesExcludeNoteKeyToSearchStatements() = runTest {
        val rawCursor = mock<Cursor>()
        whenever(rawCursor.getColumnIndexOrThrow("object_key")).thenReturn(0)
        val statements = mock<SearchStatements<Note>>()
        whenever(statements.allRows(any(), any(), any())).thenReturn(rawCursor)
        val statementsRepository = SimperiumNotesRepository(
            notesBucket,
            SearchQueryBuilder(),
            coroutinesTestRule.testDispatcher,
            NoteSearchDatabase { statements },
        )

        statementsRepository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC, "open-note-key")

        val queryCaptor = argumentCaptor<Query<Note>>()
        val signalCaptor = argumentCaptor<CancellationSignal>()
        val excludeCaptor = argumentCaptor<String>()
        verify(statements).allRows(queryCaptor.capture(), signalCaptor.capture(), excludeCaptor.capture())
        assertEquals("open-note-key", excludeCaptor.firstValue)
    }

    @Test
    fun interlinkSuggestionsExcludesOpenNoteKeyWhenStatementsUnavailable() = runTest {
        val keys = listOf("open-key", "other-key")
        var pos = -1
        val fallbackCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(fallbackCursor.count).thenReturn(keys.size)
        whenever(fallbackCursor.moveToPosition(any())).thenAnswer { invocation ->
            val target = invocation.getArgument<Int>(0)
            pos = target
            target in keys.indices
        }
        whenever(fallbackCursor.simperiumKey).thenAnswer { keys[pos] }
        whenever(notesBucket.searchObjects(any())).thenReturn(fallbackCursor)

        val result = repository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC, "open-key")
            as NoteQueryResult.Notes

        assertEquals(1, result.cursor.count)
        assertTrue(result.cursor.moveToFirst())
        assertEquals("other-key", result.cursor.simperiumKey)
        assertFalse(result.cursor.moveToNext())
    }

    @Test
    fun interlinkCancellationAtTheCallerHandoffClosesTheCursor() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val handoffRepository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), ioDispatcher)

        val job = launch {
            handoffRepository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC)
        }
        runCurrent()
        ioDispatcher.runAll()
        job.cancel()
        runCurrent()

        verify(cursor).close()
    }

    @Test
    fun interlinkSuggestionsCloseTheCursorWhenLazyFillFails() = runTest {
        val failure = IllegalStateException("count failed")
        whenever(cursor.count).thenThrow(failure)

        val thrown = try {
            repository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC)
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertSame(failure, thrown)
        verify(cursor).close()
    }

    @Test
    fun interlinkSuggestionsPreserveThePrimaryFailureWhenClosingAlsoFails() = runTest {
        val failure = IllegalStateException("count failed")
        val closeFailure = IllegalArgumentException("close failed")
        whenever(cursor.count).thenThrow(failure)
        whenever(cursor.close()).thenThrow(closeFailure)

        val thrown = try {
            repository.interlinkSuggestions("meeting", SortOrder.MODIFIED_DESC)
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertSame(failure, thrown)
        assertEquals(listOf(closeFailure), thrown?.suppressed?.toList())
    }

    @Test
    fun interlinkSuggestionsEmitOneSorterPerSortOrderAfterPinned() = runTest {
        val expectedSorters = mapOf(
            SortOrder.MODIFIED_DESC to "modified DESCENDING",
            SortOrder.MODIFIED_ASC to "modified ASCENDING",
            SortOrder.CREATED_DESC to "created DESCENDING",
            SortOrder.CREATED_ASC to "created ASCENDING",
            SortOrder.CONTENT_ASC to "content ASCENDING",
            SortOrder.CONTENT_DESC to "content DESCENDING",
        )

        for (sort in SortOrder.values()) {
            repository.interlinkSuggestions("meeting", sort)

            val query = executedQuery()
            assertEquals(sort.name, listOf("pinned DESCENDING", expectedSorters.getValue(sort)), sortersOf(query))
        }
    }

    @Test
    fun referencesToMapsRowsAndClosesTheCursor() = runTest {
        val date = Calendar.getInstance()
        val referencing = mock<Note>()
        whenever(referencing.simperiumKey).thenReturn("ref1")
        whenever(referencing.title).thenReturn("Meeting notes")
        whenever(referencing.modificationDate).thenReturn(date)
        whenever(referencing.content).thenReturn("simplenote://note/abc123 and again simplenote://note/abc123")
        whenever(cursor.moveToNext()).thenReturn(true, false)
        whenever(cursor.getObject()).thenReturn(referencing)

        val references = repository.referencesTo("abc123")

        assertEquals(listOf(NoteReference("ref1", "Meeting notes", date, 2)), references)
        verify(cursor).close()
        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "content MATCH \"note/abc123*\""),
            conditionsOf(executedQuery())
        )
    }

    @Test
    fun referencesToWithBlankKeyReturnsEmptyWithoutQuerying() = runTest {
        assertEquals(emptyList<NoteReference>(), repository.referencesTo(""))
        assertEquals(emptyList<NoteReference>(), repository.referencesTo("   "))
        verify(notesBucket, never()).query()
    }

    @Test
    fun referencesToWithNoReferencingNotesReturnsEmptyAndClosesTheCursor() = runTest {
        whenever(cursor.moveToNext()).thenReturn(false)

        assertEquals(emptyList<NoteReference>(), repository.referencesTo("abc123"))
        verify(cursor).close()
    }

    @Test
    fun referencesToUsesSearchStatementsAllRowsWithCancellationSignal() = runTest {
        val rawCursor = mock<Cursor>()
        whenever(rawCursor.getColumnIndexOrThrow("object_key")).thenReturn(0)
        val statements = mock<SearchStatements<Note>>()
        whenever(statements.allRows(any(), any())).thenReturn(rawCursor)
        val statementsRepository = SimperiumNotesRepository(
            notesBucket,
            SearchQueryBuilder(),
            coroutinesTestRule.testDispatcher,
            NoteSearchDatabase { statements },
        )

        statementsRepository.referencesTo("abc123")

        verify(notesBucket, never()).searchObjects(any())
        verify(rawCursor).getColumnIndexOrThrow("object_key")
        val queryCaptor = argumentCaptor<Query<Note>>()
        val signalCaptor = argumentCaptor<CancellationSignal>()
        verify(statements).allRows(queryCaptor.capture(), signalCaptor.capture())
        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "content MATCH \"note/abc123*\""),
            conditionsOf(queryCaptor.firstValue)
        )
        assertFalse(signalCaptor.firstValue.isCanceled)
    }

    @Test(expected = CancellationException::class)
    fun referencesToTranslatesOperationCanceledExceptionToCancellationException() = runTest {
        val statements = mock<SearchStatements<Note>>()
        whenever(statements.allRows(any(), any())).thenThrow(OperationCanceledException())
        val statementsRepository = SimperiumNotesRepository(
            notesBucket,
            SearchQueryBuilder(),
            coroutinesTestRule.testDispatcher,
            NoteSearchDatabase { statements },
        )

        statementsRepository.referencesTo("abc123")
    }

    @Test
    fun referencesToCancellingDuringCursorLoopStopsAndClosesCursor() = runBlocking {
        val firstRow = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("ref1")
        whenever(note.title).thenReturn("First")
        whenever(note.modificationDate).thenReturn(Calendar.getInstance())
        whenever(note.content).thenReturn("simplenote://note/abc123")
        whenever(cursor.moveToNext()).thenReturn(true, true, false)
        whenever(cursor.getObject()).thenAnswer {
            firstRow.countDown()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            note
        }
        val ioRepository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), Dispatchers.IO)

        val job = launch(Dispatchers.Default) {
            ioRepository.referencesTo("abc123")
        }
        assertTrue(firstRow.await(5, TimeUnit.SECONDS))
        job.cancel()
        cancelled.countDown()
        withTimeout(5_000) { job.join() }

        verify(cursor).close()
        verify(cursor).getObject()
        Unit
    }

    @Test
    fun referencesToCountsLiteralLinksAndFiltersFalsePositivesAndNullRows() = runTest {
        val date = Calendar.getInstance()
        val regexWildcardFalsePositive = mock<Note>().apply {
            whenever(simperiumKey).thenReturn("wrong1")
            whenever(title).thenReturn("Wildcard")
            whenever(modificationDate).thenReturn(date)
            whenever(content).thenReturn("simplenote://note/noteX1-a%20@b")
        }
        val ftsPunctuationFalsePositive = mock<Note>().apply {
            whenever(simperiumKey).thenReturn("wrong2")
            whenever(title).thenReturn("Punctuation")
            whenever(modificationDate).thenReturn(date)
            whenever(content).thenReturn("simplenote note note.1-a%20@b")
        }
        val exactMatch = mock<Note>().apply {
            whenever(simperiumKey).thenReturn("match1")
            whenever(title).thenReturn("Exact")
            whenever(modificationDate).thenReturn(date)
            whenever(content).thenReturn("simplenote://note/note.1-a%20@b and simplenote://note/note.1-a%20@b")
        }
        whenever(cursor.moveToNext()).thenReturn(true, true, true, true, false)
        whenever(cursor.getObject()).thenReturn(
            regexWildcardFalsePositive,
            null,
            ftsPunctuationFalsePositive,
            exactMatch,
        )

        val references = repository.referencesTo("note.1-a%20@b")

        assertEquals(listOf(NoteReference("match1", "Exact", date, 2)), references)
        verify(cursor).close()
        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "content MATCH \"note/note.1-a%20@b*\""),
            conditionsOf(executedQuery())
        )
    }

    @Test
    fun referencesToEscapesEmbeddedDoubleQuotesInFullTextPhrase() = runTest {
        whenever(cursor.moveToNext()).thenReturn(false)

        repository.referencesTo("a\"b")

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "content MATCH \"note/a\"\"b*\""),
            conditionsOf(executedQuery())
        )
    }

    @Test
    fun hasUnsyncedNotesWhenANoteIsNewOrModified() = runTest {
        val allCursor = allObjectsCursor(noteMock(), noteMock(isModified = true))

        assertTrue(repository.hasUnsyncedNotes())
        verify(allCursor).close()
    }

    @Test
    fun hasUnsyncedNotesWhenANoteIsNewButUnmodified() = runTest {
        allObjectsCursor(noteMock(isNew = true))

        assertTrue(repository.hasUnsyncedNotes())
    }

    @Test
    fun hasUnsyncedNotesWhenEveryNoteIsSyncedIsFalse() = runTest {
        val allCursor = allObjectsCursor(noteMock(), noteMock())

        assertFalse(repository.hasUnsyncedNotes())
        verify(allCursor).close()
    }

    @Test
    fun allNotesForExportReturnsEveryBucketObjectInCursorOrderAndClosesTheCursor() = runTest {
        val note1 = Note("a")
        val note2 = Note("b")
        val allCursor = allObjectsCursor(note1, note2)

        assertEquals(listOf(note1, note2), repository.allNotesForExport())
        verify(allCursor).close()
    }

    private fun noteMock(isNew: Boolean = false, isModified: Boolean = false): Note {
        val note = mock<Note>()
        whenever(note.isNew).thenReturn(isNew)
        whenever(note.isModified).thenReturn(isModified)
        return note
    }

    private fun noteWithKey(key: String): Note {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn(key)
        return note
    }

    private fun allObjectsCursor(vararg notes: Note?): Bucket.ObjectCursor<Note> {
        val allCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(notesBucket.allObjects()).thenReturn(allCursor)
        val moves = notes.map { true } + false
        whenever(allCursor.moveToNext()).thenReturn(moves.first(), *moves.drop(1).toTypedArray())
        if (notes.isNotEmpty()) {
            whenever(allCursor.getObject()).thenReturn(notes.first(), *notes.drop(1).toTypedArray())
        }
        return allCursor
    }

    private class QueueingDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun isEmpty() = tasks.isEmpty()

        fun runAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeFirst().run()
            }
        }
    }
}
