package com.automattic.simplenote.repositories

import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.Query
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Characterization tests for the [TagsRepository] contract's tag-key, query and flow behaviour. */
@ExperimentalCoroutinesApi
class TagsRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val tagsBucket = mock<Bucket<Tag>>()
    private val notesBucket = mock<Bucket<Note>>()
    private lateinit var repository: TagsRepository

    @Before
    fun setUp() {
        repository = SimperiumTagsRepository(tagsBucket, notesBucket, coroutinesTestRule.testDispatcher)
        // The repository listens for the end of a tag change from the start.
        clearInvocations(tagsBucket)
        whenever(tagsBucket.query()).thenAnswer { Query<Tag>(tagsBucket) }
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }
        whenever(tagsBucket.getObject(any())).thenThrow(BucketObjectMissingException())
    }

    private fun emptyTagCursor(): Bucket.ObjectCursor<Tag> = mock()

    private fun tagCursorWithIndex(index: Int?): Bucket.ObjectCursor<Tag> {
        val cursor = mock<Bucket.ObjectCursor<Tag>>()
        val highestTag = mock<Tag>()
        whenever(highestTag.index).thenReturn(index)
        whenever(cursor.moveToNext()).thenReturn(true)
        whenever(cursor.getObject()).thenReturn(highestTag)
        return cursor
    }

    @Test
    fun saveTagCreatesAMissingTagWithTheCurrentBucketCountAsIndex() {
        val tag = mock<Tag>()
        whenever(tagsBucket.count()).thenReturn(4)
        whenever(tagsBucket.searchObjects(any())).thenReturn(emptyTagCursor())
        whenever(tagsBucket.newObject(TagUtils.hashTag("work"))).thenReturn(tag)

        assertTrue(repository.saveTag("work"))

        inOrder(tag) {
            verify(tag).name = "work"
            verify(tag).setIndex(4)
            verify(tag).save()
        }
    }

    @Test
    fun saveTagUsesTheHighestExistingIndexPlusOneWhenItExceedsTheBucketCount() {
        val tag = mock<Tag>()
        whenever(tagsBucket.count()).thenReturn(2)
        val cursor = tagCursorWithIndex(7)
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        whenever(tagsBucket.newObject(TagUtils.hashTag("work"))).thenReturn(tag)

        assertTrue(repository.saveTag("work"))

        verify(tag).setIndex(8)
    }

    @Test
    fun saveTagFallsBackToTheBucketCountWhenTheHighestTagHasNoIndex() {
        val tag = mock<Tag>()
        whenever(tagsBucket.count()).thenReturn(3)
        val cursor = tagCursorWithIndex(null)
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        whenever(tagsBucket.newObject(TagUtils.hashTag("work"))).thenReturn(tag)

        assertTrue(repository.saveTag("work"))

        verify(tag).setIndex(3)
    }

    @Test
    fun saveTagReturnsFalseWithoutCreatingATagWhenTheKeyIsInvalid() {
        whenever(tagsBucket.searchObjects(any())).thenReturn(emptyTagCursor())
        whenever(tagsBucket.newObject(any())).thenThrow(BucketObjectNameInvalid("invalid"))

        assertFalse(repository.saveTag("invalid"))
        verify(tagsBucket).count()
        verify(tagsBucket, never()).sync(any())
    }

    @Test
    fun saveTagLeavesAnExistingTagUntouched() {
        doReturn(mock<Tag>()).whenever(tagsBucket).getObject(TagUtils.hashTag("work"))

        assertTrue(repository.saveTag("work"))
        verify(tagsBucket, never()).newObject(any())
    }

    @Test
    fun isTagValidRejectsANameWhoseEncodedHashExceedsTheLimit() {
        assertTrue(repository.isTagValid("short"))
        assertFalse(repository.isTagValid("a".repeat(300)))
    }

    @Test
    fun isTagMissingLooksUpTheNameByItsCanonicalHash() = runTest {
        doReturn(mock<Tag>()).whenever(tagsBucket).getObject(TagUtils.hashTag("WORK"))

        assertFalse(repository.isTagMissing("work"))
        verify(tagsBucket).getObject(TagUtils.hashTag("work"))
    }

    @Test
    fun isTagConflictIgnoresACaseOnlyRenameButReportsAnExistingTarget() = runTest {
        doReturn(mock<Tag>()).whenever(tagsBucket).getObject(TagUtils.hashTag("work"))
        doReturn(mock<Tag>()).whenever(tagsBucket).getObject(TagUtils.hashTag("taken"))

        assertFalse(repository.isTagConflict("work", "Work"))
        assertTrue(repository.isTagConflict("taken", "Work"))
    }

    @Test
    fun getCanonicalTagNameFallsBackToTheLexicalNameWhenTheHashIsMissing() = runTest {
        val canonical = mock<Tag>()
        whenever(canonical.name).thenReturn("work")
        doReturn(canonical).whenever(tagsBucket).getObject(TagUtils.hashTag("WORK"))

        assertEquals("work", repository.getCanonicalTagName("WORK"))
        assertEquals("MISSING", repository.getCanonicalTagName("MISSING"))
    }

    @Test
    fun renameTagUsesTheOldTagIndexWhenItHasOne() = runTest {
        val oldTag = mock<Tag>()
        whenever(oldTag.simperiumKey).thenReturn("old")
        whenever(oldTag.name).thenReturn("old")
        whenever(oldTag.hasIndex()).thenReturn(true)
        whenever(oldTag.index).thenReturn(7)

        assertTrue(repository.renameTag("new", oldTag))
        verify(oldTag).renameTo("old", "new", 7, notesBucket)
        verify(tagsBucket, never()).count()
    }

    @Test
    fun renameTagFallsBackToTheBucketCountWhenTheOldTagHasNoIndex() = runTest {
        val oldTag = mock<Tag>()
        whenever(oldTag.simperiumKey).thenReturn("old")
        whenever(oldTag.name).thenReturn("old")
        whenever(tagsBucket.count()).thenReturn(9)

        assertTrue(repository.renameTag("new", oldTag))
        verify(oldTag).renameTo("old", "new", 9, notesBucket)
    }

    @Test
    fun renameTagReturnsFalseWhenTheBucketRejectsTheName() = runTest {
        val oldTag = mock<Tag>()
        whenever(oldTag.simperiumKey).thenReturn("old")
        whenever(oldTag.name).thenReturn("old")
        whenever(oldTag.renameTo(any(), any(), any(), eq(notesBucket)))
            .thenThrow(BucketObjectNameInvalid("new"))

        assertFalse(repository.renameTag("new", oldTag))
    }

    @Test
    fun saveTagAsyncCreatesMissingTagOnIoDispatcher() = runTest {
        val tag = mock<Tag>()
        whenever(tagsBucket.count()).thenReturn(2)
        whenever(tagsBucket.searchObjects(any())).thenReturn(emptyTagCursor())
        whenever(tagsBucket.newObject(TagUtils.hashTag("work"))).thenReturn(tag)

        assertTrue(repository.saveTagAsync("work"))

        inOrder(tag) {
            verify(tag).name = "work"
            verify(tag).setIndex(2)
            verify(tag).save()
        }
    }

    @Test
    fun tagBucketReadsAndWritesDispatchOnIoDispatcher() = runTest {
        val callerThreadId = Thread.currentThread().id
        val executedThreadIds = mutableListOf<Long>()
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val ioRepo = SimperiumTagsRepository(tagsBucket, notesBucket, ioDispatcher)

            whenever(tagsBucket.getObject(any())).thenAnswer {
                executedThreadIds.add(Thread.currentThread().id)
                throw BucketObjectMissingException()
            }
            whenever(tagsBucket.count()).thenAnswer {
                executedThreadIds.add(Thread.currentThread().id)
                0
            }
            whenever(tagsBucket.searchObjects(any())).thenReturn(emptyTagCursor())
            whenever(tagsBucket.newObject(any())).thenReturn(mock())

            ioRepo.isTagMissing("missing")
            ioRepo.isTagConflict("other", "old")
            ioRepo.getCanonicalTagName("missing")
            ioRepo.saveTagAsync("created")

            val oldTag = mock<Tag>()
            whenever(oldTag.simperiumKey).thenReturn("old")
            whenever(oldTag.name).thenReturn("old")
            whenever(oldTag.hasIndex()).thenReturn(false)
            ioRepo.renameTag("renamed", oldTag)

            assertTrue(executedThreadIds.isNotEmpty())
            assertTrue(executedThreadIds.all { it != callerThreadId })
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun deleteTagRemovesItsNameFromEveryNoteBeforeDeletingIt() = runTest {
        val tag = mock<Tag>()
        val note1 = mock<Note>()
        val note2 = mock<Note>()
        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        whenever(tag.simperiumKey).thenReturn("work")
        whenever(tag.name).thenReturn("work")
        val notesQuery = mock<Query<Note>>()
        whenever(tag.findNotes(notesBucket, "work")).thenReturn(notesQuery)
        whenever(notesQuery.execute()).thenReturn(notesCursor)
        whenever(note1.tags).thenReturn(listOf("work"))
        whenever(note2.tags).thenReturn(listOf("work"))
        whenever(notesCursor.moveToNext()).thenReturn(true, true, false)
        whenever(notesCursor.getObject()).thenReturn(note1, note2)
        whenever(note1.simperiumKey).thenReturn("key1")
        whenever(note2.simperiumKey).thenReturn("key2")
        whenever(notesBucket.get("key1")).thenReturn(note1)
        whenever(notesBucket.get("key2")).thenReturn(note2)

        repository.deleteTag(tag)

        inOrder(note1, note2, notesCursor, tag) {
            verify(notesCursor).close()
            verify(note1).removeTag("work")
            verify(note2).removeTag("work")
            verify(tag).delete()
        }
    }

    @Test
    fun allTagsPairsEachTagWithItsNoteCount() = runTest {
        val cursor = mock<Bucket.ObjectCursor<Tag>>()
        val tag1 = mock<Tag>()
        val tag2 = mock<Tag>()
        whenever(tag1.name).thenReturn("tag1")
        whenever(tag2.name).thenReturn("tag2")
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        whenever(cursor.count).thenReturn(2)
        whenever(cursor.moveToNext()).thenReturn(true, true, false)
        whenever(cursor.getObject()).thenReturn(tag1, tag2)

        val notes = listOf(
            Note("n1").apply { tags = listOf("tag1", "tag2") },
            Note("n2").apply { tags = listOf("tag1", "tag2") },
            Note("n3").apply { tags = listOf("tag1", "tag2") },
            Note("n4").apply { tags = listOf("tag2") },
            Note("n5").apply { tags = listOf("tag2") },
        )
        val notesCursor = mock<Bucket.ObjectCursor<Note>>()
        var noteIndex = -1
        whenever(notesCursor.moveToNext()).thenAnswer {
            noteIndex++
            noteIndex < notes.size
        }
        whenever(notesCursor.getObject()).thenAnswer { notes[noteIndex] }
        whenever(notesBucket.searchObjects(any())).thenReturn(notesCursor)

        assertEquals(listOf(TagItem(tag1, 3), TagItem(tag2, 5)), repository.allTags())
        verify(cursor).close()
        verify(notesCursor).close()
        verify(notesBucket, never()).count(any<Query<Note>>())
    }

    @Test
    fun searchTagsBuildsALikeQueryWithManualOrAlphabeticalOrder() = runTest {
        val cursor = mock<Bucket.ObjectCursor<Tag>>()
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        whenever(cursor.count).thenReturn(0)

        repository.searchTags("gro", sortAlphabetically = false)
        repository.searchTags("gro", sortAlphabetically = true)

        val queries = argumentCaptor<Query<Tag>>().run {
            verify(tagsBucket, org.mockito.kotlin.times(2)).searchObjects(capture())
            allValues
        }
        assertEquals(listOf("name LIKE %gro%"), queries[0].conditions.map {
            "${it.key} ${it.comparisonType.name} ${it.subject}"
        })
        assertEquals(
            listOf("index ASCENDING", "null ASCENDING"),
            queries[0].sorters.map { "${it.key} ${it.type.name}" }
        )
        assertEquals(
            listOf("LOWER(name) ASCENDING"),
            queries[1].sorters.map { "${it.key} ${it.type.name}" }
        )
    }

    @Test
    fun tagsChangedEmitsForEveryBucketEventAndRemovesItsListeners() = runTest {
        val emissions = mutableListOf<Boolean>()
        val job = launch(coroutinesTestRule.testDispatcher) { repository.tagsChanged().collect { emissions.add(it) } }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(tagsBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(tagsBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        val tag = mock<Tag>()
        saveListener.onSaveObject(tagsBucket, tag)
        deleteListener.onDeleteObject(tagsBucket, tag)
        networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.INDEX, null)
        runCurrent()
        assertEquals(listOf(true, true, true), emissions)

        job.cancel()
        advanceUntilIdle()
        verify(tagsBucket).removeOnSaveObjectListener(saveListener)
        verify(tagsBucket).removeOnDeleteObjectListener(deleteListener)
        verify(tagsBucket).removeOnNetworkChangeListener(networkListener)
    }

    @Test
    fun allTagsHonorsSortPreferenceWhileSuggestTagsIncludesNameWithoutSorters() = runTest {
        val cursor = mock<Bucket.ObjectCursor<Tag>>()
        whenever(tagsBucket.searchObjects(any())).thenReturn(cursor)
        whenever(cursor.count).thenReturn(0)

        repository.allTags(sortAlphabetically = false)
        repository.allTags(sortAlphabetically = true)
        repository.suggestTags("gro")

        val queries = argumentCaptor<Query<Tag>>().run {
            verify(tagsBucket, org.mockito.kotlin.atLeastOnce()).searchObjects(capture())
            allValues
        }
        assertEquals(
            listOf("index ASCENDING", "null ASCENDING"),
            queries[0].sorters.map { "${it.key} ${it.type.name}" }
        )
        assertEquals(
            listOf("LOWER(name) ASCENDING"),
            queries[1].sorters.map { "${it.key} ${it.type.name}" }
        )
        assertEquals(
            emptyList<String>(),
            queries[2].sorters.map { "${it.key} ${it.type.name}" }
        )
        assertEquals(listOf(Tag.NAME_PROPERTY), queries[2].fields.map { it.name })
    }
}
