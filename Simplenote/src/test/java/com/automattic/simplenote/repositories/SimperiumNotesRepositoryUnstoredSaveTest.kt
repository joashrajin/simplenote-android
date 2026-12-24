package com.automattic.simplenote.repositories

import android.app.Application
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** The repository over Simperium's own bucket, while the bucket's pool still holds a save. */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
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
        fixture.addSyncedNote(KEY, "synced") { isDeleted = true }
        save("typed")
        repository.permanentlyDelete(KEY)

        // The bucket still has the row until it removes it.
        assertEquals("synced", repository.getNote(KEY)?.content)
        fixture.pool.runAll()

        assertNull(repository.getNote(KEY))
    }

    @Test
    fun pinningANoteKeepsItsUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")

        val returned = repository.setPinned(listOf(KEY), true).single()
        fixture.pool.runAll()

        assertEquals("typed", returned.content)
        assertStored("typed") { it.isPinned }
    }

    @Test
    fun publishingANoteKeepsItsUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")

        assertEquals("typed", repository.setPublished(KEY, true)?.content)
        fixture.pool.runAll()

        assertStored("typed") { Note.PUBLISHED_TAG in it.getSystemTags().toString() }
    }

    @Test
    fun switchingToPreviewKeepsTheUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced") { isMarkdownEnabled = true }
        save("typed")

        assertEquals("typed", repository.setPreviewEnabled(KEY, true)?.content)
        fixture.pool.runAll()

        assertStored("typed") { it.isPreviewEnabled }
    }

    @Test
    fun trashingANoteKeepsItsUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")

        repository.setTrashed(listOf(KEY), true)
        fixture.pool.runAll()

        assertStored("typed") { it.isDeleted }
    }

    @Test
    fun undoingATrashBeforeItIsStoredRestoresTheNote() = runTest {
        fixture.addSyncedNote(KEY, "synced")

        repository.setTrashed(listOf(KEY), true)
        repository.setTrashed(listOf(KEY), false)
        fixture.pool.runAll()

        assertStored("synced") { !it.isDeleted }
    }

    @Test
    fun aNewNoteCanBeDeletedBeforeItsRowExists() = runTest {
        repository.createNote("new", KEY)
        repository.setTrashed(listOf(KEY), true)

        repository.permanentlyDelete(KEY)
        fixture.pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aNoteWhoseTrashingIsNotStoredYetIsDeleted() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        repository.setTrashed(listOf(KEY), true)

        repository.permanentlyDelete(KEY)
        fixture.pool.runAll()

        assertNull(fixture.storedContent(KEY))
        verify(fixture.channel).queueLocalDeletion(any())
    }

    @Test
    fun aNoteWhoseRestoreIsNotStoredYetIsKept() = runTest {
        fixture.addSyncedNote(KEY, "synced") { isDeleted = true }
        repository.setTrashed(listOf(KEY), false)

        repository.permanentlyDelete(KEY)
        fixture.pool.runAll()

        assertStored("synced") { !it.isDeleted }
        verify(fixture.channel, never()).queueLocalDeletion(any())
    }

    @Test
    fun emptyingTheTrashKeepsANoteWhoseRestoreIsNotStoredYet() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        repository.setTrashed(listOf(KEY), true)
        fixture.pool.runAll()

        repository.setTrashed(listOf(KEY), false)
        repository.emptyTrash()
        fixture.pool.runAll()

        assertStored("synced") { !it.isDeleted }
    }

    @Test
    fun emptyingTheTrashKeepsANoteWhoseRestoreIsStoredMeanwhile() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        repository.setTrashed(listOf(KEY), true)
        fixture.pool.runAll()

        repository.setTrashed(listOf(KEY), false)
        fixture.store.afterRead = fixture.pool::runAll
        repository.emptyTrash()
        fixture.pool.runAll()

        assertStored("synced") { !it.isDeleted }
    }

    @Test
    fun emptyingTheTrashKeepsANoteThatIsTrashedMeanwhile() = runTest {
        fixture.addSyncedNote("trashed", "trashed") { isDeleted = true }
        fixture.addSyncedNote(KEY, "synced")
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            // Dates have whole seconds.
            Thread.sleep(1_100)
            fixture.addSyncedNote(KEY, "synced") {
                isDeleted = true
                modificationDate = Calendar.getInstance()
            }
        }

        repository.emptyTrash()
        fixture.pool.runAll()

        assertEquals(setOf(KEY), fixture.store.rows.keys)
    }

    @Test
    fun emptyingTheTrashDeletesANoteWhoseTagIsRemovedMeanwhile() = runTest {
        fixture.addSyncedNote(KEY, "synced") {
            isDeleted = true
            tags = listOf("work")
            modificationDate = Calendar.getInstance().apply { add(Calendar.HOUR, -1) }
        }
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            // Dates have whole seconds.
            Thread.sleep(1_100)
            fixture.bucket.get(KEY).removeTag("work")
        }

        repository.emptyTrash()
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
    }

    @Test
    fun emptyingTheTrashDeletesANoteThatAnotherDeviceDatesMeanwhile() = runTest {
        fixture.addSyncedNote(KEY, "synced") {
            isDeleted = true
            modificationDate = Calendar.getInstance().apply { add(Calendar.HOUR, -1) }
        }
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            // Dates have whole seconds.
            Thread.sleep(1_100)
            fixture.addSyncedNote(KEY, "synced") {
                isDeleted = true
                modificationDate = Calendar.getInstance()
            }
        }

        repository.emptyTrash()
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
    }

    @Test
    fun aDeletedNoteThatAnIndexDownloadStoredAgainCanBeRead() = runTest {
        fixture.addSyncedNote(KEY, "synced") { isDeleted = true }
        val row = fixture.store.rows.getValue(KEY)
        repository.permanentlyDelete(KEY)
        fixture.pool.runAll()
        assertNull(repository.getNote(KEY))

        // The server confirming the delete then removes only the ghost.
        fixture.store.rows[KEY] = row
        fixture.ghosts.deleteGhost(fixture.bucket, KEY)
        fixture.bucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)

        assertEquals("synced", repository.getNote(KEY)?.content)
    }

    @Test
    fun emptyingTheTrashDeletesANoteDatedByAFastClock() = runTest {
        fixture.addSyncedNote(KEY, "synced") {
            isDeleted = true
            modificationDate = Calendar.getInstance().apply { add(Calendar.HOUR, 1) }
        }

        repository.emptyTrash()
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
    }

    @Test
    fun anUnstoredSaveIsAnUnsyncedNote() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        assertFalse(repository.hasUnsyncedNotes())

        save("typed")

        assertTrue(repository.hasUnsyncedNotes())
    }

    @Test
    fun anExportHasTheUnstoredSaves() = runTest {
        fixture.addSyncedNote("other", "other")
        fixture.addSyncedNote(KEY, "synced")
        fixture.addSyncedNote("deleted", "deleted") { isDeleted = true }
        save("typed")
        repository.createNote("new", "new")
        repository.permanentlyDelete("deleted")

        val exported = repository.allNotesForExport()

        assertEquals(listOf("other", "typed", "new"), exported.map { it.content })
        assertEquals(listOf(false, true, true), exported.map { it.isModified })
    }

    @Test
    fun aSaveWithNothingToSyncIsNotReportedAsAChange() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        val changes = ArrayList<NoteChange>()
        val collection = launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.noteChanges().collect { changes.add(it) }
        }

        save("synced")
        fixture.pool.runAll()
        runCurrent()
        assertEquals(emptyList<NoteChange>(), changes)

        save("typed")
        fixture.pool.runAll()
        runCurrent()
        assertEquals(listOf(NoteChange.Saved(KEY)), changes)
        collection.cancel()
    }

    private fun assertStored(content: String, hasFlag: (Note) -> Boolean) {
        val stored: Note = fixture.bucket.get(KEY)
        assertEquals(content, stored.content)
        assertTrue(hasFlag(stored))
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
