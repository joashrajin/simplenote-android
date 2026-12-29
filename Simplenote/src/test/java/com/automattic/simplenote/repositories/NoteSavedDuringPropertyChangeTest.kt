package com.automattic.simplenote.repositories

import android.app.Application
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.SearchQueryBuilder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A save that lands between a property change's read of the note and its store of it must not be undone. */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteSavedDuringPropertyChangeTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fixture = NotesBucketFixture()
    private val repository =
        SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)

    @Test
    fun pinningKeepsTextSavedAfterItsRead() = runTest {
        assertKeepsTypedText(Note.SYSTEM_TAGS_PROPERTY, "pinned") { repository.setPinned(listOf(KEY), true) }
    }

    @Test
    fun trashingKeepsTextSavedAfterItsRead() = runTest {
        assertKeepsTypedText(Note.DELETED_PROPERTY, "true") { repository.setTrashed(listOf(KEY), true) }
    }

    @Test
    fun publishingKeepsTextSavedAfterItsRead() = runTest {
        assertKeepsTypedText(Note.SYSTEM_TAGS_PROPERTY, "published") { repository.setPublished(KEY, true) }
    }

    @Test
    fun pinningKeepsTextStoredAfterItsRead() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        afterReadOf(KEY) {
            save(KEY, "typed")
            fixture.pool.runAll()
        }

        repository.setPinned(listOf(KEY), true)
        fixture.pool.runAll()

        assertEquals("typed", fixture.storedContent(KEY))
        assertHas(KEY, Note.SYSTEM_TAGS_PROPERTY, "pinned")
    }

    // A save that puts the synced text back has nothing to sync, and is a save all the same.
    @Test
    fun pinningDoesNotBringBackTextUndoneAfterItsRead() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        save(KEY, "typed")
        fixture.pool.runAll()
        afterReadOf(KEY) { save(KEY, "synced") }

        repository.setPinned(listOf(KEY), true)
        fixture.pool.runAll()

        assertEquals("synced", fixture.storedContent(KEY))
        assertHas(KEY, Note.SYSTEM_TAGS_PROPERTY, "pinned")
    }

    @Test
    fun pinningSeveralNotesKeepsTextSavedToOneOfThem() = runTest {
        val keys = listOf("first", KEY, "last")
        keys.forEach { fixture.addSyncedNote(it, "synced") }
        afterReadOf(KEY) { save(KEY, "typed") }

        repository.setPinned(keys, true)
        fixture.pool.runAll()

        assertEquals("typed", fixture.storedContent(KEY))
        keys.forEach { assertHas(it, Note.SYSTEM_TAGS_PROPERTY, "pinned") }
    }

    @Test
    fun pinningIsNotHeldUpBySavesOfOtherNotes() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        fixture.addSyncedNote("other", "synced")
        var reads = 0
        var isSaving = false
        fixture.store.afterRead = {
            // The pin's reads. Stops after a while, so that a pin that waits for the saves to end fails.
            if (!isSaving && ++reads < 20) {
                isSaving = true
                thread { save("other", "typed $reads") }.join()
                isSaving = false
            }
        }

        repository.setPinned(listOf(KEY), true)
        fixture.pool.runAll()

        assertHas(KEY, Note.SYSTEM_TAGS_PROPERTY, "pinned")
        assertEquals("reads of the note", 1, reads)
    }

    // The queue has a save before Note.save returns.
    @Test
    fun pinningKeepsATagThatIsStillBeingSaved() = runTest {
        fixture.addSyncedNote(KEY, "synced")
        val isInTheQueue = CountDownLatch(1)
        val pinIsDone = CountDownLatch(1)
        var tagging: Thread? = null
        afterReadOf(KEY) {
            fixture.pool.beforeHold = {
                fixture.pool.beforeHold = {}
                isInTheQueue.countDown()
                // Time for the pin to save, unless it has to wait for this save.
                pinIsDone.await(500, TimeUnit.MILLISECONDS)
            }
            tagging = thread { fixture.bucket.get(KEY).addTag("work") }
            assertTrue(isInTheQueue.await(5, TimeUnit.SECONDS))
        }

        repository.setPinned(listOf(KEY), true)
        pinIsDone.countDown()
        tagging!!.join()
        fixture.pool.runAll()

        assertHas(KEY, Note.TAGS_PROPERTY, "work")
        assertHas(KEY, Note.SYSTEM_TAGS_PROPERTY, "pinned")
    }

    private suspend fun assertKeepsTypedText(property: String, value: String, change: suspend () -> Unit) {
        fixture.addSyncedNote(KEY, "synced")
        afterReadOf(KEY) { save(KEY, "typed") }

        change()
        fixture.pool.runAll()

        assertEquals("typed", fixture.storedContent(KEY))
        assertHas(KEY, property, value)
    }

    /** Runs [action] once, after [key]'s row is next read. */
    private fun afterReadOf(key: String, action: () -> Unit) {
        var isArmed = true
        var reads = 0
        fixture.store.afterRead = {
            reads++
            if (isArmed && reads == readsBefore(key) + 1) {
                isArmed = false
                action()
            }
        }
    }

    // Several notes are read in the order of their keys, one read each.
    private fun readsBefore(key: String) = if (fixture.store.rows.keys.first() == key) 0 else 1

    /** As the editor saves what was typed. */
    private fun save(key: String, content: String) {
        val note = fixture.bucket.get(key)
        note.content = content
        note.save()
    }

    private fun assertHas(key: String, property: String, value: String) {
        val stored = JSONObject(fixture.store.rows.getValue(key)).get(property).toString()
        assertTrue("$property of $key is $stored", value in stored)
    }

    private companion object {
        const val KEY = "open-note"
    }
}
