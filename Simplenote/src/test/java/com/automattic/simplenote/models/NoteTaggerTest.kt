package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class NoteTaggerTest {
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var noteTagger: NoteTagger
    private val scheduledRefreshes = mutableListOf<ScheduledRefresh>()

    @Before
    fun setUp() {
        notesBucket = mock()
        tagsBucket = mock()
        val refreshExecutor: ScheduledExecutorService = mock()
        whenever(refreshExecutor.schedule(any<Runnable>(), any(), any())).doAnswer { invocation ->
            val refresh = ScheduledRefresh(
                task = invocation.getArgument(0),
                delay = invocation.getArgument(1),
                unit = invocation.getArgument(2)
            )
            scheduledRefreshes.add(refresh)
            refresh.future
        }
        noteTagger = NoteTagger(tagsBucket, refreshExecutor)
    }

    @Test
    fun remoteTagAdditionRefreshesTagObservers() {
        val note = Note(NOTE_KEY)
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)

        assertNull(note.getProperty(Note.TAGS_PROPERTY))
        replaceTags(note, "alpha")
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyTagObserversRefreshed()
    }

    @Test
    fun sameSizeTagReplacementRefreshesTagObservers() {
        val note = noteWithTags("alpha")

        applyRemoteModification(note, "beta")

        verifyTagObserversRefreshed()
        clearInvocations(notesBucket, tagsBucket)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        runScheduledRefreshes()
        verifyNoInteractions(notesBucket, tagsBucket)
    }

    @Test
    fun remoteTagRemovalRefreshesTagObservers() {
        val note = noteWithTags("alpha", "beta")

        applyRemoteModification(note, "alpha")

        verifyTagObserversRefreshed()
    }

    @Test
    fun remoteTaggedInsertRefreshesTagObservers() {
        val note = noteWithTags("alpha")
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INSERT, NOTE_KEY)

        verifyTagObserversRefreshed()
    }

    @Test
    fun tagOrderAndDuplicatesDoNotRefreshTagObservers() {
        val note = noteWithTags("alpha", "", "beta", "alpha")

        applyRemoteModification(note, "beta", "alpha")

        verifyNoRefresh()
    }

    @Test
    fun contentOnlyChangeDoesNotRefreshTagObservers() {
        val note = noteWithTags("alpha")
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        note.content = "Updated content"

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyNoRefresh()
    }

    @Test
    fun missingTagPropertyIsNotMutatedOrRefreshed() {
        val note = Note(NOTE_KEY)
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onBeforeUpdateObject(notesBucket, note)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        assertNull(note.getProperty(Note.TAGS_PROPERTY))
        verifyNoRefresh()
    }

    @Test
    fun untaggedInsertDoesNotRefreshTagObservers() {
        val note = noteWithTags()
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INSERT, NOTE_KEY)

        verifyNoRefresh()
    }

    @Test
    fun malformedEmptyTagPropertyCanTransitionToTagged() {
        val note = Note(NOTE_KEY)
        note.setProperty(Note.TAGS_PROPERTY, "")
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "alpha")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyTagObserversRefreshed()
    }

    @Test
    fun remoteNoteRemovalRefreshesTagObservers() {
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.REMOVE, NOTE_KEY)

        verifyTagObserversRefreshed()
    }

    @Test
    fun removalDiscardsPendingSnapshot() {
        val note = noteWithTags("alpha")
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.REMOVE, NOTE_KEY)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        runScheduledRefreshes()

        verify(notesBucket, never()).getObject(any())
        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    @Test
    fun keylessResetDiscardsPendingSnapshots() {
        val note = noteWithTags("alpha")
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.RESET, null)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyNoInteractions(notesBucket)
        verifyNoRefresh()
    }

    @Test
    fun keylessIndexPreservesPendingSnapshot() {
        val note = noteWithTags("alpha")
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INDEX, null)
        verifyNoInteractions(notesBucket)
        verifyNoRefresh()

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        verifyTagObserversRefreshed()
    }

    @Test
    fun interleavedUpdatesKeepSeparateSnapshots() {
        val firstNote = noteWithKeyAndTags("first-key", "alpha")
        val secondNote = noteWithKeyAndTags("second-key", "beta")
        whenever(notesBucket.getObject("first-key")).thenReturn(firstNote)
        whenever(notesBucket.getObject("second-key")).thenReturn(secondNote)
        noteTagger.onBeforeUpdateObject(notesBucket, firstNote)
        noteTagger.onBeforeUpdateObject(notesBucket, secondNote)
        replaceTags(firstNote, "gamma")
        replaceTags(secondNote, "delta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "second-key")
        runScheduledRefreshes()
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "first-key")
        runScheduledRefreshes()

        verify(tagsBucket, times(2)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    @Test
    fun missingPostStoreNoteDoesNotLeavePendingSnapshot() {
        val note = noteWithTags("alpha")
        whenever(notesBucket.getObject(NOTE_KEY)).thenThrow(BucketObjectMissingException())
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        clearInvocations(notesBucket)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verify(notesBucket, never()).getObject(any())
        verifyNoRefresh()
    }

    @Test
    fun burstOfRemoteTagChangesRefreshesTagObserversOnce() {
        val notes = (1..5).map { noteWithKeyAndTags("key-$it", "alpha") }
        notes.forEach { note ->
            whenever(notesBucket.getObject(note.simperiumKey)).thenReturn(note)
            noteTagger.onBeforeUpdateObject(notesBucket, note)
            replaceTags(note, "beta")
        }

        notes.forEach { note ->
            noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, note.simperiumKey)
        }

        verifyNoInteractions(tagsBucket)
        assertEquals(5, scheduledRefreshes.size)
        assertEquals(4, scheduledRefreshes.count { it.cancelled })
        scheduledRefreshes.forEach {
            assertEquals(NoteTagger.TAG_REFRESH_DELAY_MS, it.unit.toMillis(it.delay))
        }
        runScheduledRefreshes()
        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    @Test
    fun defaultRefreshExecutorRefreshesTagObservers() {
        val tagger = NoteTagger(tagsBucket)

        tagger.onNetworkChange(notesBucket, Bucket.ChangeType.REMOVE, NOTE_KEY)

        verify(tagsBucket, timeout(5_000)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    private fun applyRemoteModification(note: Note, vararg updatedTags: String) {
        whenever(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, *updatedTags)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
    }

    private fun replaceTags(note: Note, vararg tags: String) {
        val properties = JSONObject(note.properties.toString())
        properties.put(Note.TAGS_PROPERTY, JSONArray(tags.toList()))
        note.setProperties(properties)
    }

    private fun noteWithTags(vararg tags: String): Note = noteWithKeyAndTags(NOTE_KEY, *tags)

    private fun noteWithKeyAndTags(key: String, vararg tags: String): Note {
        val note = Note(key)
        note.setTags(tags.toList())
        return note
    }

    private fun runScheduledRefreshes() {
        val due = scheduledRefreshes.filter { !it.cancelled && !it.ran }
        due.forEach {
            it.ran = true
            it.task.run()
        }
    }

    private fun verifyTagObserversRefreshed() {
        runScheduledRefreshes()
        verify(tagsBucket).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    private fun verifyNoRefresh() {
        runScheduledRefreshes()
        verify(tagsBucket, never()).notifyOnNetworkChangeListeners(anyOrNull())
    }

    private class ScheduledRefresh(val task: Runnable, val delay: Long, val unit: TimeUnit) {
        var cancelled = false
        var ran = false
        val future: ScheduledFuture<*> = mock<ScheduledFuture<Any>>().also { future ->
            whenever(future.cancel(any())).doAnswer {
                cancelled = true
                true
            }
        }
    }

    private companion object {
        const val NOTE_KEY = "note-key"
    }
}
