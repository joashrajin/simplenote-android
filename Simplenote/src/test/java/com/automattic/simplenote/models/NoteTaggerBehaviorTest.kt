package com.automattic.simplenote.models

import android.util.Log
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectNameInvalid
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verifyNoInteractions

class NoteTaggerBehaviorTest {
    @Test
    fun onSaveObjectCreatesMissingTagsAndContinuesPastInvalidTagName() {
        @Suppress("UNCHECKED_CAST")
        val notesBucket = mock(Bucket::class.java) as Bucket<Note>
        @Suppress("UNCHECKED_CAST")
        val tagsBucket = mock(Bucket::class.java) as Bucket<Tag>
        val noteTagger = NoteTagger(tagsBucket)
        val note = Note("note-key")
        note.tags = listOf("bad", "valid")

        mockStatic(TagUtils::class.java).use { tagUtils ->
            mockStatic(Log::class.java).use { log ->
                tagUtils.`when`<Unit> {
                    TagUtils.createTagIfMissing(tagsBucket, "bad")
                }.thenThrow(BucketObjectNameInvalid("bad"))

                noteTagger.onSaveObject(notesBucket, note)

                tagUtils.verify { TagUtils.createTagIfMissing(tagsBucket, "bad") }
                tagUtils.verify { TagUtils.createTagIfMissing(tagsBucket, "valid") }
                log.verify {
                    Log.e(
                        org.mockito.ArgumentMatchers.eq("Simplenote.NoteTagger"),
                        org.mockito.ArgumentMatchers.eq("Invalid tag name \"bad\""),
                        org.mockito.ArgumentMatchers.any(BucketObjectNameInvalid::class.java)
                    )
                }
            }
        }
    }

    @Test
    fun onBeforeUpdateObjectIgnoresNoteWithoutKey() {
        @Suppress("UNCHECKED_CAST")
        val notesBucket = mock(Bucket::class.java) as Bucket<Note>
        @Suppress("UNCHECKED_CAST")
        val tagsBucket = mock(Bucket::class.java) as Bucket<Tag>
        val noteTagger = NoteTagger(tagsBucket)
        val keylessNote = mock(Note::class.java)

        noteTagger.onBeforeUpdateObject(notesBucket, keylessNote)
        noteTagger.onNetworkChange(notesBucket, Bucket.ChangeType.MODIFY, null)

        verifyNoInteractions(tagsBucket)
    }
}
