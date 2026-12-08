package com.automattic.simplenote.utils

import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        whenever(survivingTag.index).thenReturn(5)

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
        whenever(survivingTag.index).thenReturn(null)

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

    @Test
    fun hashTagLowercasesAndEncodes() {
        assertEquals("alpha", TagUtils.hashTag("AlPhA"))
    }

    @Test
    fun hashTagEncodesSpacesAsPercent20() {
        assertEquals("hello%20world", TagUtils.hashTag("hello world"))
    }

    @Test
    fun hashTagKeepsEncodedPlusAsPercent2B() {
        assertEquals("a%2Bb", TagUtils.hashTag("a+b"))
    }

    @Test
    fun hashTagReplacesReservedUnescapedCharacters() {
        assertEquals("%2Aa%2Db%2Ec%5Fd", TagUtils.hashTag("*a-b.c_d"))
    }

    @Test
    fun hashTagNormalizesUnicodeToNfc() {
        assertEquals("caf%C3%A9", TagUtils.hashTag("caf\u00E9"))
        assertEquals(TagUtils.hashTag("caf\u00E9"), TagUtils.hashTag("cafe\u0301"))
    }

    @Test
    fun hashTagReturnsEmptyStringForEmptyInput() {
        assertEquals("", TagUtils.hashTag(""))
    }

    @Test
    fun hashTagValidReturnsTrueWhenEncodedHashWithinMaximumLength() {
        assertTrue(TagUtils.hashTagValid("alpha"))
        assertTrue(TagUtils.hashTagValid("\u00E9".repeat(42)))
    }

    @Test
    fun hashTagValidReturnsFalseWhenEncodedHashExceedsMaximumLength() {
        assertFalse(TagUtils.hashTagValid("\u00E9".repeat(43)))
    }

    @Test
    fun findTagsMatchReturnsTagsWithSameCanonicalHash() {
        val tags = listOf("Alpha", "beta", "ALPHA")
        assertEquals(listOf("Alpha", "ALPHA"), TagUtils.findTagsMatch(tags, "alpha"))
    }

    @Test
    fun findTagsMatchMatchesAcrossUnicodeNormalizations() {
        val tags = listOf("caf\u00E9")
        assertEquals(listOf("caf\u00E9"), TagUtils.findTagsMatch(tags, "cafe\u0301"))
    }

    @Test
    fun findTagsMatchReturnsEmptyListWhenNothingMatches() {
        assertTrue(TagUtils.findTagsMatch(listOf("alpha", "beta"), "gamma").isEmpty())
    }

    @Test
    fun getCanonicalFromLexicalReturnsNameWhenCanonicalExists() {
        val canonical: Tag = mock()
        whenever(canonical.name).thenReturn("Canonical")
        doReturn(canonical).whenever(bucket).getObject(TagUtils.hashTag("alpha"))

        assertEquals("Canonical", TagUtils.getCanonicalFromLexical(bucket, "ALPHA"))
    }

    @Test
    fun getCanonicalFromLexicalReturnsLexicalWhenCanonicalMissing() {
        assertEquals("alpha", TagUtils.getCanonicalFromLexical(bucket, "alpha"))
    }

    @Test
    fun hasCanonicalOfLexicalReturnsTrueWhenCanonicalExists() {
        val existingTag: Tag = mock()
        doReturn(existingTag).whenever(bucket).getObject(TagUtils.hashTag("alpha"))

        assertTrue(TagUtils.hasCanonicalOfLexical(bucket, "ALPHA"))
    }

    @Test
    fun hasCanonicalOfLexicalReturnsFalseWhenCanonicalMissing() {
        assertFalse(TagUtils.hasCanonicalOfLexical(bucket, "alpha"))
    }

    companion object {
        private const val NEW_TAG_NAME = "alpha"
    }
}
