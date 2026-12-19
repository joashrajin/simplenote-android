package com.automattic.simplenote.repositories

import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.SearchQueryBuilder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The repository over Simperium's own bucket, while the bucket's pool still holds a save. */
@ExperimentalCoroutinesApi
class SimperiumNotesRepositoryUnstoredSaveTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fixture = NotesBucketFixture()
    private val repository =
        SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)

    @Test
    fun aNoteReadBeforeItsSaveIsStoredHasTheSavedText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")

        assertEquals("typed", repository.getNote(KEY)?.content)

        fixture.pool.runAll()
        assertEquals("typed", repository.getNote(KEY)?.content)
    }

    @Test
    fun aNewNoteCanBeReadBeforeItsRowExists() = runTest {
        repository.createNote("new", KEY)

        assertEquals("new", repository.getNote(KEY)?.content)
    }

    @Test
    fun changingAnUnstoredNoteThatWasReadDoesNotChangeTheSave() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")

        repository.getNote(KEY)?.content = "never saved"

        assertEquals("typed", repository.getNote(KEY)?.content)
        fixture.pool.runAll()
        assertEquals("typed", fixture.storedContent(KEY))
    }

    @Test
    fun anUnstoredSaveOfADeletedNoteIsNotRead() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")
        repository.permanentlyDelete(KEY)
        fixture.pool.runAll()

        assertNull(repository.getNote(KEY))
    }

    private fun save(content: String) {
        val note: Note = fixture.bucket.get(KEY)
        note.content = content
        note.save()
    }

    companion object {
        private const val KEY = "note"
    }
}
