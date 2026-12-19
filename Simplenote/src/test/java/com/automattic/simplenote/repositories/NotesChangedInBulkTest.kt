package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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

    private val database = SQLiteDatabase.create(null)
    private val fixture = NotesBucketFixture(database)
    private val tagsBucket = mock<Bucket<Tag>>()
    private val tagsRepository =
        SimperiumTagsRepository(tagsBucket, fixture.bucket, coroutinesTestRule.testDispatcher)

    @After
    fun tearDown() = database.close()

    @Test
    fun emptyingALargeTrashDeletesEveryTrashedNoteAndNoOther() = runTest {
        val repository =
            SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), coroutinesTestRule.testDispatcher)
        addNotes { isDeleted = true }
        fixture.addSyncedNote("kept", "kept")
        fixture.pool.holds = false

        repository.emptyTrash()

        assertEquals(listOf("kept"), storedNotes().map { it.simperiumKey })
    }

    @Test
    fun renamingATagOfManyNotesRenamesItOnEveryNote() {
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

    private fun workTag() = Tag(TagUtils.hashTag("work")).apply {
        setBucket(tagsBucket)
        name = "work"
        setIndex(0)
    }

    companion object {
        private const val NOTE_COUNT = 300
        private const val NOTE_LENGTH = 20_000
    }
}
