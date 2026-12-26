package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.changeNotes
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Syncable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Emptying the trash, and renaming or deleting a tag, over Simperium's own SQLite store. The notes don't fit in one
 * cursor window, and each change is stored at once, so the cursor's later rows are loaded after notes have left it.
 */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotesChangedInBulkTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    // Left open: Simperium's store reads it on a thread of its own a second later.
    private val fixture = NotesBucketFixture(SQLiteDatabase.create(null))
    private val tagsBucket = mock<Bucket<Tag>>()
    private val tagsRepository =
        SimperiumTagsRepository(tagsBucket, fixture.bucket, coroutinesTestRule.testDispatcher)

    @Test
    fun emptyingALargeTrashDeletesEveryTrashedNoteAndNoOther() = runTest {
        addNotes { isDeleted = true }
        fixture.addSyncedNote("kept", "kept")
        fixture.pool.holds = false

        notesRepository().emptyTrash()

        assertEquals(listOf("kept"), storedNotes().map { it.simperiumKey })
    }

    @Test
    fun renamingATagOfManyNotesRenamesItOnEveryNote() = runTest {
        whenever(tagsBucket.getObject(TagUtils.hashTag("job"))).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(TagUtils.hashTag("job"))).thenReturn(mock())
        addNotes { tags = listOf("work", "keep") }
        fixture.pool.holds = false

        assertTrue(tagsRepository.renameTag("job", workTag()))

        assertEveryNoteHasTags(listOf("keep", "job"))
    }

    @Test
    fun deletingATagOfManyNotesRemovesItFromEveryNote() = runTest {
        addNotes { tags = listOf("work", "keep") }
        fixture.pool.holds = false

        tagsRepository.deleteTag(workTag())

        assertEveryNoteHasTags(listOf("keep"))
    }

    @Test
    fun anUnstoredSaveDoesNotHideOtherNotesWithAnotherSpellingOfTheTag() = runTest {
        whenever(tagsBucket.getObject(TagUtils.hashTag("school"))).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(TagUtils.hashTag("school"))).thenReturn(mock())
        // An E and a separate accent, which SQLite's LIKE does not match with the tag's single letter.
        fixture.addSyncedNote("typed", "synced") { tags = listOf("E\u0301cole") }
        fixture.addSyncedNote("other", "synced") { tags = listOf("E\u0301cole") }
        fixture.bucket.get("typed").apply { content = "typed" }.save()

        assertTrue(tagsRepository.renameTag("school", tag("\u00c9cole")))
        fixture.pool.runAll()

        assertEquals(List(2) { listOf("school") }, storedNotes().map { it.tags })
    }

    @Test
    fun aReadStartsAgainWhenAnotherEmptyTrashDeletesTheNotesItIsReading() {
        addNotes { isDeleted = true }
        fixture.addSyncedNote("kept", "kept")
        storedNotes().filter { it.isDeleted }.drop(NOTE_COUNT / 4).forEach { it.delete() }
        var isFirstRow = true

        val isFinished = fixture.bucket.changeNotes(
            Note.allDeleted(fixture.bucket),
            includeUnstored = false,
            isWanted = { note ->
                if (isFirstRow) {
                    isFirstRow = false
                    fixture.pool.runAll()
                    fixture.pool.holds = false
                }
                note.isDeleted
            },
            change = { it.delete() },
        )

        assertTrue(isFinished)
        assertEquals(listOf("kept"), storedNotes().map { it.simperiumKey })
    }

    @Test
    fun aNoteDeletedFromTheTrashIsGoneWithoutReadingEveryNote() = runTest {
        addNotes { isDeleted = true }
        storedNotes().forEach { it.delete() }
        fixture.pool.runNext()
        var ghostReads = 0
        fixture.ghosts.beforeRead = { ghostReads++ }

        assertNull(notesRepository().getNote("note0"))

        assertEquals(1, ghostReads)
    }

    @Test
    fun aNoteWithoutAGhostIsFoundWhileTheTrashIsEmptied() = runTest {
        addTrashAndKeptNote()
        fixture.ghosts.deleteGhost(fixture.bucket, LAST_KEY)
        // The first read looks for the note's own ghost, the second is for the first row.
        emptyTheTrashAtGhostRead(2)

        assertEquals("kept", notesRepository().getNote(LAST_KEY)?.content)
    }

    @Test
    fun aTagIsNotOnNotesWithATagThatOnlyLooksLikeIt() = runTest {
        // SQLite's LIKE takes an underscore for any character.
        fixture.addSyncedNote("other", "other") { tags = listOf("to-do") }

        assertFalse(tagsRepository.isTagOnNotes(tag("to_do")))
        assertTrue(tagsRepository.isTagOnNotes(tag("to-do")))
    }

    @Test
    fun aTagIsOnNotesWhetherOrNotTheyAreStored() = runTest {
        fixture.addSyncedNote("other", "other") { tags = listOf("home") }
        assertFalse(tagsRepository.isTagOnNotes(workTag()))

        fixture.bucket.get("other").apply { tags = listOf("Work") }.save()
        assertTrue(tagsRepository.isTagOnNotes(workTag()))

        fixture.pool.runAll()
        assertTrue(tagsRepository.isTagOnNotes(workTag()))
    }

    @Test
    fun emptyingTheTrashLeavesANoteTooLongToReadAndDeletesTheOthers() = runTest {
        addLongNote("long") { isDeleted = true }
        addLongNote("longKept")
        fixture.addSyncedNote("trashed", "trashed") { isDeleted = true }
        fixture.addSyncedNote("kept", "kept")
        fixture.pool.holds = false

        notesRepository().emptyTrash()

        assertEquals(listOf("kept", "long", "longKept"), storedKeys())
        verify(fixture.channel, never()).queueLocalDeletion(argThat<Syncable> { simperiumKey == "long" })
        // What the menu item shows, and what the trash lists.
        assertEquals(1, notesRepository().trashedNoteCount())
    }

    @Test
    fun emptyingTheTrashLeavesANoteWhoseSyncedCopyIsTooLongToRead() = runTest {
        addLongNote("long") { isDeleted = true }
        fixture.addSyncedNote("synced", "synced") { isDeleted = true }
        fixture.ghosts.tooLong = "synced"
        fixture.addSyncedNote("trashed", "trashed") { isDeleted = true }
        fixture.pool.holds = false

        notesRepository().emptyTrash()

        assertEquals(listOf("long", "synced"), storedKeys())
    }

    @Test
    fun emptyingTheTrashDeletesANoteWithoutASyncedCopyBesideOneTooLongToRead() = runTest {
        addLongNote("long") { isDeleted = true }
        fixture.addSyncedNote("unsynced", "unsynced") { isDeleted = true }
        fixture.ghosts.deleteGhost(fixture.bucket, "unsynced")
        fixture.pool.holds = false

        notesRepository().emptyTrash()

        assertEquals(listOf("long"), storedKeys())
    }

    @Test
    fun pastANoteTooLongToReadOnlyTheNotesOfTheQueryAreRead() = runTest {
        addLongNote("long") { tags = listOf("caf\u00e9") }
        fixture.addSyncedNote("tagged", "tagged") { tags = listOf("Caf\u00e9") }
        repeat(20) { fixture.addSyncedNote("other$it", "other") { tags = listOf("home") } }
        fixture.pool.holds = false
        val read = HashSet<String>()
        fixture.ghosts.onRead = { read.add(it) }

        tagsRepository.deleteTag(tag("caf\u00e9"))

        assertEquals(setOf("long", "tagged"), read)
        assertEquals(emptyList<String>(), fixture.bucket.get("tagged").tags)
    }

    @Test
    fun deletingATagLeavesItOnlyOnANoteTooLongToRead() = runTest {
        addLongNote("long") { tags = listOf("work") }
        fixture.addSyncedNote("short", "short") { tags = listOf("work", "keep") }
        fixture.pool.holds = false

        tagsRepository.deleteTag(workTag())

        assertEquals(listOf("keep"), fixture.bucket.get("short").tags)
        assertEquals(listOf("long", "short"), storedKeys())
    }

    @Test
    fun renamingATagWithAnAccentRenamesItPastANoteTooLongToRead() = runTest {
        whenever(tagsBucket.getObject(TagUtils.hashTag("school"))).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(TagUtils.hashTag("school"))).thenReturn(mock())
        addLongNote("long")
        fixture.addSyncedNote("short", "short") { tags = listOf("E\u0301cole") }
        fixture.pool.holds = false

        assertTrue(tagsRepository.renameTag("school", tag("\u00c9cole")))

        assertEquals(listOf("school"), fixture.bucket.get("short").tags)
    }

    @Test
    fun aTagIsFoundOnANoteBehindOneTooLongToRead() = runTest {
        addLongNote("long") { tags = listOf("work") }
        fixture.addSyncedNote("short", "short") { tags = listOf("work") }

        assertTrue(tagsRepository.isTagOnNotes(workTag()))
    }

    // Android 8.1 throws this when a cursor can't hold a row, and may also just not move to it.
    @Test
    fun emptyingTheTrashGoesOnPastARowAndroid81CannotRead() = runTest {
        for (stopsShort in listOf(false, true)) {
            fixture.addSyncedNote("first$stopsShort", "first") { isDeleted = true }
            fixture.addSyncedNote("second$stopsShort", "second") { isDeleted = true }
            fixture.pool.holds = false
            fixture.searchAsOnAndroid81(stopsShort)

            notesRepository().emptyTrash()

            assertEquals("stops short: $stopsShort", emptyList<String>(), storedKeys())
        }
    }

    private fun addLongNote(key: String, change: Note.() -> Unit = {}) =
        fixture.addSyncedNote(key, "x".repeat(3_000_000), change)

    private fun storedKeys(): List<String> =
        fixture.database!!.rawQuery("SELECT key FROM objects ORDER BY key", null).use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }

    private fun notesRepository() =
        SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)

    private fun addTrashAndKeptNote() {
        addNotes { isDeleted = true }
        fixture.addSyncedNote(LAST_KEY, "kept")
        storedNotes().filter { it.isDeleted }.drop(NOTE_COUNT / 4).forEach { it.delete() }
    }

    private fun emptyTheTrashAtGhostRead(number: Int) {
        var reads = 0
        fixture.ghosts.beforeRead = {
            if (++reads == number) {
                fixture.pool.runAll()
            }
        }
    }

    private fun addNotes(change: Note.() -> Unit) {
        val text = "x".repeat(NOTE_LENGTH)
        repeat(NOTE_COUNT) { fixture.addSyncedNote("note$it", text, change) }
    }

    private fun assertEveryNoteHasTags(tags: List<String>) {
        assertEquals(List(NOTE_COUNT) { tags }, storedNotes().map { it.tags })
    }

    private fun storedNotes(): List<Note> = fixture.bucket.allObjects().use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getObject()) }
    }

    private fun workTag() = tag("work")

    private fun tag(tagName: String) = Tag(TagUtils.hashTag(tagName)).apply {
        setBucket(tagsBucket)
        name = tagName
        setIndex(0)
    }

    companion object {
        private const val NOTE_COUNT = 300
        private const val NOTE_LENGTH = 20_000

        // Rows are read in the order of their keys.
        private const val LAST_KEY = "zzz"
    }
}
