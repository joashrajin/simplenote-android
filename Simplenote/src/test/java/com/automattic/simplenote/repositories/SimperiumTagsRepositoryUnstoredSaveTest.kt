package com.automattic.simplenote.repositories

import android.app.Application
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The repository over Simperium's own notes bucket, while the bucket's pool still holds a save. */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimperiumTagsRepositoryUnstoredSaveTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fixture = NotesBucketFixture()
    private val tagsBucket = mock<Bucket<Tag>>()
    private val repository = SimperiumTagsRepository(tagsBucket, fixture.bucket, coroutinesTestRule.testDispatcher)

    @Test
    fun renamingATagKeepsTheUnstoredText() = runTest {
        whenever(tagsBucket.getObject(TagUtils.hashTag("job"))).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(TagUtils.hashTag("job"))).thenReturn(mock())
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work", "keep") }
        save { content = "typed" }

        assertTrue(repository.renameTag("job", workTag()))
        fixture.pool.runAll()

        assertStored("typed", listOf("keep", "job"))
    }

    @Test
    fun changingTheCaseOfATagKeepsTheUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        save { content = "typed" }

        assertTrue(repository.renameTag("Work", workTag()))
        fixture.pool.runAll()

        assertStored("typed", listOf("Work"))
    }

    @Test
    fun renamingATagLeavesANoteAloneThatNoLongerHasIt() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work", "keep") }
        save { tags = listOf("keep") }

        assertTrue(repository.renameTag("Work", workTag()))
        fixture.pool.runAll()

        assertStored("synced", listOf("keep"))
    }

    @Test
    fun renamingATagKeepsTextThatIsStoredMeanwhile() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work", "keep") }
        save { content = "typed" }
        fixture.store.afterRead = fixture.pool::runAll

        assertTrue(repository.renameTag("Work", workTag()))
        fixture.pool.runAll()

        assertStored("typed", listOf("keep", "Work"))
    }

    @Test
    fun renamingATagRunsInTheBackgroundAndFinishesAfterItsDialogCloses() = runTest {
        val background = StandardTestDispatcher(testScheduler)
        val backgroundRepository = SimperiumTagsRepository(tagsBucket, fixture.bucket, background)
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }

        val dialog = launch(UnconfinedTestDispatcher(testScheduler)) {
            backgroundRepository.renameTag("Work", workTag())
        }
        dialog.cancel()
        assertNull(fixture.bucket.getUnstored(KEY))
        runCurrent()
        fixture.pool.runAll()

        assertStored("synced", listOf("Work"))
    }

    @Test
    fun deletingATagKeepsTheUnstoredText() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work", "keep") }
        save { content = "typed" }

        repository.deleteTag(workTag())
        fixture.pool.runAll()

        assertStored("typed", listOf("keep"))
    }

    @Test
    fun deletingATagKeepsTextThatIsStoredMeanwhile() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work", "keep") }
        save { content = "typed" }
        fixture.store.afterRead = fixture.pool::runAll

        repository.deleteTag(workTag())
        fixture.pool.runAll()

        assertStored("typed", listOf("keep"))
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

    private fun workTag() = Tag(TagUtils.hashTag("work")).apply {
        setBucket(tagsBucket)
        name = "work"
        setIndex(0)
    }

    companion object {
        private const val KEY = "note"
    }
}
