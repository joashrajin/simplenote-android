package com.automattic.simplenote.repositories

import android.database.sqlite.SQLiteFullException
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
 * Characterization tests pinning [SimperiumTagsRepository.suggestTags] to its query and sorting
 * contract: matching tag names read from the indexed `name` column, ordered by live note counts
 * descending from `countNotesByTag`, the raw query contains-matched against tag names with LIKE,
 * and a query ending in the literal `tag:` prefix listing every tag unfiltered.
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
        repository = SimperiumTagsRepository(
            tagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
            changeDebounceMs = 0L,
        )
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

    private fun indexedCursorReturns(vararg entries: Pair<String, String?>) {
        val moveResults = entries.map { true } + false
        whenever(cursor.moveToNext())
            .thenReturn(moveResults.first(), *moveResults.drop(1).toTypedArray())
        whenever(cursor.getColumnIndex(Tag.NAME_PROPERTY)).thenReturn(0)
        if (entries.isNotEmpty()) {
            val keys = entries.map { it.first }
            val names = entries.map { it.second }
            whenever(cursor.simperiumKey).thenReturn(keys.first(), *keys.drop(1).toTypedArray())
            whenever(cursor.getString(0)).thenReturn(names.first(), *names.drop(1).toTypedArray())
        }
    }

    private fun stubNotesForCounts(notes: List<Note>): Bucket.ObjectCursor<Note> {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        val notesCursor = mockNotesCursor(notes)
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)
        return notesCursor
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
    fun suggestTagsMatchesTheRawQueryAnywhereInTheNameOrderedByLiveCount() = runTest {
        indexedCursorReturns("grocery" to "grocery", "groceries" to "groceries")
        val notesCursor = stubNotesForCounts(
            listOf(
                Note("n1").apply { tags = listOf("groceries") },
                Note("n2").apply { tags = listOf("groceries", "grocery") },
            ),
        )

        val names = repository.suggestTags("gro")

        assertEquals(listOf("groceries", "grocery"), names)
        val query = executedQuery()
        assertEquals(listOf("name LIKE %gro%"), conditionsOf(query))
        assertEquals(emptyList<String>(), sortersOf(query))
        assertEquals(listOf(Tag.NAME_PROPERTY), includesOf(query))
        verify(cursor, never()).getObject()
        verify(notesBucket, times(1)).searchObjects(any())
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun suggestTagsDoesNotCountTrashedNotesWhenWalkingTheNotes() = runTest {
        indexedCursorReturns("trashed" to "trashed", "used" to "used")
        stubNotesForCounts(
            listOf(
                Note("n1").apply { tags = listOf("used") },
                Note("n2").apply {
                    tags = listOf("trashed")
                    isDeleted = true
                },
                Note("n3").apply {
                    tags = listOf("trashed")
                    isDeleted = true
                },
            ),
        )

        val names = repository.suggestTags("tag:")

        assertEquals(listOf("used", "trashed"), names)
    }

    @Test
    fun suggestTagsFallsBackToSimperiumKeyWhenIndexedNameIsNull() = runTest {
        indexedCursorReturns("work" to null)
        val notesCursor = stubNotesForCounts(emptyList())

        val names = repository.suggestTags("wor")

        assertEquals(listOf("work"), names)
        verify(cursor, never()).getObject()
        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun suggestTagsWithATrailingTagPrefixListsEveryTagOrderedByLiveCount() = runTest {
        indexedCursorReturns("kitchen" to "kitchen", "work" to "work")
        val notesCursor = stubNotesForCounts(
            listOf(
                Note("n1").apply { tags = listOf("work") },
            ),
        )

        val names = repository.suggestTags("tag:")

        assertEquals(listOf("work", "kitchen"), names)
        val query = executedQuery()
        assertEquals(emptyList<String>(), conditionsOf(query))
        assertEquals(emptyList<String>(), sortersOf(query))
        assertEquals(listOf(Tag.NAME_PROPERTY), includesOf(query))
        verify(cursor, never()).getObject()
        verify(notesBucket, times(1)).searchObjects(any())
        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun suggestTagsTreatsAnyQueryEndingInTheTagPrefixAsUnfilteredAndSkipsNoteCountsWhenEmpty() = runTest {
        cursorReturns()

        val names = repository.suggestTags("grocery tag:")

        assertEquals(emptyList<String>(), names)
        assertEquals(emptyList<String>(), conditionsOf(executedQuery()))
        verify(notesBucket, never()).searchObjects(any())
        verify(notesBucket, never()).count(any<Query<Note>>())
        verify(cursor).close()
    }

    @Test
    fun suggestTagsFiltersOnTheRawQueryTextIncludingAnEmbeddedTagPrefix() = runTest {
        cursorReturns()

        val names = repository.suggestTags("tag:g")

        assertEquals(emptyList<String>(), names)
        // The legacy query never stripped the prefix: the raw text is LIKE-matched as-is.
        assertEquals(listOf("name LIKE %tag:g%"), conditionsOf(executedQuery()))
        verify(notesBucket, never()).searchObjects(any())
        verify(cursor).close()
    }

    @Test
    fun suggestTagsClosesItsCursors() = runTest {
        indexedCursorReturns("kitchen" to "kitchen")
        val notesCursor = stubNotesForCounts(emptyList())

        repository.suggestTags("kit")

        verify(cursor).close()
        verify(notesCursor).close()
    }

    @Test
    fun suggestTagsCancelsDuringFallbackNotesWalkAndClosesCursor() = runTest {
        indexedCursorReturns("kitchen" to "kitchen")
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)
        var job: kotlinx.coroutines.Job? = null
        var rowsVisited = 0
        whenever(notesCursor.moveToNext()).thenAnswer {
            rowsVisited++
            if (rowsVisited == 1) {
                job?.cancel()
            }
            true
        }

        job = launch {
            repository.suggestTags("kit")
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, rowsVisited)
        verify(notesCursor).close()
        verify(notesCursor, never()).getObject()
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
        val cursors = arrayOf(
            mockTagsCursor(),
            mockTagsCursor(Tag("saved")),
            mockTagsCursor(),
            mockTagsCursor(Tag("remote")),
        )
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursors[0], *cursors.drop(1).toTypedArray())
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
        val queuedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, ioDispatcher, changeDebounceMs = 0L)
        clearInvocations(tagsBucket)
        val initialCursor = mockTagsCursor()
        val laterCursor = mockTagsCursor(Tag("later"))
        whenever(tagsBucket.searchObjects(any())).thenReturn(initialCursor, laterCursor)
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
    fun navigationTagsDeduplicatesConsecutiveIdenticalSnapshots() = runTest {
        val cursors = arrayOf(
            mockTagsCursor(Tag("work").apply { name = "work" }, Tag("zoo").apply { name = "zoo" }),
            mockTagsCursor(Tag("work").apply { name = "work" }, Tag("zoo").apply { name = "zoo" }),
            mockTagsCursor(Tag("work").apply { name = "work" }, Tag("zoo").apply { name = "zoo" }),
            mockTagsCursor(Tag("work").apply { name = "Work" }, Tag("zoo").apply { name = "zoo" }),
        )
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursors[0], *cursors.drop(1).toTypedArray())
        val snapshots = mutableListOf<List<Tag>>()
        val job = backgroundScope.launch {
            repository.navigationTags(sortAlphabetically = false).take(2).toList(snapshots)
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        // Two no-op bucket events return fresh Tag instances with identical (simperiumKey, name).
        saveListener.onSaveObject(tagsBucket, Tag("work"))
        runCurrent()
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "work")
        runCurrent()
        assertEquals(1, snapshots.size)

        // A case-only rename with the same simperiumKey emits a new snapshot.
        saveListener.onSaveObject(tagsBucket, Tag("work").apply { name = "Work" })
        runCurrent()

        job.join()
        assertEquals(2, snapshots.size)
        assertEquals(listOf("work", "zoo"), snapshots[0].map { it.name })
        assertEquals(listOf("Work", "zoo"), snapshots[1].map { it.name })
    }

    @Test
    fun navigationTagsEmitsWhenTagOrderChanges() = runTest {
        val firstOrder = mockTagsCursor(Tag("alpha"), Tag("beta"))
        val secondOrder = mockTagsCursor(Tag("beta"), Tag("alpha"))
        whenever(tagsBucket.searchObjects(any())).thenReturn(firstOrder, secondOrder)
        val snapshots = mutableListOf<List<Tag>>()
        val job = backgroundScope.launch {
            repository.navigationTags(sortAlphabetically = false).take(2).toList(snapshots)
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        saveListener.onSaveObject(tagsBucket, Tag("beta"))
        runCurrent()

        job.join()
        assertEquals(2, snapshots.size)
        assertEquals(listOf("alpha", "beta"), snapshots[0].map { it.name })
        assertEquals(listOf("beta", "alpha"), snapshots[1].map { it.name })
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
        val queuedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, ioDispatcher, changeDebounceMs = 0L)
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

    private fun mockTagsCursor(vararg tags: Tag): Bucket.ObjectCursor<Tag> {
        val tagsCursor = mock<Bucket.ObjectCursor<Tag>>()
        var index = -1
        whenever(tagsCursor.moveToNext()).thenAnswer {
            index++
            index < tags.size
        }
        whenever(tagsCursor.getObject()).thenAnswer { tags[index] }
        return tagsCursor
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

    @Test
    fun aTagThatCannotBeStoredIsNotAddedFromTheDialog() = runTest {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenThrow(SQLiteFullException())

        assertFalse(repository.saveTagAsync("new"))
    }

    // Which fails an import, where false would drop the tag from its note.
    @Test(expected = SQLiteFullException::class)
    fun aTagThatCannotBeStoredIsNotTakenForAnInvalidOne() {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenThrow(SQLiteFullException())

        repository.saveTag("new")
    }

    @Test
    fun aRenameThatCannotStoreTheNewTagLeavesTheOldOne() = runTest {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenThrow(SQLiteFullException())
        stubNotesForCounts(emptyList())
        val oldTag = Tag(TagUtils.hashTag("old")).apply {
            setBucket(tagsBucket)
            name = "old"
            setIndex(0)
        }

        assertFalse(repository.renameTag("new", oldTag))

        assertNull(repository.renamedTo(oldTag.simperiumKey))
    }

    @Test
    fun aChangeOfCaseThatFailsKeepsTheOldNameAndCanBeRepeated() = runTest {
        val oldTag = tag("Work")
        whenever(notesBucket.query()).thenThrow(SQLiteFullException())

        assertFalse(repository.renameTag("work", oldTag))

        assertEquals("Work", oldTag.name)
        verify(tagsBucket, never()).sync(oldTag)
    }

    @Test
    fun aRenameThatCannotReadTheNotesCreatesNoTag() = runTest {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(notesBucket.query()).thenThrow(SQLiteFullException())

        assertFalse(repository.renameTag("new", tag("old")))

        verify(tagsBucket, never()).newObject(any())
    }

    @Test
    fun navigationTagsEmitsInitialSnapshotImmediatelyAndCoalesces100EventBurstIntoOneQuery() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val debouncedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, dispatcher)
        clearInvocations(tagsBucket)
        val initialCursor = mockTagsCursor(Tag("initial"))
        val updatedCursor = mockTagsCursor(Tag("initial"), Tag("burst"))
        whenever(tagsBucket.searchObjects(any())).thenReturn(initialCursor, updatedCursor)

        val snapshots = mutableListOf<List<Tag>>()
        val job = backgroundScope.launch {
            debouncedRepository.navigationTags(sortAlphabetically = false).collect { snapshots.add(it) }
        }
        runCurrent()

        assertEquals(1, snapshots.size)
        assertEquals(listOf("initial"), snapshots[0].map { it.name })
        verify(tagsBucket, times(1)).searchObjects(any())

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

        repeat(100) { index ->
            when (index % 3) {
                0 -> saveListener.onSaveObject(tagsBucket, Tag("tag-$index"))
                1 -> deleteListener.onDeleteObject(tagsBucket, Tag("tag-$index"))
                else -> networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.INDEX, null)
            }
            advanceTimeBy(1)
        }
        runCurrent()

        // 100ms elapsed (< 200ms window): no extra query yet.
        assertEquals(1, snapshots.size)
        verify(tagsBucket, times(1)).searchObjects(any())

        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()

        assertEquals(2, snapshots.size)
        assertEquals(listOf("initial", "burst"), snapshots[1].map { it.name })
        verify(tagsBucket, times(2)).searchObjects(any())
        job.cancel()
    }

    @Test
    fun tagsChangedCoalesces100EventBurstIntoSingleEmissionPer200msWindow() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val debouncedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, dispatcher)
        clearInvocations(tagsBucket)

        val emissions = mutableListOf<Boolean>()
        val job = backgroundScope.launch {
            debouncedRepository.tagsChanged().collect { emissions.add(it) }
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

        repeat(100) { index ->
            when (index % 3) {
                0 -> saveListener.onSaveObject(tagsBucket, Tag("tag-$index"))
                1 -> deleteListener.onDeleteObject(tagsBucket, Tag("tag-$index"))
                else -> networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.INDEX, null)
            }
            advanceTimeBy(1)
        }
        runCurrent()
        assertEquals(emptyList<Boolean>(), emissions)

        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf(true), emissions)
        job.cancel()
    }

    @Test
    fun continuousTrafficDeliversPeriodicRefreshesWithoutStarvingAndNeverDropsFinalUpdate() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val debouncedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, dispatcher)
        clearInvocations(tagsBucket)

        val emissions = mutableListOf<Boolean>()
        val job = backgroundScope.launch {
            debouncedRepository.tagsChanged().collect { emissions.add(it) }
        }
        runCurrent()

        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        repeat(20) { index ->
            networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "tag-$index")
            advanceTimeBy(50)
        }
        runCurrent()

        assertTrue("Expected at least 4 periodic refreshes in 1s, got ${emissions.size}", emissions.size >= 4)

        val countBeforeFinal = emissions.size
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.MODIFY, "final-tag")
        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()

        assertEquals(countBeforeFinal + 1, emissions.size)
        job.cancel()
    }

    @Test
    fun resetEventIsNotSuppressedByCoalescing() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val debouncedRepository = SimperiumTagsRepository(tagsBucket, notesBucket, dispatcher)
        clearInvocations(tagsBucket)

        val emissions = mutableListOf<Boolean>()
        val job = backgroundScope.launch {
            debouncedRepository.tagsChanged().collect { emissions.add(it) }
        }
        runCurrent()

        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.RESET, null)
        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf(true), emissions)
        job.cancel()
    }

    @Test
    fun aFailedRenameDoesNotBringBackTheRecordOfATagThatExistsAgain() = runTest {
        val saved = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            repository = SimperiumTagsRepository(tagsBucket, notesBucket, coroutinesTestRule.testDispatcher)
            verify(tagsBucket).addOnSaveObjectListener(capture())
            lastValue
        }
        stubNotesForCounts(emptyList())
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenAnswer { tag(it.getArgument(0)) }
        assertTrue(repository.renameTag("x", tag("b")))
        assertEquals("x", repository.renamedTo("b"))

        // While another rename reads the notes, the user adds "b" again, and the read then fails.
        whenever(notesBucket.query()).thenAnswer {
            saved.onSaveObject(tagsBucket, tag("b"))
            throw SQLiteFullException()
        }
        assertFalse(repository.renameTag("c", tag("a")))

        assertNull(repository.renamedTo("b"))
        assertNull(repository.renamedTo("a"))
    }

    private fun tag(tagName: String) = Tag(TagUtils.hashTag(tagName)).apply {
        setBucket(tagsBucket)
        name = tagName
        setIndex(0)
    }
}
