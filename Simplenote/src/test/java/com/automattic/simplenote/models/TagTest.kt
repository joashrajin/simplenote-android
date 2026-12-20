package com.automattic.simplenote.models

import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TagTest {
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var cursor: Bucket.ObjectCursor<Note>
    private lateinit var note: Note
    private lateinit var tag: Tag

    @Before
    fun setUp() {
        tagsBucket = mock()
        notesBucket = mock()
        cursor = mock()
        note = mock()

        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(any())).thenReturn(cursor)
        whenever(cursor.moveToNext()).thenReturn(true, false)
        whenever(cursor.getObject()).thenReturn(note)
        whenever(note.tags).thenReturn(listOf(OLD_TAG))
        whenever(note.simperiumKey).thenReturn("key")
        whenever(notesBucket.get("key")).thenReturn(note)

        tag = Tag(TagUtils.hashTag(NEW_TAG)).apply {
            setBucket(tagsBucket)
            name = OLD_TAG
        }
    }

    @Test
    fun renameToClosesNotesCursorWhenNoteSaveFails() {
        val saveFailure = IllegalStateException("save failed")
        doThrow(saveFailure).whenever(note).save()

        val thrown = assertThrows(IllegalStateException::class.java) {
            tag.renameTo(OLD_TAG, NEW_TAG, 0, notesBucket)
        }

        assertSame(saveFailure, thrown)
        verify(cursor).close()
    }

    @Test
    fun renameToClosesNotesCursorBeforeItSavesANote() {
        tag.renameTo(OLD_TAG, NEW_TAG, 0, notesBucket)

        inOrder(cursor, note) {
            verify(cursor).close()
            verify(note).save()
        }
    }

    @Test
    fun renameToClosesNotesCursorOnceOnSuccess() {
        tag.renameTo(OLD_TAG, NEW_TAG, 0, notesBucket)

        verify(note).tags = listOf(NEW_TAG)
        verify(note).save()
        verify(cursor).close()
        assertEquals(NEW_TAG, tag.name)
    }

    @Test
    fun renameToWithMultipleMatchingNotesHoistsLookupsCreationAndDeletesOnceAfterSaves() {
        val noteCount = 10
        val notes = List(noteCount) { idx ->
            mock<Note>().also {
                val key = "note-$idx"
                whenever(it.simperiumKey).thenReturn(key)
                whenever(it.tags).thenReturn(listOf(OLD_TAG, "keep-$idx"))
                whenever(notesBucket.get(key)).thenReturn(it)
            }
        }
        val multiCursor = mock<Bucket.ObjectCursor<Note>>()
        val moveResults = BooleanArray(noteCount + 1) { it < noteCount }
        whenever(multiCursor.moveToNext()).thenReturn(moveResults[0], *moveResults.drop(1).toTypedArray())
        whenever(multiCursor.getObject()).thenReturn(notes[0], *notes.drop(1).toTypedArray())
        whenever(notesBucket.searchObjects(any())).thenReturn(multiCursor)

        val newTagName = "renamed"
        val newTagHash = TagUtils.hashTag(newTagName)
        val createdTag = mock<Tag>()
        whenever(tagsBucket.getObject(newTagHash)).thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(newTagHash)).thenReturn(createdTag)

        val oldTag = spy(Tag(TagUtils.hashTag(OLD_TAG)))
        oldTag.setBucket(tagsBucket)
        oldTag.name = OLD_TAG

        oldTag.renameTo(OLD_TAG, newTagName, 2, notesBucket)

        verify(tagsBucket, times(1)).getObject(newTagHash)
        verify(tagsBucket, times(1)).newObject(newTagHash)
        verify(oldTag, times(1)).delete()
        verify(multiCursor, times(1)).close()

        val order = inOrder(*notes.toTypedArray(), oldTag)
        notes.forEachIndexed { idx, n ->
            order.verify(n).tags = listOf("keep-$idx", newTagName)
            order.verify(n).save()
        }
        order.verify(oldTag).delete()
    }

    @Test
    fun renameToMergeWithExistingCanonicalTagLooksUpOnceAndNeverCreatesNewTag() {
        val noteCount = 5
        val notes = List(noteCount) { idx ->
            mock<Note>().also {
                val key = "merge-note-$idx"
                whenever(it.simperiumKey).thenReturn(key)
                whenever(it.tags).thenReturn(listOf(OLD_TAG, "other-$idx"))
                whenever(notesBucket.get(key)).thenReturn(it)
            }
        }
        val multiCursor = mock<Bucket.ObjectCursor<Note>>()
        val moveResults = BooleanArray(noteCount + 1) { it < noteCount }
        whenever(multiCursor.moveToNext()).thenReturn(moveResults[0], *moveResults.drop(1).toTypedArray())
        whenever(multiCursor.getObject()).thenReturn(notes[0], *notes.drop(1).toTypedArray())
        whenever(notesBucket.searchObjects(any())).thenReturn(multiCursor)

        val targetName = "CanonicalTarget"
        val targetHash = TagUtils.hashTag(targetName)
        val existingCanonical = Tag(targetHash).apply { name = targetName }
        whenever(tagsBucket.getObject(targetHash)).thenReturn(existingCanonical)

        val oldTag = spy(Tag(TagUtils.hashTag(OLD_TAG)))
        oldTag.setBucket(tagsBucket)
        oldTag.name = OLD_TAG

        oldTag.renameTo(OLD_TAG, "canonicaltarget", 2, notesBucket)

        verify(tagsBucket, times(1)).getObject(targetHash)
        verify(tagsBucket, never()).newObject(any())
        verify(oldTag, times(1)).delete()
        notes.forEachIndexed { idx, n ->
            verify(n).tags = listOf("other-$idx", targetName)
            verify(n).save()
        }
    }

    private companion object {
        const val OLD_TAG = "work"
        const val NEW_TAG = "WORK"
    }
}
