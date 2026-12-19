package com.automattic.simplenote.repositories

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class SimperiumCollaboratorsRepositoryTest {
    @get:Rule
    val rule = InstantTaskExecutorRule()
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val mockBucket: Bucket<*> = mock(Bucket::class.java)
    private val notesBucket = mock(Bucket::class.java) as Bucket<Note>

    private val collaboratorsRepository = SimperiumCollaboratorsRepository(
        notesBucket,
        coroutinesTestRule.testDispatcher
    )

    private val noteId = "key1"
    private val note = Note(noteId).apply {
        content = "Hello World"
        tags = listOf("tag1", "tag2", "test@email.com", "name@example.co.jp", "name@test", "あいうえお@example.com")
        bucket = mockBucket
    }

    @Before
    fun setup() {
        whenever(notesBucket.get(any())).thenReturn(note)
    }

    @Test
    fun validEmailsShouldBeValidCollaborator() {
        assertTrue(collaboratorsRepository.isValidCollaborator("name1@test.com"))
        // Email with + sign
        assertTrue(collaboratorsRepository.isValidCollaborator("name12.lastname+503@test.com"))
        // IP address
        assertTrue(collaboratorsRepository.isValidCollaborator("name12_lastname+503@192.168.43.54"))
        assertTrue(collaboratorsRepository.isValidCollaborator("name12-lastname+503@192.168.43.54"))
        // Email top level domain
        assertTrue(collaboratorsRepository.isValidCollaborator("name@example.co.jp"))

    }

    @Test
    fun invalidEmailsShouldBeInvalidCollaborator() {
        // Email without complete domain
        assertFalse(collaboratorsRepository.isValidCollaborator("name@test"))
        assertFalse(collaboratorsRepository.isValidCollaborator("d"))
        // Valid URL but not email
        assertFalse(collaboratorsRepository.isValidCollaborator("nametest.com"))
        // With subdomain
        assertFalse(collaboratorsRepository.isValidCollaborator("sub.test@test"))
        // With double @
        assertFalse(collaboratorsRepository.isValidCollaborator("test@@test.com"))
        assertFalse(collaboratorsRepository.isValidCollaborator("あいうえお@example.com"))
        assertFalse(collaboratorsRepository.isValidCollaborator("just”not”right@example.com"))
    }

    @Test
    fun getCollaboratorsShouldReturnJustEmails() = runTest {
        val expected = CollaboratorsActionResult.CollaboratorsList(listOf("test@email.com", "name@example.co.jp"))
        val result = collaboratorsRepository.getCollaborators(noteId)

        assertEquals(expected, result)
    }

    @Test
    fun getCollaboratorsWhenNoteInTrashShouldReturnError() = runTest {
        note.isDeleted = true

        val result = collaboratorsRepository.getCollaborators(noteId)

        val expected = CollaboratorsActionResult.NoteInTrash
        assertEquals(expected, result)
    }

    @Test
    fun getCollaboratorsWhenNoteIsDeletedShouldReturnError() = runTest {
        whenever(notesBucket.get(any())).thenThrow(BucketObjectMissingException())

        val result = collaboratorsRepository.getCollaborators(noteId)

        val expected = CollaboratorsActionResult.NoteDeleted
        assertEquals(expected, result)
    }

    @Test
    fun addCollaboratorShouldAddATagToNote() = runTest {
        val collaborator = "test1@email.com"

        val result = collaboratorsRepository.addCollaborator(noteId, collaborator)

        val newCollaborators = listOf("test@email.com", "name@example.co.jp", collaborator)
        val expected = CollaboratorsActionResult.CollaboratorsList(newCollaborators)
        assertEquals(expected, result)
    }

    @Test
    fun addCollaboratorWhenNoteInTrashShouldReturnError() = runTest {
        note.isDeleted = true
        val collaborator = "test1@email.com"

        val result = collaboratorsRepository.addCollaborator(noteId, collaborator)

        val expected = CollaboratorsActionResult.NoteInTrash
        assertEquals(expected, result)
    }

    @Test
    fun addCollaboratorWhenNoteIsDeletedShouldReturnError() = runTest {
        whenever(notesBucket.get(any())).thenThrow(BucketObjectMissingException())
        val collaborator = "test1@email.com"

        val result = collaboratorsRepository.addCollaborator(noteId, collaborator)

        val expected = CollaboratorsActionResult.NoteDeleted
        assertEquals(expected, result)
    }

    @Test
    fun removeCollaboratorShouldAddATagToNote() = runTest {
        val collaborator = "name@example.co.jp"

        val result = collaboratorsRepository.removeCollaborator(noteId, collaborator)

        val newCollaborators = listOf("test@email.com")
        val expected = CollaboratorsActionResult.CollaboratorsList(newCollaborators)
        assertEquals(expected, result)
    }

    @Test
    fun removeCollaboratorWhenNoteInTrashShouldReturnError() = runTest {
        note.isDeleted = true
        val collaborator = "test1@email.com"

        val result = collaboratorsRepository.removeCollaborator(noteId, collaborator)

        val expected = CollaboratorsActionResult.NoteInTrash
        assertEquals(expected, result)
    }

    @Test
    fun removeCollaboratorWhenNoteIsDeletedShouldReturnError() = runTest {
        whenever(notesBucket.get(any())).thenThrow(BucketObjectMissingException())
        val collaborator = "test1@email.com"

        val result = collaboratorsRepository.removeCollaborator(noteId, collaborator)

        val expected = CollaboratorsActionResult.NoteDeleted
        assertEquals(expected, result)
    }

    @Test
    fun addCollaboratorRunsLookupAndSaveOnIoDispatcher() = runTest {
        val ioDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler))
        var getOnIo = false
        var saveOnIo = false
        val bucket = mock(Bucket::class.java) as Bucket<Note>
        val targetNote = Note(noteId).apply {
            content = "Hello World"
            tags = listOf("tag1")
            this.bucket = bucket
        }
        whenever(bucket.get(noteId)).thenAnswer {
            getOnIo = ioDispatcher.inDispatch
            targetNote
        }
        whenever(bucket.sync(any())).thenAnswer {
            saveOnIo = ioDispatcher.inDispatch
            Unit
        }
        val repo = SimperiumCollaboratorsRepository(bucket, ioDispatcher)

        val result = repo.addCollaborator(noteId, "new@example.com")

        assertTrue("notesBucket.get() must run on ioDispatcher", getOnIo)
        assertTrue("note.save() must run on ioDispatcher", saveOnIo)
        assertEquals(CollaboratorsActionResult.CollaboratorsList(listOf("new@example.com")), result)
    }

    @Test
    fun removeCollaboratorRunsLookupAndSaveOnIoDispatcher() = runTest {
        val ioDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler))
        var getOnIo = false
        var saveOnIo = false
        val bucket = mock(Bucket::class.java) as Bucket<Note>
        val targetNote = Note(noteId).apply {
            content = "Hello World"
            tags = listOf("tag1", "old@example.com")
            this.bucket = bucket
        }
        whenever(bucket.get(noteId)).thenAnswer {
            getOnIo = ioDispatcher.inDispatch
            targetNote
        }
        whenever(bucket.sync(any())).thenAnswer {
            saveOnIo = ioDispatcher.inDispatch
            Unit
        }
        val repo = SimperiumCollaboratorsRepository(bucket, ioDispatcher)

        val result = repo.removeCollaborator(noteId, "old@example.com")

        assertTrue("notesBucket.get() must run on ioDispatcher", getOnIo)
        assertTrue("note.save() must run on ioDispatcher", saveOnIo)
        assertEquals(CollaboratorsActionResult.CollaboratorsList(emptyList()), result)
    }

    private class RecordingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var inDispatch = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(context) {
                inDispatch = true
                try {
                    block.run()
                } finally {
                    inDispatch = false
                }
            }
        }
    }
}
