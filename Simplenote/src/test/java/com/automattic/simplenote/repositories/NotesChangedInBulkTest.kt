package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.anyNote
import com.automattic.simplenote.models.changeNotes
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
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
import org.mockito.kotlin.mock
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
    fun anyNoteStopsAtTheFirstMatchingRow() = runTest {
        addNotes { tags = listOf("work") }
        var ghostReads = 0
        fixture.ghosts.beforeRead = { ghostReads++ }

        assertTrue(tagsRepository.isTagOnNotes(workTag()))

        assertEquals(1, ghostReads)
    }

    @Test
    fun changeNotesPerformsOneDeserializationPerUncontestedNote() = runTest {
        addNotes { isDeleted = true }
        var ghostReads = 0
        fixture.ghosts.beforeRead = { ghostReads++ }

        notesRepository().emptyTrash()

        assertEquals(NOTE_COUNT, ghostReads)
    }

    @Test
    fun changeNotesReReadsAndRechecksIsStillWantedOnConcurrentLocalSave() {
        fixture.addSyncedNote("note0", "a") { tags = listOf("work") }
        fixture.addSyncedNote("note1", "b") { tags = listOf("work") }
        val changedKeys = ArrayList<String>()

        val isFinished = fixture.bucket.changeNotes(
            Note.all(fixture.bucket),
            includeUnstored = true,
            isWanted = { "work" in it.tags },
            change = { note ->
                changedKeys.add(note.simperiumKey)
                if (note.simperiumKey == "note0") {
                    // Concurrent local edit removes the tag from note1 before changeNotes reaches it.
                    fixture.bucket.get("note1").apply { tags = emptyList() }.save()
                }
                note.removeTag("work")
            },
        )

        assertTrue(isFinished)
        assertEquals(listOf("note0"), changedKeys)
    }

    @Test
    fun changeNotesReReadsOnConcurrentRemoteModifyAndSkipsRemoteRemove() {
        fixture.addSyncedNote("note0", "a") { tags = listOf("work") }
        fixture.addSyncedNote("note1", "b") { tags = listOf("work") }
        fixture.addSyncedNote("note2", "c") { tags = listOf("work") }
        val changedKeys = ArrayList<String>()

        val isFinished = fixture.bucket.changeNotes(
            Note.all(fixture.bucket),
            includeUnstored = true,
            isWanted = { "work" in it.tags },
            change = { note ->
                changedKeys.add(note.simperiumKey)
                if (note.simperiumKey == "note0") {
                    // Simulate remote modification removing the tag on note1 and remote deletion of note2.
                    fixture.addSyncedNote("note1", "b") { tags = emptyList() }
                    fixture.bucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.MODIFY, "note1")
                    fixture.ghosts.deleteGhost(fixture.bucket, "note2")
                    fixture.bucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.REMOVE, "note2")
                }
                note.removeTag("work")
            },
        )

        assertTrue(isFinished)
        assertEquals(listOf("note0"), changedKeys)
    }

    @Test
    fun benchmarkAnyNoteAndChangeNotesReduceDeserializationsAndRuntime() {
        addNotes { tags = listOf("work") }
        val tag = workTag()

        // Compare full-scan baseline vs short-circuiting anyNote
        var baselineAnyReads = 0
        fixture.ghosts.beforeRead = { baselineAnyReads++ }
        val baselineAnyStart = System.nanoTime()
        val baselineAnyMatch = tag.findNotes(fixture.bucket, tag.name).execute().use { cursor ->
            val matched = LinkedHashMap<String, Note>()
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                if (TagUtils.findTagsMatch(note.tags, tag.name).isNotEmpty()) {
                    matched[note.simperiumKey] = note
                }
            }
            matched.isNotEmpty()
        }
        val baselineAnyNs = System.nanoTime() - baselineAnyStart

        var fastAnyReads = 0
        fixture.ghosts.beforeRead = { fastAnyReads++ }
        val fastAnyStart = System.nanoTime()
        val fastAnyMatch = fixture.bucket.anyNote(tag.findNotes(fixture.bucket, tag.name)) {
            TagUtils.findTagsMatch(it.tags, tag.name).isNotEmpty()
        }
        val fastAnyNs = System.nanoTime() - fastAnyStart

        assertTrue(baselineAnyMatch)
        assertTrue(fastAnyMatch)
        assertEquals(NOTE_COUNT, baselineAnyReads)
        assertEquals(1, fastAnyReads)
        assertTrue(
            "Short-circuiting anyNote ($fastAnyNs ns) should be faster than full scan ($baselineAnyNs ns)",
            fastAnyNs < baselineAnyNs,
        )

        // Compare double-read baseline (scan + getNewest per note) vs mutation-tracked changeNotes
        var baselineChangeReads = 0
        fixture.ghosts.beforeRead = { baselineChangeReads++ }
        val baselineChangeStart = System.nanoTime()
        val scanned = tag.findNotes(fixture.bucket, tag.name).execute().use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val note = cursor.getObject()
                    if (TagUtils.findTagsMatch(note.tags, tag.name).isNotEmpty()) {
                        add(note)
                    }
                }
            }
        }
        var baselineProcessed = 0
        for (note in scanned) {
            val newest = fixture.bucket.getNewest(note.simperiumKey)
            if (TagUtils.findTagsMatch(newest.tags, tag.name).isNotEmpty()) {
                baselineProcessed++
            }
        }
        val baselineChangeNs = System.nanoTime() - baselineChangeStart

        var fastChangeReads = 0
        fixture.ghosts.beforeRead = { fastChangeReads++ }
        var fastProcessed = 0
        val fastChangeStart = System.nanoTime()
        val isFinished = fixture.bucket.changeNotes(
            tag.findNotes(fixture.bucket, tag.name),
            includeUnstored = true,
            isWanted = { TagUtils.findTagsMatch(it.tags, tag.name).isNotEmpty() },
            change = { fastProcessed++ },
        )
        val fastChangeNs = System.nanoTime() - fastChangeStart

        assertTrue(isFinished)
        assertEquals(NOTE_COUNT, baselineProcessed)
        assertEquals(NOTE_COUNT, fastProcessed)
        assertEquals(NOTE_COUNT * 2, baselineChangeReads)
        assertEquals(NOTE_COUNT, fastChangeReads)
        assertTrue(
            "Mutation-tracked changeNotes ($fastChangeNs ns) should be faster than double-read ($baselineChangeNs ns)",
            fastChangeNs < baselineChangeNs,
        )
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
