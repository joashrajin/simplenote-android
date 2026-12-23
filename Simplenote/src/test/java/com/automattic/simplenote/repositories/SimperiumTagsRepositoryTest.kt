package com.automattic.simplenote.repositories

import android.database.sqlite.SQLiteException
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.coroutines.CoroutineContext

/**
 * Characterization tests pinning [SimperiumTagsRepository.suggestTags] to the exact query
 * NoteListFragment.getTagSuggestions used to run inline: every tag ordered by note count
 * descending, the raw query contains-matched against tag names with LIKE, and a query ending
 * in the literal tag: prefix listing every tag unfiltered. Deliberately not searchTags — that
 * orders byKey for the tags screen.
 */
@ExperimentalCoroutinesApi
class SimperiumTagsRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var cursor: Bucket.ObjectCursor<Tag>
    private lateinit var repository: SimperiumTagsRepository

    @Before
    fun setUp() {
        tagsBucket = mock()
        notesBucket = mock()
        cursor = mock()
        whenever(tagsBucket.query()).thenAnswer { Query<Tag>(tagsBucket) }
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        repository = SimperiumTagsRepository(tagsBucket, notesBucket, coroutinesTestRule.testDispatcher)
        // The repository listens for the end of a tag change from the start.
        clearInvocations(tagsBucket)
    }

    private fun cursorReturns(vararg tagKeys: String) {
        val moveResults = tagKeys.map { true } + false
        whenever(cursor.moveToNext())
            .thenReturn(moveResults.first(), *moveResults.drop(1).toTypedArray())
        if (tagKeys.isNotEmpty()) {
            val tags = tagKeys.map { key -> Tag(key) }
            whenever(cursor.getObject()).thenReturn(tags.first(), *tags.drop(1).toTypedArray())
        }
    }

    private fun executedQuery(): Query<Tag> = argumentCaptor<Query<Tag>>().run {
        verify(tagsBucket, atLeastOnce()).searchObjects(capture())
        lastValue
    }

    private fun conditionsOf(query: Query<Tag>): List<String> = query.conditions.map { condition ->
        "${condition.key} ${condition.comparisonType.name} ${condition.subject}"
    }

    private fun includesOf(query: Query<Tag>): List<String> = query.fields.map { field -> field.name }

    private fun sortersOf(query: Query<Tag>): List<String> =
        query.sorters.map { sorter -> "${sorter.key} ${sorter.type.name}" }

    @Test
    fun suggestTagsMatchesTheRawQueryAnywhereInTheNameOrderedByUse() = runTest {
        cursorReturns("grocery", "groceries")

        val names = repository.suggestTags("gro")

        assertEquals(listOf("grocery", "groceries"), names)
        val query = executedQuery()
        assertEquals(listOf("name LIKE %gro%"), conditionsOf(query))
        assertEquals(listOf("note_count DESCENDING"), sortersOf(query))
    }

    @Test
    fun suggestTagsWithATrailingTagPrefixListsEveryTag() = runTest {
        cursorReturns("kitchen", "work")

        val names = repository.suggestTags("tag:")

        assertEquals(listOf("kitchen", "work"), names)
        assertEquals(emptyList<String>(), conditionsOf(executedQuery()))
    }

    @Test
    fun suggestTagsTreatsAnyQueryEndingInTheTagPrefixAsUnfiltered() = runTest {
        cursorReturns()

        repository.suggestTags("grocery tag:")

        assertEquals(emptyList<String>(), conditionsOf(executedQuery()))
    }

    @Test
    fun suggestTagsFiltersOnTheRawQueryTextIncludingAnEmbeddedTagPrefix() = runTest {
        cursorReturns()

        repository.suggestTags("tag:g")

        // The legacy query never stripped the prefix: the raw text is LIKE-matched as-is.
        assertEquals(listOf("name LIKE %tag:g%"), conditionsOf(executedQuery()))
    }

    @Test
    fun suggestTagsClosesItsCursor() = runTest {
        cursorReturns("kitchen")

        repository.suggestTags("kit")

        verify(cursor).close()
    }

    @Test
    fun allTagsClosesItsCursor() = runTest {
        whenever(cursor.count).thenReturn(0)

        repository.allTags()

        verify(cursor).close()
    }

    @Test
    fun searchTagsClosesItsCursor() = runTest {
        whenever(cursor.count).thenReturn(0)

        repository.searchTags("kit")

        verify(cursor).close()
    }

    @Test
    fun searchTagsClosesItsCursorWhenMaterializationFails() = runTest {
        val failure = IllegalStateException("count failed")
        whenever(cursor.count).thenThrow(failure)

        val thrown = try {
            repository.searchTags("kit")
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertSame(failure, thrown)
        verify(cursor).close()
    }

    @Test
    fun allTagsClosesItsCursorWhenMaterializationFails() = runTest {
        val failure = IllegalStateException("count failed")
        whenever(cursor.count).thenThrow(failure)

        val thrown = try {
            repository.allTags()
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertSame(failure, thrown)
        verify(cursor).close()
    }

    @Test
    fun deleteTagClosesItsNotesCursorWhenNoteRemovalFails() = runTest {
        val tag = mock<Tag>()
        val note = mock<Note>()
        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        val failure = IllegalStateException("remove failed")
        whenever(tag.simperiumKey).thenReturn("work")
        whenever(tag.name).thenReturn("work")
        val notesQuery = mock<Query<Note>>()
        whenever(tag.findNotes(notesBucket, "work")).thenReturn(notesQuery)
        whenever(notesQuery.execute()).thenReturn(notesCursor)
        whenever(note.tags).thenReturn(listOf("work"))
        whenever(notesCursor.moveToNext()).thenReturn(true, false)
        whenever(notesCursor.getObject()).thenReturn(note)
        whenever(note.simperiumKey).thenReturn("key1")
        whenever(notesBucket.get("key1")).thenReturn(note)
        whenever(note.removeTag("work")).thenThrow(failure)

        val thrown = try {
            repository.deleteTag(tag)
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertSame(failure, thrown)
        verify(notesCursor).close()
        verify(tag, never()).delete()
    }

    @Test
    fun navigationTagsRegistersEveryListenerBeforeItsInitialQuery() = runTest {
        cursorReturns()

        repository.navigationTags(sortAlphabetically = false).first()

        inOrder(tagsBucket).apply {
            verify(tagsBucket).addOnSaveObjectListener(any())
            verify(tagsBucket).addOnDeleteObjectListener(any())
            verify(tagsBucket).addOnNetworkChangeListener(any())
            verify(tagsBucket).searchObjects(any())
        }
    }

    @Test
    fun navigationTagsPreservesManualOrderAndClosesItsCursor() = runTest {
        cursorReturns("work", "home")

        val tags = repository.navigationTags(sortAlphabetically = false).first()

        assertEquals(listOf("work", "home"), tags.map { tag -> tag.name })
        assertEquals(listOf("index ASCENDING", "null ASCENDING"), sortersOf(executedQuery()))
        assertEquals(listOf("name"), includesOf(executedQuery()))
        verify(cursor).close()
    }

    @Test
    fun navigationTagsPreservesAlphabeticalOrderAndClosesItsCursor() = runTest {
        cursorReturns("alpha", "Beta")

        val tags = repository.navigationTags(sortAlphabetically = true).first()

        assertEquals(listOf("alpha", "Beta"), tags.map { tag -> tag.name })
        assertEquals(listOf("LOWER(name) ASCENDING"), sortersOf(executedQuery()))
        assertEquals(listOf("name"), includesOf(executedQuery()))
        verify(cursor).close()
    }

    @Test
    fun navigationTagsClosesItsCursorWhenMaterializationFails() = runTest {
        val failure = IllegalStateException("object failed")
        whenever(cursor.moveToNext()).thenReturn(true)
        whenever(cursor.getObject()).thenThrow(failure)

        val thrown = try {
            repository.navigationTags(sortAlphabetically = false).first()
            null
        } catch (exception: IllegalStateException) {
            exception
        }

        assertEquals(failure.message, thrown?.message)
        verify(cursor).close()
    }

    @Test
    fun navigationTagsRefreshesForEveryBucketChangeAndRemovesTheExactListeners() = runTest {
        whenever(cursor.moveToNext()).thenReturn(false)
        val snapshots = mutableListOf<List<Tag>>()
        val job = backgroundScope.launch {
            repository.navigationTags(sortAlphabetically = false).take(4).toList(snapshots)
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(tagsBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(tagsBucket, Tag("saved"))
        runCurrent()
        deleteListener.onDeleteObject(tagsBucket, Tag("deleted"))
        runCurrent()
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "remote")
        runCurrent()

        assertEquals(4, snapshots.size)
        job.join()
        verify(tagsBucket).removeOnSaveObjectListener(same(saveListener))
        verify(tagsBucket).removeOnDeleteObjectListener(same(deleteListener))
        verify(tagsBucket).removeOnNetworkChangeListener(same(networkListener))
    }

    @Test
    fun navigationTagsConflatesABurstBeforeRunningItsQueryOnIo() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val queuedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, ioDispatcher)
        clearInvocations(tagsBucket)
        whenever(cursor.moveToNext()).thenReturn(false)
        val snapshots = mutableListOf<List<Tag>>()
        val job = backgroundScope.launch {
            queuedRepository.navigationTags(sortAlphabetically = false).take(2).toList(snapshots)
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(tagsBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(tagsBucket, Tag("saved"))
        deleteListener.onDeleteObject(tagsBucket, Tag("deleted"))
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "remote")
        runCurrent()
        verify(tagsBucket, never()).searchObjects(any())

        repeat(6) {
            ioDispatcher.runAll()
            runCurrent()
        }
        assertEquals(1, snapshots.size)
        verify(tagsBucket).searchObjects(any())

        saveListener.onSaveObject(tagsBucket, Tag("later"))
        runCurrent()
        repeat(2) {
            ioDispatcher.runAll()
            runCurrent()
        }

        job.join()
        assertEquals(2, snapshots.size)
        verify(tagsBucket, times(2)).searchObjects(any())
    }

    @Test
    fun allTagsCountsNotesInASinglePassWithoutPerTagCountQueries() = runTest {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        val tagNames = (1..10).map { "tag$it" }
        whenever(cursor.count).thenReturn(tagNames.size)
        cursorReturns(*tagNames.toTypedArray())

        val notes = listOf(
            Note("n1").apply { tags = listOf("tag1", "tag2", "tag1") },
            Note("n2").apply {
                tags = listOf("tag1", "tag3")
                isDeleted = true
            },
            Note("n3").apply { tags = listOf("tag2") },
        )
        val notesCursor = mockNotesCursor(notes)
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)

        val items = repository.allTags()

        assertEquals(10, items.size)
        assertEquals(2, items.first { it.tag.name == "tag1" }.noteCount)
        assertEquals(2, items.first { it.tag.name == "tag2" }.noteCount)
        assertEquals(1, items.first { it.tag.name == "tag3" }.noteCount)
        assertEquals(0, items.first { it.tag.name == "tag10" }.noteCount)
        assertEquals(emptyList<String>(), includesOf(executedQuery()))
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(notesBucket, times(1)).searchObjects(any())
        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun searchTagsDropsNoteCountProjectionAndUsesSingleNotesScan() = runTest {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(cursor.count).thenReturn(2)
        cursorReturns("grocery", "groceries")

        val notes = listOf(
            Note("n1").apply { tags = listOf("grocery") },
            Note("n2").apply { tags = listOf("grocery", "groceries") },
        )
        val notesCursor = mockNotesCursor(notes)
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)

        val items = repository.searchTags("gro")

        assertEquals(listOf("grocery" to 2, "groceries" to 1), items.map { it.tag.name to it.noteCount })
        assertEquals(emptyList<String>(), includesOf(executedQuery()))
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(notesBucket, times(1)).searchObjects(any())
        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun allTagsExcludesCollaboratorEmailsBeforeScanningNotes() = runTest {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(cursor.count).thenReturn(2)
        cursorReturns("alice@example.com", "bob@example.co.jp")

        val items = repository.allTags()

        assertEquals(emptyList<com.automattic.simplenote.models.TagItem>(), items)
        verify(notesBucket, never()).searchObjects(any())
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(cursor).close()
    }

    @Test
    fun allTagsClosesBothCursorsWhenNotesCursorMaterializationFails() = runTest {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(cursor.count).thenReturn(1)
        cursorReturns("work")

        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        // Not an IllegalStateException, which means rows were deleted meanwhile and the notes are read again.
        val failure = IllegalArgumentException("note cursor failed")
        whenever(notesCursor.moveToNext()).thenReturn(true)
        whenever(notesCursor.getObject()).thenThrow(failure)
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)

        val thrown = try {
            repository.allTags()
            null
        } catch (exception: IllegalArgumentException) {
            exception
        }

        assertSame(failure, thrown)
        verify(notesCursor).close()
        verify(cursor).close()
    }

    @Test
    fun tagsChangedConflatesBurstEmissionsAndUnregistersAllListenersOnCancellation() = runTest {
        val ioDispatcher = QueueingDispatcher()
        val queuedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, ioDispatcher)
        clearInvocations(tagsBucket)
        val firstEmissionGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val emissions = mutableListOf<Boolean>()
        val job = backgroundScope.launch {
            queuedRepository.tagsChanged().collect { value ->
                emissions.add(value)
                if (emissions.size == 1) {
                    firstEmissionGate.await()
                }
            }
        }
        runCurrent()
        ioDispatcher.runAll()
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(tagsBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        // Start processing the first emission, then burst 4 events across all 3 listeners while busy.
        saveListener.onSaveObject(tagsBucket, Tag("initial"))
        repeat(2) {
            ioDispatcher.runAll()
            runCurrent()
        }
        assertEquals(listOf(true), emissions)

        saveListener.onSaveObject(tagsBucket, Tag("saved"))
        deleteListener.onDeleteObject(tagsBucket, Tag("deleted"))
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "remote")
        saveListener.onSaveObject(tagsBucket, Tag("saved2"))

        firstEmissionGate.complete(Unit)
        repeat(4) {
            ioDispatcher.runAll()
            runCurrent()
        }

        // The 4-event burst conflates into a single follow-up emission.
        assertEquals(listOf(true, true), emissions)

        job.cancel()
        repeat(4) {
            ioDispatcher.runAll()
            runCurrent()
        }

        verify(tagsBucket).removeOnSaveObjectListener(same(saveListener))
        verify(tagsBucket).removeOnDeleteObjectListener(same(deleteListener))
        verify(tagsBucket).removeOnNetworkChangeListener(same(networkListener))
    }

    @Test
    fun allTagsCountsFromTheStartWhenNotesAreDeletedDuringTheWalk() = runTest {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(cursor.count).thenReturn(1)
        cursorReturns("tag1")
        val kept = Note("n1").apply { tags = listOf("tag1") }
        // A later window of rows is read by running the query again, which fails on a row that has gone.
        val interrupted = mock<Bucket.ObjectCursor<Note>>()
        whenever(interrupted.moveToNext()).thenReturn(true)
        whenever(interrupted.getObject())
            .thenReturn(kept)
            .thenThrow(IllegalStateException("Couldn't read row 1"))
        val complete = mockNotesCursor(listOf(kept, Note("n2").apply { tags = listOf("tag1") }))
        whenever(notesBucket.searchObjects(any())).thenReturn(interrupted, complete)

        val items = repository.allTags()

        assertEquals(listOf(2), items.map { it.noteCount })
        verify(interrupted).close()
        verify(complete).close()
    }

    @Test
    fun allTagsUsesTagNoteCountReaderWithoutScanningNotesBucket() = runTest {
        whenever(cursor.count).thenReturn(3)
        cursorReturns("alpha", "beta", "empty")
        var requestedTargets: Set<String>? = null
        val reader = TagNoteCountReader { targetTagNames ->
            requestedTargets = targetTagNames
            mapOf("alpha" to 4, "beta" to 1, "unrelated" to 9)
        }
        val readerRepository = SimperiumTagsRepository(
            tagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
            reader,
        )

        val items = readerRepository.allTags()

        assertEquals(setOf("alpha", "beta", "empty"), requestedTargets)
        assertEquals(
            listOf("alpha" to 4, "beta" to 1, "empty" to 0),
            items.map { it.tag.name to it.noteCount },
        )
        verify(notesBucket, never()).query()
        verify(notesBucket, never()).searchObjects(any())
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(cursor).close()
    }

    @Test
    fun searchTagsUsesTagNoteCountReaderWithoutScanningNotesBucket() = runTest {
        whenever(cursor.count).thenReturn(2)
        cursorReturns("grocery", "groceries")
        var requestedTargets: Set<String>? = null
        val reader = TagNoteCountReader { targetTagNames ->
            requestedTargets = targetTagNames
            mapOf("grocery" to 3, "groceries" to 2)
        }
        val readerRepository = SimperiumTagsRepository(
            tagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
            reader,
        )

        val items = readerRepository.searchTags("gro")

        assertEquals(setOf("grocery", "groceries"), requestedTargets)
        assertEquals(
            listOf("grocery" to 3, "groceries" to 2),
            items.map { it.tag.name to it.noteCount },
        )
        verify(notesBucket, never()).query()
        verify(notesBucket, never()).searchObjects(any())
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(cursor).close()
    }

    @Test
    fun allTagsExcludesCollaboratorEmailsBeforeInvokingTagNoteCountReader() = runTest {
        whenever(cursor.count).thenReturn(2)
        cursorReturns("alice@example.com", "work")
        var requestedTargets: Set<String>? = null
        val reader = TagNoteCountReader { targetTagNames ->
            requestedTargets = targetTagNames
            mapOf("work" to 2, "alice@example.com" to 5)
        }
        val readerRepository = SimperiumTagsRepository(
            tagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
            reader,
        )

        val items = readerRepository.allTags()

        assertEquals(setOf("work"), requestedTargets)
        assertEquals(listOf("work" to 2), items.map { it.tag.name to it.noteCount })
        verify(notesBucket, never()).searchObjects(any())
    }

    @Test
    fun allTagsRetriesTagNoteCountReaderOnTransientSQLiteException() = runTest {
        whenever(cursor.count).thenReturn(1)
        cursorReturns("work")
        var attempts = 0
        val reader = TagNoteCountReader { targetTagNames ->
            attempts++
            if (attempts == 1) {
                throw SQLiteException("database is locked")
            }
            assertEquals(setOf("work"), targetTagNames)
            mapOf("work" to 7)
        }
        val readerRepository = SimperiumTagsRepository(
            tagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
            reader,
        )

        val items = readerRepository.allTags()

        assertEquals(2, attempts)
        assertEquals(listOf("work" to 7), items.map { it.tag.name to it.noteCount })
        verify(notesBucket, never()).searchObjects(any())
    }

    private fun mockNotesCursor(notes: List<Note>): Bucket.ObjectCursor<Note> {
        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        var index = -1
        whenever(notesCursor.moveToNext()).thenAnswer {
            index++
            index < notes.size
        }
        whenever(notesCursor.getObject()).thenAnswer { notes[index] }
        return notesCursor
    }

    private class QueueingDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeFirst().run()
            }
        }
    }
}
