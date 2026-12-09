package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class NoteTaggerTest {
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var noteTagger: NoteTagger

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        notesBucket = mock(Bucket::class.java) as Bucket<Note>
        tagsBucket = mock(Bucket::class.java) as Bucket<Tag>
        noteTagger = NoteTagger(tagsBucket)
    }

    @Test
    fun remoteTagAdditionRefreshesTagObservers() {
        val note = Note(NOTE_KEY)
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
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
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INSERT, NOTE_KEY)

        verifyTagObserversRefreshed()
    }

    @Test
    fun tagOrderAndDuplicatesDoNotRefreshTagObservers() {
        val note = noteWithTags("alpha", "", "beta", "alpha")

        applyRemoteModification(note, "beta", "alpha")

        verifyNoInteractions(tagsBucket)
    }

    @Test
    fun contentOnlyChangeDoesNotRefreshTagObservers() {
        val note = noteWithTags("alpha")
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        note.content = "Updated content"

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyNoInteractions(tagsBucket)
    }

    @Test
    fun missingTagPropertyIsNotMutatedOrRefreshed() {
        val note = Note(NOTE_KEY)
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onBeforeUpdateObject(notesBucket, note)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        assertNull(note.getProperty(Note.TAGS_PROPERTY))
        verifyNoInteractions(tagsBucket)
    }

    @Test
    fun untaggedInsertDoesNotRefreshTagObservers() {
        val note = noteWithTags()
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INSERT, NOTE_KEY)

        verifyNoInteractions(tagsBucket)
    }

    @Test
    fun malformedEmptyTagPropertyCanTransitionToTagged() {
        val note = Note(NOTE_KEY)
        note.setProperty(Note.TAGS_PROPERTY, "")
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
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

        verify(notesBucket, never()).getObject(anyString())
        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    @Test
    fun keylessResetDiscardsPendingSnapshots() {
        val note = noteWithTags("alpha")
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.RESET, null)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verifyNoInteractions(notesBucket, tagsBucket)
    }

    @Test
    fun keylessIndexPreservesPendingSnapshot() {
        val note = noteWithTags("alpha")
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.INDEX, null)
        verifyNoInteractions(notesBucket, tagsBucket)

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        verifyTagObserversRefreshed()
    }

    @Test
    fun interleavedUpdatesKeepSeparateSnapshots() {
        val firstNote = noteWithKeyAndTags("first-key", "alpha")
        val secondNote = noteWithKeyAndTags("second-key", "beta")
        `when`(notesBucket.getObject("first-key")).thenReturn(firstNote)
        `when`(notesBucket.getObject("second-key")).thenReturn(secondNote)
        noteTagger.onBeforeUpdateObject(notesBucket, firstNote)
        noteTagger.onBeforeUpdateObject(notesBucket, secondNote)
        replaceTags(firstNote, "gamma")
        replaceTags(secondNote, "delta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "second-key")
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, "first-key")

        verify(tagsBucket, times(2)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    @Test
    fun missingPostStoreNoteDoesNotLeavePendingSnapshot() {
        val note = noteWithTags("alpha")
        `when`(notesBucket.getObject(NOTE_KEY)).thenThrow(BucketObjectMissingException())
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, "beta")

        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
        clearInvocations(notesBucket)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)

        verify(notesBucket, never()).getObject(anyString())
        verifyNoInteractions(tagsBucket)
    }

    private fun applyRemoteModification(note: Note, vararg updatedTags: String) {
        `when`(notesBucket.getObject(NOTE_KEY)).thenReturn(note)
        noteTagger.onBeforeUpdateObject(notesBucket, note)
        replaceTags(note, *updatedTags)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, NOTE_KEY)
    }

    private fun replaceTags(note: Note, vararg tags: String) {
        val properties = JSONObject(note.properties.toString())
        properties.put(Note.TAGS_PROPERTY, JSONArray(tags.asList()))
        note.properties = properties
    }

    private fun noteWithTags(vararg tags: String): Note = noteWithKeyAndTags(NOTE_KEY, *tags)

    private fun noteWithKeyAndTags(key: String, vararg tags: String): Note =
        Note(key).apply {
            this.tags = tags.asList()
        }

    private fun verifyTagObserversRefreshed() {
        verify(tagsBucket).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }

    private companion object {
        const val NOTE_KEY = "note-key"
    }
}
