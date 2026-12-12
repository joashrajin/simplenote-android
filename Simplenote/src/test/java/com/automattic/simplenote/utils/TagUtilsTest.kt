package com.automattic.simplenote.utils

import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TagUtilsTest {
    private lateinit var bucket: Bucket<Tag>
    private lateinit var query: Query<Tag>
    private lateinit var cursor: Bucket.ObjectCursor<Tag>
    private lateinit var createdTag: Tag

    @Before
    fun setUp() {
        bucket = mock()
        query = mock()
        cursor = mock()
        createdTag = mock()

        whenever(bucket.getObject(TagUtils.hashTag(NEW_TAG_NAME)))
            .thenThrow(BucketObjectMissingException())
        whenever(bucket.query()).thenReturn(query)
        whenever(query.order(any(), any())).thenReturn(query)
        whenever(query.limit(any())).thenReturn(query)
        whenever(query.execute()).thenReturn(cursor)
        whenever(bucket.newObject(TagUtils.hashTag(NEW_TAG_NAME))).thenReturn(createdTag)
    }

    @Test
    fun createTagIfMissingUsesIndexAfterHighestPersistedTagAfterDeletions() {
        val survivingTag: Tag = mock()
        whenever(bucket.count()).thenReturn(2)
        whenever(cursor.moveToNext()).thenReturn(true)
        whenever(cursor.getObject()).thenReturn(survivingTag)
        whenever(survivingTag.getProperty("index")).thenReturn(5)

        TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

        verify(query).order("index", Query.SortType.DESCENDING)
        verify(query).limit(1)
        verify(createdTag).setIndex(6)
        verify(createdTag).save()
        verify(cursor).close()
    }

    @Test
    fun createTagIfMissingFallsBackToBucketCountWhenCursorIsEmpty() {
        whenever(bucket.count()).thenReturn(0)
        whenever(cursor.moveToNext()).thenReturn(false)

        TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

        verify(createdTag).setIndex(0)
        verify(createdTag).save()
        verify(cursor).close()
    }

    @Test
    fun createTagIfMissingFallsBackToBucketCountWhenHighestIndexIsNull() {
        val survivingTag: Tag = mock()
        whenever(bucket.count()).thenReturn(3)
        whenever(cursor.moveToNext()).thenReturn(true)
        whenever(cursor.getObject()).thenReturn(survivingTag)
        whenever(survivingTag.getProperty("index")).thenReturn(null)

        TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

        verify(createdTag).setIndex(3)
        verify(createdTag).save()
        verify(cursor).close()
    }

    @Test
    fun createTagIfMissingReadsHighestIndexStoredAsLongOrDouble() {
        listOf<Any>(5L, 5.0).forEach { storedIndex ->
            val survivingTag: Tag = mock()
            val newTag: Tag = mock()
            whenever(bucket.newObject(TagUtils.hashTag(NEW_TAG_NAME))).thenReturn(newTag)
            whenever(bucket.count()).thenReturn(2)
            whenever(cursor.moveToNext()).thenReturn(true)
            whenever(cursor.getObject()).thenReturn(survivingTag)
            whenever(survivingTag.getProperty("index")).thenReturn(storedIndex)

            TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

            verify(newTag).setIndex(6)
            verify(newTag).save()
        }
    }

    @Test
    fun createTagIfMissingFallsBackToBucketCountWhenHighestIndexIsNotANumber() {
        val survivingTag: Tag = mock()
        whenever(bucket.count()).thenReturn(3)
        whenever(cursor.moveToNext()).thenReturn(true)
        whenever(cursor.getObject()).thenReturn(survivingTag)
        whenever(survivingTag.getProperty("index")).thenReturn("5")

        TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

        verify(createdTag).setIndex(3)
        verify(createdTag).save()
        verify(cursor).close()
    }

    @Test
    fun createTagIfMissingDoesNothingWhenTagAlreadyExists() {
        val existingTag: Tag = mock()
        doReturn(existingTag).whenever(bucket).getObject(TagUtils.hashTag(NEW_TAG_NAME))

        TagUtils.createTagIfMissing(bucket, NEW_TAG_NAME)

        verify(bucket, never()).query()
        verify(bucket, never()).newObject(any())
    }

    companion object {
        private const val NEW_TAG_NAME = "alpha"
    }
}
