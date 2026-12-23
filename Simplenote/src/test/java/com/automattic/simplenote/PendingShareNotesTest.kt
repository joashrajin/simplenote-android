package com.automattic.simplenote

import android.app.Application
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.PendingShareStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Saving the shares that waited for a login, over the app's own repository and Simperium's own bucket, with the app
 * killed at each point between the waiting share and the stored note. A kill leaves only what is on disk: the waiting
 * shares and the bucket's rows.
 */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PendingShareNotesTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var directory: File
    private lateinit var app: NotesBucketFixture
    private val created = mutableListOf<String>()
    private var now = 0L

    @Before
    fun setUp() {
        directory = File(tempFolder.root, "shares")
        app = NotesBucketFixture()
    }

    @Test
    fun aShareWaitsUntilTheBucketHasStoredItsNote() = runTest(coroutinesTestRule.testDispatcher) {
        shares().add("Shared")
        val key = shares().all().single().noteKey

        savePendingShares()

        assertEquals(listOf("Shared"), created)
        assertTrue(app.store.rows.isEmpty())
        assertEquals(listOf("Shared"), shares().all().map { it.text })

        app.pool.runAll()
        waitForStoredNotes()

        assertEquals("Shared", app.storedContent(key))
        assertTrue(shares().all().isEmpty())
    }

    @Test
    fun killedBeforeTheNoteWasCreatedTheShareIsSavedOnce() = runTest(coroutinesTestRule.testDispatcher) {
        shares().add("Shared")

        killApp()
        savePendingShares()
        storeNotes()

        assertEquals(listOf("Shared"), storedNotes())
        assertTrue(shares().all().isEmpty())
    }

    @Test
    fun killedBeforeTheNoteWasStoredTheShareIsSavedOnce() = runTest(coroutinesTestRule.testDispatcher) {
        shares().add("Shared")
        savePendingShares()

        killApp()
        assertEquals(emptyList<String>(), storedNotes())
        savePendingShares()
        storeNotes()

        assertEquals(listOf("Shared"), storedNotes())
        assertTrue(shares().all().isEmpty())
    }

    @Test
    fun killedBeforeTheShareWasRemovedTheNoteIsNotSavedAgain() = runTest(coroutinesTestRule.testDispatcher) {
        shares().add("Shared")
        // The app got as far as storing the note, which was then edited on another device.
        repository().createNote("Shared, then edited", shares().all().single().noteKey)
        app.pool.runAll()

        killApp()
        savePendingShares()
        storeNotes()

        assertEquals(listOf("Shared, then edited"), storedNotes())
        assertTrue(created.isEmpty())
        assertTrue(shares().all().isEmpty())
    }

    @Test
    fun severalSharesAreSavedOldestFirstAndEachOnce() = runTest(coroutinesTestRule.testDispatcher) {
        listOf("First", "Second", "Third").forEach { text ->
            now++
            shares().add(text)
        }

        // The note list can resume again before the first pass is done.
        savePendingShares()
        savePendingShares()
        storeNotes()

        assertEquals(listOf("First", "Second", "Third"), created)
        assertEquals(listOf("First", "Second", "Third"), storedNotes())
        assertTrue(shares().all().isEmpty())
    }

    // As after a restart: nothing of the store is kept in memory.
    private fun shares() = PendingShareStore(directory, clock = { now }, ioDispatcher = coroutinesTestRule.testDispatcher)

    private fun killApp() {
        val killed = app
        app = NotesBucketFixture()
        app.store.rows.putAll(killed.store.rows)
    }

    private fun repository() =
        SimperiumNotesRepository(app.bucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)

    private fun TestScope.savePendingShares() {
        NotesActivityStreams(repository(), backgroundScope).createNotesFromPendingShares(shares()) { notes, _ ->
            created += notes.map(Note::content)
        }
        runCurrent()
    }

    private fun TestScope.storeNotes() {
        app.pool.runAll()
        waitForStoredNotes()
    }

    private fun TestScope.waitForStoredNotes() {
        advanceTimeBy(10_000)
        runCurrent()
    }

    private fun storedNotes(): List<String?> = app.store.rows.keys.map(app::storedContent)
}
