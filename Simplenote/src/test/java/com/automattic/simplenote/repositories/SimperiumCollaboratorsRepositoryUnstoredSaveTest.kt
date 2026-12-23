package com.automattic.simplenote.repositories

import android.app.Application
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.CollaboratorsActionResult.CollaboratorsList
import com.automattic.simplenote.repositories.CollaboratorsActionResult.NoteInTrash
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The repository over Simperium's own bucket, while the bucket's pool still holds a save. */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimperiumCollaboratorsRepositoryUnstoredSaveTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fixture = NotesBucketFixture()
    private val repository = SimperiumCollaboratorsRepository(fixture.bucket, coroutinesTestRule.testDispatcher)

    @Test
    fun addingACollaboratorKeepsTheUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save { content = "typed" }

        assertEquals(CollaboratorsList(listOf(FRIEND)), repository.addCollaborator(KEY, FRIEND))
        fixture.pool.runAll()

        assertStored("typed", listOf(FRIEND))
    }

    @Test
    fun removingACollaboratorKeepsTheUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save { tags = listOf(FRIEND, OTHER) }
        fixture.pool.runAll()
        save { content = "typed" }

        assertEquals(CollaboratorsList(listOf(OTHER)), repository.removeCollaborator(KEY, FRIEND))
        fixture.pool.runAll()

        assertStored("typed", listOf(OTHER))
    }

    @Test
    fun twoCollaboratorsAddedBeforeEitherIsStoredAreBothKept() = runTest {
        fixture.addSyncedNote(KEY, "synced")

        repository.addCollaborator(KEY, FRIEND)
        repository.addCollaborator(KEY, OTHER)

        assertEquals(CollaboratorsList(listOf(FRIEND, OTHER)), repository.getCollaborators(KEY, null))
        fixture.pool.runAll()
        assertStored("synced", listOf(FRIEND, OTHER))
    }

    @Test
    fun aNoteWhoseTrashingIsNotStoredYetIsInTheTrash() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save { isDeleted = true }

        assertEquals(NoteInTrash, repository.addCollaborator(KEY, FRIEND))
    }

    private fun assertStored(content: String, tags: List<String>) {
        val stored: Note = fixture.bucket.get(KEY)
        assertEquals(content, stored.content)
        assertEquals(tags, stored.tags)
    }

    private fun save(change: Note.() -> Unit) {
        val note: Note = fixture.bucket.get(KEY)
        note.change()
        note.save()
    }

    companion object {
        private const val KEY = "note"
        private const val FRIEND = "friend@example.com"
        private const val OTHER = "other@example.com"
    }
}
