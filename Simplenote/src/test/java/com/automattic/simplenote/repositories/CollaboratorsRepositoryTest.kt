package com.automattic.simplenote.repositories

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Characterization tests for the [CollaboratorsRepository] contract's uncovered query, canonical-tag and flow behaviour. */
@ExperimentalCoroutinesApi
class CollaboratorsRepositoryTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val notesBucket = mock<Bucket<Note>>()
    private lateinit var repository: CollaboratorsRepository
    private lateinit var note: Note

    @Before
    fun setUp() {
        repository = SimperiumCollaboratorsRepository(notesBucket, coroutinesTestRule.testDispatcher)
        note = Note("key1").apply {
            content = "Hello World"
            tags = listOf("Alice@Example.com", "bob@example.com", "not-an-email")
            bucket = mock<Bucket<Note>>()
        }
        whenever(notesBucket.get("key1")).thenReturn(note)
    }

    @Test
    fun getCollaboratorsMatchesTheQueryIgnoringCase() = runTest {
        val result = repository.getCollaborators("key1", "ALICE")

        assertEquals(CollaboratorsActionResult.CollaboratorsList(listOf("Alice@Example.com")), result)
    }

    @Test
    fun getCollaboratorsWithAnEmptyQueryReturnsEveryValidEmailOnly() = runTest {
        val result = repository.getCollaborators("key1", "")

        assertEquals(
            CollaboratorsActionResult.CollaboratorsList(listOf("Alice@Example.com", "bob@example.com")),
            result,
        )
    }

    @Test
    fun addCollaboratorStoresANonEmailTagButDoesNotReturnIt() = runTest {
        val result = repository.addCollaborator("key1", "not-an-email")

        assertEquals(
            CollaboratorsActionResult.CollaboratorsList(listOf("Alice@Example.com", "bob@example.com")),
            result,
        )
        assertEquals(listOf("Alice@Example.com", "bob@example.com", "not-an-email"), note.tags)
    }

    @Test
    fun removeCollaboratorDropsEveryCanonicalVariantOfTheEmail() = runTest {
        val result = repository.removeCollaborator("key1", "alice@example.com")

        assertEquals(CollaboratorsActionResult.CollaboratorsList(listOf("bob@example.com")), result)
    }

    @Test
    fun collaboratorsChangedEmitsOnlyForTheRequestedNoteAndRemovesItsListeners() = runTest {
        val emissions = mutableListOf<Boolean>()
        val job = launch(coroutinesTestRule.testDispatcher) {
            repository.collaboratorsChanged("key1").collect { emissions.add(it) }
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Note>>().run {
            verify(notesBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Note>>().run {
            verify(notesBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Note>>().run {
            verify(notesBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(notesBucket, Note("other"))
        runCurrent()
        assertEquals(emptyList<Boolean>(), emissions)

        saveListener.onSaveObject(notesBucket, note)
        runCurrent()
        assertEquals(listOf(true), emissions)

        deleteListener.onDeleteObject(notesBucket, note)
        networkListener.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "key1")
        networkListener.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, null)
        networkListener.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "other")
        runCurrent()
        assertEquals(listOf(true, true, true), emissions)

        verify(notesBucket, never()).removeOnSaveObjectListener(any())
        job.cancel()
        advanceUntilIdle()

        verify(notesBucket).removeOnSaveObjectListener(saveListener)
        verify(notesBucket).removeOnDeleteObjectListener(deleteListener)
        verify(notesBucket).removeOnNetworkChangeListener(networkListener)
    }

    @Test
    fun getCollaboratorsWaitsForTheInjectedDispatcher() = runTest {
        val repository = SimperiumCollaboratorsRepository(
            notesBucket,
            StandardTestDispatcher(coroutinesTestRule.testDispatcher.scheduler),
        )
        clearInvocations(notesBucket)
        val result = async(coroutinesTestRule.testDispatcher) { repository.getCollaborators("key1") }

        verify(notesBucket, never()).get("key1")

        advanceUntilIdle()
        assertEquals(
            CollaboratorsActionResult.CollaboratorsList(listOf("Alice@Example.com", "bob@example.com")),
            result.await(),
        )
    }
}
