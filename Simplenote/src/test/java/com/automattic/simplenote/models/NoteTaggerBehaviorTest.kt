package com.automattic.simplenote.models

import android.util.Log
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectNameInvalid
import org.junit.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.kotlin.any
import org.mockito.kotlin.eq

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

    @Test
    fun repeatedOnSaveObjectInvokesCreateTagIfMissingOncePerTag() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("alpha", "beta") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "alpha") }, times(1))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "beta") }, times(1))
        }
    }

    @Test
    fun tagsBucketOnSaveObjectWarmsKnownTagsCache() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val tag = Tag(TagUtils.hashTag("Alpha")).apply { name = "Alpha" }
        val note = Note("note-key").apply { tags = listOf("Alpha") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.tagsBucketListener.onSaveObject(tagsBucket, tag)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "Alpha") }, times(0))
        }
    }

    @Test
    fun tagsBucketOnDeleteObjectEvictsMatchingLexicalAndUnicodeVariantsOnly() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val composed = "caf\u00e9"
        val decomposed = "cafe\u0301"
        val upper = "CAF\u00c9"
        val unrelated = "keep"
        val note = Note("note-key").apply { tags = listOf(composed, decomposed, upper, unrelated) }
        val deletedTag = Tag(TagUtils.hashTag(composed)).apply { name = composed }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.tagsBucketListener.onDeleteObject(tagsBucket, deletedTag)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, composed) }, times(2))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, decomposed) }, times(2))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, upper) }, times(2))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, unrelated) }, times(1))
        }
    }

    @Test
    fun tagsBucketRemoveNetworkChangeEvictsMatchingLexicalVariantsOnly() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("Work", "work", "other") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.tagsBucketListener.onNetworkChange(
                tagsBucket,
                Bucket.ChangeType.REMOVE,
                TagUtils.hashTag("work")
            )
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "Work") }, times(2))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "work") }, times(2))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "other") }, times(1))
        }
    }

    @Test
    fun tagsBucketKeylessRemoveAndResetClearCache() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("alpha", "beta") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.tagsBucketListener.onNetworkChange(tagsBucket, Bucket.ChangeType.REMOVE, null)
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.tagsBucketListener.onNetworkChange(tagsBucket, Bucket.ChangeType.RESET, null)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "alpha") }, times(3))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "beta") }, times(3))
        }
    }

    @Test
    fun tagsBucketIndexNetworkChangePreservesCache() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("alpha", "beta") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.tagsBucketListener.onNetworkChange(tagsBucket, Bucket.ChangeType.INDEX, null)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "alpha") }, times(1))
            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "beta") }, times(1))
        }
    }

    @Test
    fun invalidTagNamesAreNotCached() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("bad", "valid") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            mockStatic(Log::class.java).use {
                tagUtils.`when`<Unit> {
                    TagUtils.createTagIfMissing(tagsBucket, "bad")
                }.thenThrow(BucketObjectNameInvalid("bad"))

                noteTagger.onSaveObject(notesBucket, note)
                noteTagger.onSaveObject(notesBucket, note)

                tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "bad") }, times(2))
                tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "valid") }, times(1))
            }
        }
    }

    @Test
    fun concurrentInvalidationDuringCreateTagIfMissingPreventsStaleCacheWrite() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val note = Note("note-key").apply { tags = listOf("racing") }

        mockTagUtilsWithRealHash().use { tagUtils ->
            tagUtils.`when`<Unit> {
                TagUtils.createTagIfMissing(tagsBucket, "racing")
            }.thenAnswer {
                noteTagger.tagsBucketListener.onNetworkChange(
                    tagsBucket,
                    Bucket.ChangeType.REMOVE,
                    TagUtils.hashTag("racing")
                )
            }.thenAnswer { }

            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.onSaveObject(notesBucket, note)
            noteTagger.onSaveObject(notesBucket, note)

            tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, "racing") }, times(2))
        }
    }

    @Test
    fun bulkSavingTenNotesWithFiveTagsRunsFiveLookupsInsteadOfFifty() {
        val (notesBucket, tagsBucket, noteTagger) = createFixture()
        val sharedTags = listOf("tag1", "tag2", "tag3", "tag4", "tag5")
        val notes = (1..10).map { index ->
            Note("note-$index").apply { tags = sharedTags }
        }

        mockTagUtilsWithRealHash().use { tagUtils ->
            for (note in notes) {
                noteTagger.onSaveObject(notesBucket, note)
            }

            tagUtils.verify({ TagUtils.createTagIfMissing(eq(tagsBucket), any()) }, times(5))
            for (tagName in sharedTags) {
                tagUtils.verify({ TagUtils.createTagIfMissing(tagsBucket, tagName) }, times(1))
            }
        }
    }

    private data class Fixture(
        val notesBucket: Bucket<Note>,
        val tagsBucket: Bucket<Tag>,
        val noteTagger: NoteTagger
    )

    @Suppress("UNCHECKED_CAST")
    private fun createFixture(): Fixture {
        val notesBucket = mock(Bucket::class.java) as Bucket<Note>
        val tagsBucket = mock(Bucket::class.java) as Bucket<Tag>
        return Fixture(notesBucket, tagsBucket, NoteTagger(tagsBucket))
    }

    private fun mockTagUtilsWithRealHash() = mockStatic(TagUtils::class.java).also { tagUtils ->
        tagUtils.`when`<String> { TagUtils.hashTag(anyString()) }.thenCallRealMethod()
    }
}
