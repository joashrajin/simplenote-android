package com.automattic.simplenote.repositories

import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Characterization tests for the [NotesRepository] contract's failure and ghost-note edges. */
@ExperimentalCoroutinesApi
class NotesRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val notesBucket = mock<Bucket<Note>>()
    private val cursor = mock<Bucket.ObjectCursor<Note>>()
    private lateinit var repository: NotesRepository

    @Before
    fun setUp() {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(any())).thenReturn(cursor)
        repository = SimperiumNotesRepository(notesBucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)
    }

    private fun ghostNote(key: String = "key1"): Note = mock<Note>().also { note ->
        whenever(note.simperiumKey).thenReturn(key)
        whenever(notesBucket.get(key)).thenThrow(BucketObjectMissingException())
        val objectStore = mock<Bucket.ObjectCursor<Note>>()
        whenever(notesBucket.allObjects()).thenReturn(objectStore)
        whenever(objectStore.moveToNext()).thenReturn(true, false)
        whenever(objectStore.getObject()).thenReturn(note)
    }

    @Test
    fun searchRethrowsANonSqlLazyFillFailureAndClosesTheCursor() {
        val failure = IllegalStateException("cursor failed")
        whenever(cursor.count).thenThrow(failure)

        val thrown = assertThrows(IllegalStateException::class.java) {
            runTest {
                repository.search(NoteSearchRequest(NoteFilter.AllNotes, "hello", SortOrder.MODIFIED_DESC, true))
            }
        }

        assertSame(failure, thrown)
        verify(cursor).close()
    }

    @Test
    fun setPreviewEnabledAppliesToAGhostNoteFoundByTheObjectStoreScan() = runTest {
        val note = ghostNote()

        repository.setPreviewEnabled("key1", true)

        verify(note).isPreviewEnabled = true
        verify(note).save()
    }

    @Test
    fun setPublishedAppliesToAGhostNoteFoundByTheObjectStoreScan() = runTest {
        val note = ghostNote()

        repository.setPublished("key1", true)

        verify(note).isPublished = true
        verify(note).save()
    }

    @Test
    fun setPinnedAppliesToAGhostNoteFoundByTheObjectStoreScan() = runTest {
        val note = ghostNote()
        whenever(note.isPinned).thenReturn(true)

        repository.setPinned(listOf("key1"), false)

        verify(note).isPinned = false
        verify(note).modificationDate = any()
        verify(note).save()
    }

    @Test
    fun emptyTrashClosesTheCursorWhenDeletingANoteFails() {
        val note = mock<Note>()
        val failure = IllegalStateException("delete failed")
        whenever(cursor.moveToNext()).thenReturn(true, false)
        whenever(cursor.getObject()).thenReturn(note)
        whenever(note.simperiumKey).thenReturn("key1")
        whenever(note.isDeleted).thenReturn(true)
        whenever(notesBucket.get("key1")).thenReturn(note)
        whenever(note.delete()).thenThrow(failure)

        val thrown = assertThrows(IllegalStateException::class.java) {
            runTest { repository.emptyTrash() }
        }

        assertSame(failure, thrown)
        verify(cursor).close()
    }

    @Test
    fun hasUnsyncedNotesStopsReadingAfterTheFirstUnsyncedNote() = runTest {
        val unsyncedNote = mock<Note>()
        whenever(unsyncedNote.isNew).thenReturn(true)
        val objectStore = mock<Bucket.ObjectCursor<Note>>()
        whenever(notesBucket.allObjects()).thenReturn(objectStore)
        whenever(objectStore.moveToNext()).thenReturn(true)
        whenever(objectStore.getObject()).thenReturn(unsyncedNote)

        assertTrue(repository.hasUnsyncedNotes())

        verify(objectStore, times(1)).moveToNext()
        verify(objectStore).close()
    }

    @Test
    fun hasUnsyncedNotesWithSyncTimesDetectsAllUnsyncedStatesWithZeroCursorReads() = runTest {
        val fixture = NotesBucketFixture()
        var storeReads = 0
        fixture.store.afterRead = { storeReads++ }
        val repo = SimperiumNotesRepository(
            fixture.bucket,
            SearchQueryBuilder(),
            coroutinesTestRule.testDispatcher,
            fixture.noteSyncTimes,
        )

        fixture.addSyncedNote("synced", "synced")
        storeReads = 0
        assertFalse(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        // Newly created (unstored in NoteWriteQueue)
        repo.createNote("new content", "new-key")
        assertTrue(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        // Stored and queued in Simperium local queue
        fixture.pool.runAll()
        fixture.noteSyncTimes.bucketListener.onLocalQueueChange(fixture.bucket, setOf("new-key"))
        storeReads = 0
        assertTrue(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        // Synced again
        fixture.noteSyncTimes.bucketListener.onLocalQueueChange(fixture.bucket, emptySet())
        assertFalse(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        // Modified (unstored in NoteWriteQueue)
        val existing = fixture.bucket.get("synced")
        existing.content = "edited"
        existing.save()
        storeReads = 0
        assertTrue(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        fixture.pool.runAll()
        fixture.noteSyncTimes.bucketListener.onLocalQueueChange(fixture.bucket, emptySet())
        assertFalse(repo.hasUnsyncedNotes())

        // Pending delete in NoteWriteQueue
        repo.permanentlyDelete("synced")
        storeReads = 0
        assertTrue(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)

        // Restored unsent key at startup
        fixture.pool.runAll()
        fixture.noteSyncTimes.bucketListener.onLocalQueueChange(fixture.bucket, setOf("restored-key"))
        storeReads = 0
        assertTrue(repo.hasUnsyncedNotes())
        assertEquals(0, storeReads)
    }

    @Test
    fun getStoredNoteMissWithPopulatedCursorKeysDoesNotDeserializeUnrelatedNotes() = runTest {
        whenever(notesBucket.get("missing")).thenThrow(BucketObjectMissingException())
        val objectStore = mock<Bucket.ObjectCursor<Note>>()
        whenever(notesBucket.allObjects()).thenReturn(objectStore)
        var index = -1
        val keys = listOf("key1", "key2", "key3")
        whenever(objectStore.moveToNext()).thenAnswer { ++index < keys.size }
        whenever(objectStore.simperiumKey).thenAnswer { keys[index] }

        assertNull(repository.getStoredNote("missing"))

        verify(objectStore, never()).getObject()
        verify(objectStore).close()
    }

    @Test
    fun getRevisionsMapsAnEmptyRevisionMapToAnEmptySuccess() = runTest {
        val note = mock<Note>()
        whenever(notesBucket.get("key1")).thenReturn(note)

        val result = async(coroutinesTestRule.testDispatcher) { repository.getRevisions("key1", 30) }
        runCurrent()
        argumentCaptor<Bucket.RevisionsRequestCallbacks<Note>>().run {
            verify(notesBucket).getRevisions(eq(note), eq(30), capture())
            firstValue.onComplete(linkedMapOf())
        }

        assertEquals(RevisionsResult.Success(emptyList()), result.await())
    }
}
