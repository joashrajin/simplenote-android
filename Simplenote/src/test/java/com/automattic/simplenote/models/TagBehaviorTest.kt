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
        assertEquals("tag-key", tag.getName())

        tag.setName("Custom Name")
        assertEquals("Custom Name", tag.getName())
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
            setName("oldtag")
        }

        oldTag.renameTo("oldtag", "newtag", 3, notesBucket)

        verify(note).tags = listOf("keep", "newtag")
        verify(note).save()
        verify(tagsBucket).newObject(TagUtils.hashTag("newtag"))
        verify(createdTag).setIndex(3)
        verify(cursor).close()
    }

    @Test
    fun schemaBuildsAndUpdatesTag() {
        val schema = Tag.Schema()
        assertEquals("tag", schema.remoteName)

        val built = schema.build("k1", JSONObject().put(Tag.NAME_PROPERTY, "Built"))
        assertEquals("k1", built.simperiumKey)
        assertEquals("Built", built.getName())

        schema.update(built, JSONObject().put(Tag.NAME_PROPERTY, "Updated"))
        assertEquals("Updated", built.getName())
    }
}
