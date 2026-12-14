package com.automattic.simplenote.models

import android.app.Application
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TagBehaviorTest {
    @Test
    fun nameFallsBackToSimperiumKeyUntilSet() {
        val tag = Tag("tag-key")
        assertEquals("tag-key", tag.name)

        tag.name = "Custom Name"
        assertEquals("Custom Name", tag.name)
    }

    @Test
    fun indexTracksPresenceAndNullRemovesProperty() {
        val tag = Tag("tag-key")
        assertFalse(tag.hasIndex())
        assertNull(tag.index)

        tag.setIndex(4)
        assertTrue(tag.hasIndex())
        assertEquals(4, tag.index)

        tag.setIndex(null)
        assertFalse(tag.hasIndex())
        assertNull(tag.index)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun renameToCanonicalCreatesNewTagUpdatesNoteAndDeletesOldTag() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val note = mock<Note>()
        val createdTag = mock<Tag>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("newtag")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("newtag"))).thenReturn(createdTag)
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(any())).thenReturn(cursor)
        whenever(cursor.moveToNext()).thenReturn(true, false)
        whenever(cursor.getObject()).thenReturn(note)
        whenever(note.tags).thenReturn(listOf("oldtag", "keep"))

        val oldTag = Tag(TagUtils.hashTag("oldtag")).apply {
            setBucket(tagsBucket)
            name = "oldtag"
        }

        oldTag.renameTo("oldtag", "newtag", 3, notesBucket)

        verify(note).tags = listOf("keep", "newtag")
        verify(note).save()
        verify(tagsBucket).newObject(TagUtils.hashTag("newtag"))
        verify(createdTag).setIndex(3)
        verify(cursor).close()
    }

    @Test
    fun renameToCanonicalWithNoNotesStillCreatesNewTagAndDeletesOldTag() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val createdTag = mock<Tag>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("recipes")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("recipes"))).thenReturn(createdTag)
        stubNotes(notesBucket, cursor)

        val oldTag = spy(Tag(TagUtils.hashTag("recpies")))
        oldTag.setBucket(tagsBucket)
        oldTag.name = "recpies"

        oldTag.renameTo("recpies", "recipes", 3, notesBucket)

        verify(tagsBucket).newObject(TagUtils.hashTag("recipes"))
        verify(createdTag).name = "recipes"
        verify(createdTag).setIndex(3)
        verify(createdTag).save()
        verify(oldTag).delete()
        verify(cursor).close()
    }

    @Test
    fun renameToLexicalVariantWithNoNotesStillRenamesTag() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        stubNotes(notesBucket, cursor)

        val tag = Tag(TagUtils.hashTag("work")).apply {
            setBucket(tagsBucket)
            name = "work"
        }

        tag.renameTo("work", "Work", 0, notesBucket)

        assertEquals("Work", tag.name)
        verify(cursor).close()
    }

    @Test
    fun renameToCanonicalReplacesCaseVariantOfOldTagOnNote() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val note = mock<Note>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("office")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("office"))).thenReturn(mock())
        stubNotes(notesBucket, cursor, note)
        whenever(note.tags).thenReturn(listOf("Work", "keep"))

        val oldTag = Tag(TagUtils.hashTag("work")).apply {
            setBucket(tagsBucket)
            name = "work"
        }

        oldTag.renameTo("work", "office", 0, notesBucket)

        verify(note).tags = listOf("keep", "office")
        verify(note).save()
    }

    @Test
    fun renameToLexicalVariantReplacesEveryCaseVariantOnNote() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val note = mock<Note>()
        stubNotes(notesBucket, cursor, note)
        whenever(note.tags).thenReturn(listOf("Work", "keep"))

        val tag = Tag(TagUtils.hashTag("work")).apply {
            setBucket(tagsBucket)
            name = "work"
        }

        tag.renameTo("work", "WORK", 0, notesBucket)

        verify(note).tags = listOf("keep", "WORK")
        verify(note).save()
        assertEquals("WORK", tag.name)
    }

    @Test
    fun renameToLeavesNotesWithoutOldTagUntouched() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val note = mock<Note>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("tasks")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("tasks"))).thenReturn(mock())
        // A LIKE query for "to_do" also matches "to-do", because "_" is a wildcard.
        stubNotes(notesBucket, cursor, note)
        whenever(note.tags).thenReturn(listOf("to-do"))

        val oldTag = Tag(TagUtils.hashTag("to_do")).apply {
            setBucket(tagsBucket)
            name = "to_do"
        }

        oldTag.renameTo("to_do", "tasks", 0, notesBucket)

        verify(note, never()).save()
        verify(cursor).close()
    }

    @Test
    fun schemaBuildsAndUpdatesTag() {
        val schema = Tag.Schema()
        assertEquals("tag", schema.remoteName)

        val built = schema.build("k1", JSONObject().put(Tag.NAME_PROPERTY, "Built"))
        assertEquals("k1", built.simperiumKey)
        assertEquals("Built", built.name)

        schema.update(built, JSONObject().put(Tag.NAME_PROPERTY, "Updated"))
        assertEquals("Updated", built.name)
    }

    private fun stubNotes(notesBucket: Bucket<Note>, cursor: Bucket.ObjectCursor<Note>, note: Note? = null) {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(any())).thenReturn(cursor)
        if (note == null) {
            whenever(cursor.moveToNext()).thenReturn(false)
        } else {
            whenever(cursor.moveToNext()).thenReturn(true, false)
            whenever(cursor.getObject()).thenReturn(note)
        }
    }
}
