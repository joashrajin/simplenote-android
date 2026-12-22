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
import com.simperium.client.BucketObjectNameInvalid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    @Test
    fun renamingATagIncludesANoteWhoseTagIsNotStoredYet() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("keep") }
        save { tags = listOf("keep", "work") }

        assertTrue(repository.renameTag("Work", workTag()))
        fixture.pool.runAll()

        assertStored("synced", listOf("keep", "Work"))
    }

    @Test
    fun deletingATagIncludesANoteWhoseTagIsNotStoredYet() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("keep") }
        save { tags = listOf("keep", "work") }

        repository.deleteTag(workTag())
        fixture.pool.runAll()

        assertStored("synced", listOf("keep"))
    }

    @Test
    fun loggingOutDuringARenameBringsNoNoteBack() = runTest {
        whenever(tagsBucket.getObject(TagUtils.hashTag("job"))).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(TagUtils.hashTag("job"))).thenReturn(mock())
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        logOutAfterTheFirstRead()

        repository.renameTag("job", workTag())
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
        verify(tagsBucket, never()).remove(any())
    }

    @Test
    fun loggingOutWhileATagIsDeletedBringsNoNoteBack() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        logOutAfterTheFirstRead()

        repository.deleteTag(workTag())
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
        verify(tagsBucket, never()).remove(any())
    }

    @Test
    fun aNoteDeletedByAnotherDeviceDuringARenameIsNotBroughtBack() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        fixture.addSyncedNote("other", "synced") { tags = listOf("work") }
        var reads = 0
        fixture.store.afterRead = {
            if (++reads == 2) {
                fixture.store.rows.remove(KEY)
                fixture.ghosts.deleteGhost(fixture.bucket, KEY)
            }
        }

        repository.renameTag("Work", workTag())
        fixture.pool.runAll()

        assertEquals(setOf("other"), fixture.store.rows.keys)
        assertEquals(listOf("Work"), fixture.bucket.get("other").tags)
    }

    @Test
    fun renamingATagIncludesANoteWithoutAGhost() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        fixture.ghosts.deleteGhost(fixture.bucket, KEY)

        repository.renameTag("Work", workTag())
        fixture.pool.runAll()

        assertEquals(listOf("Work"), fixture.store.all().run { moveToNext(); getObject().tags })
    }

    @Test
    fun aTagRenamedAgainDuringItsRenameEndsUpWithTheLastNameOnEveryNote() = runTest {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenReturn(mock())
        repeat(NOTE_COUNT) { fixture.addSyncedNote("$KEY$it", "synced") { tags = listOf("work") } }
        val firstIsReading = CountDownLatch(1)
        val firstMayGoOn = CountDownLatch(1)
        var reads = 0
        fixture.store.afterRead = {
            // Halfway through the changes, which each read their note again.
            if (++reads == NOTE_COUNT + NOTE_COUNT / 2) {
                firstIsReading.countDown()
                firstMayGoOn.await(1, TimeUnit.SECONDS)
            }
        }
        val threads = SimperiumTagsRepository(tagsBucket, fixture.bucket, Dispatchers.IO)

        val first = launch(Dispatchers.IO) { threads.renameTag("job", tag("work")) }
        assertTrue(firstIsReading.await(10, TimeUnit.SECONDS))
        val second = launch(Dispatchers.IO) { threads.renameTag("career", tag("job")) }
        second.invokeOnCompletion { firstMayGoOn.countDown() }
        first.join()
        second.join()
        fixture.pool.runAll()

        val storedTags = List(NOTE_COUNT) { fixture.bucket.get("$KEY$it").tags }
        assertEquals(List(NOTE_COUNT) { listOf("career") }, storedTags)
    }

    @Test
    fun aRenamedTagAndItsNewNameAreBeingChangedUntilTheOldTagIsGone() = runTest {
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenReturn(mock())
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        val background = StandardTestDispatcher(testScheduler)
        val repository = SimperiumTagsRepository(tagsBucket, fixture.bucket, background)
        val work = workTag()

        val rename = launch(UnconfinedTestDispatcher(testScheduler)) { repository.renameTag("job", work) }
        assertEquals(setOf("work", "job"), repository.tagsBeingChanged().first())

        runCurrent()
        assertTrue(rename.isCompleted)
        verify(tagsBucket).remove(work)
        assertEquals(setOf("work", "job"), repository.tagsBeingChanged().first())

        reportDeleted(work)
        assertEquals(emptySet<String>(), repository.tagsBeingChanged().first())
    }

    @Test
    fun aDeletedTagIsBeingChangedUntilItIsGone() = runTest {
        val work = workTag()

        repository.deleteTag(work)
        assertEquals(setOf("work"), repository.tagsBeingChanged().first())

        reportDeleted(work)
        assertEquals(emptySet<String>(), repository.tagsBeingChanged().first())
    }

    @Test
    fun aTagThatKeepsItsKeyOrCannotBeRenamedIsNoLongerBeingChanged() = runTest {
        assertTrue(repository.renameTag("Work", workTag()))
        assertEquals(emptySet<String>(), repository.tagsBeingChanged().first())

        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
        whenever(tagsBucket.newObject(any())).thenThrow(BucketObjectNameInvalid("job"))
        assertFalse(repository.renameTag("job", workTag()))
        assertEquals(emptySet<String>(), repository.tagsBeingChanged().first())
    }

    @Test
    fun noTagIsBeingChangedAfterALogout() = runTest {
        repository.deleteTag(workTag())

        val listener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>()
        verify(tagsBucket).addOnNetworkChangeListener(listener.capture())
        listener.firstValue.onNetworkChange(tagsBucket, Bucket.ChangeType.RESET, null)

        assertEquals(emptySet<String>(), repository.tagsBeingChanged().first())
    }

    @Test
    fun aTagChangeThatWaitsForAnotherOneIsDroppedByALogout() = runTest {
        fixture.addSyncedNote(KEY, "synced") { tags = listOf("work") }
        val firstIsReading = CountDownLatch(1)
        val firstMayGoOn = CountDownLatch(1)
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            firstIsReading.countDown()
            firstMayGoOn.await(10, TimeUnit.SECONDS)
        }
        val threads = SimperiumTagsRepository(tagsBucket, fixture.bucket, Dispatchers.IO)
        val first = launch(Dispatchers.IO) { threads.deleteTag(workTag()) }
        assertTrue(firstIsReading.await(10, TimeUnit.SECONDS))

        val home = tag("home")
        // Undispatched until it waits for the first one.
        val second = launch(UnconfinedTestDispatcher(testScheduler)) { threads.deleteTag(home) }
        fixture.bucket.reset()
        firstMayGoOn.countDown()
        first.join()
        second.join()

        verify(tagsBucket, never()).remove(any())
        assertEquals(emptySet<String>(), threads.tagsBeingChanged().first())
    }

    private fun reportDeleted(tag: Tag) {
        val listeners = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>()
        verify(tagsBucket, atLeastOnce()).addOnDeleteObjectListener(listeners.capture())
        listeners.allValues.forEach { it.onDeleteObject(tagsBucket, tag) }
    }

    private fun logOutAfterTheFirstRead() {
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            fixture.bucket.reset()
        }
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

    private fun workTag() = tag("work")

    private fun tag(tagName: String) = Tag(TagUtils.hashTag(tagName)).apply {
        setBucket(tagsBucket)
        name = tagName
        setIndex(0)
    }

    companion object {
        private const val KEY = "note"
        private const val NOTE_COUNT = 10
    }
}
