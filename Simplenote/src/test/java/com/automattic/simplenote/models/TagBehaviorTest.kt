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
import org.mockito.kotlin.argThat
import org.mockito.kotlin.inOrder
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
        stubGet(notesBucket, "key", note)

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
        verify(notesBucket).searchObjects(any())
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
    fun renameToCanonicalWithNoNotesSkipsTheFullScanForAsciiNamesAndStillDeletesOldTag() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val allNotes = mock<Bucket.ObjectCursor<Note>>()
        val unrelated = mock<Note>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("recipes")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("recipes"))).thenReturn(mock())
        stubNotes(notesBucket, cursor, allNotes = allNotes)
        whenever(allNotes.moveToNext()).thenReturn(true, false)
        whenever(allNotes.getObject()).thenReturn(unrelated)
        whenever(unrelated.tags).thenReturn(listOf("recipe", "keep"))

        val oldTag = spy(Tag(TagUtils.hashTag("recpies")))
        oldTag.setBucket(tagsBucket)
        oldTag.name = "recpies"

        oldTag.renameTo("recpies", "recipes", 3, notesBucket)

        verify(notesBucket, never()).searchObjects(argThat { conditions.isEmpty() })
        verify(unrelated, never()).save()
        verify(oldTag).delete()
    }

    @Test
    fun renameToCanonicalRenamesNonAsciiCaseAndNfdVariantsMissedByLikeBeforeDeletingOldTag() {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        val allNotes = mock<Bucket.ObjectCursor<Note>>()
        val lowerCase = mock<Note>()
        val decomposed = mock<Note>()
        val unrelated = mock<Note>()

        whenever(tagsBucket.getObject(TagUtils.hashTag("anger")))
            .thenThrow(BucketObjectMissingException::class.java)
        whenever(tagsBucket.newObject(TagUtils.hashTag("anger"))).thenReturn(mock())
        // SQLite's LIKE folds ASCII case only, so a LIKE query for "Ärger" finds neither note.
        stubNotes(notesBucket, cursor, allNotes = allNotes)
        whenever(allNotes.moveToNext()).thenReturn(true, true, true, false)
        whenever(allNotes.getObject()).thenReturn(lowerCase, decomposed, unrelated)
        whenever(lowerCase.tags).thenReturn(listOf("\u00e4rger", "keep"))
        whenever(decomposed.tags).thenReturn(listOf("A\u0308rger"))
        stubGet(notesBucket, "key1", lowerCase)
        stubGet(notesBucket, "key2", decomposed)
        whenever(unrelated.tags).thenReturn(listOf("arger"))

        val oldTag = spy(Tag(TagUtils.hashTag("\u00c4rger")))
        oldTag.setBucket(tagsBucket)
        oldTag.name = "\u00c4rger"

        oldTag.renameTo("\u00c4rger", "anger", 0, notesBucket)

        val order = inOrder(lowerCase, decomposed, oldTag)
        order.verify(lowerCase).tags = listOf("keep", "anger")
        order.verify(lowerCase).save()
        order.verify(decomposed).tags = listOf("anger")
        order.verify(decomposed).save()
        order.verify(oldTag).delete()
        verify(unrelated, never()).save()
        verify(cursor).close()
        verify(allNotes).close()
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

    private fun stubNotes(
        notesBucket: Bucket<Note>,
        cursor: Bucket.ObjectCursor<Note>,
        note: Note? = null,
        allNotes: Bucket.ObjectCursor<Note> = mock(),
    ) {
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(notesBucket.searchObjects(argThat { conditions.isNotEmpty() })).thenReturn(cursor)
        whenever(notesBucket.searchObjects(argThat { conditions.isEmpty() })).thenReturn(allNotes)
        if (note == null) {
            whenever(cursor.moveToNext()).thenReturn(false)
        } else {
            whenever(cursor.moveToNext()).thenReturn(true, false)
            whenever(cursor.getObject()).thenReturn(note)
            stubGet(notesBucket, "key", note)
        }
    }

    private fun stubGet(notesBucket: Bucket<Note>, key: String, note: Note) {
        whenever(note.simperiumKey).thenReturn(key)
        whenever(notesBucket.get(key)).thenReturn(note)
    }
}
