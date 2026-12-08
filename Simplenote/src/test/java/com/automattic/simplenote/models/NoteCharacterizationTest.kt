package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.Query
import com.simperium.client.Query.ComparisonType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Calendar
import java.util.TimeZone

class NoteCharacterizationTest {

    @Test
    fun numberToDateConvertsMillisecondResolutionTimestampsToSeconds() {
        val date = Note.numberToDate(1379018823037.0)
        assertEquals(1379018823000L, date.timeInMillis)
    }

    @Test
    fun numberToDateKeepsSecondResolutionTimestampsAsIs() {
        val date = Note.numberToDate(1379018823.0)
        assertEquals(1379018823000L, date.timeInMillis)
    }

    @Test
    fun numberToDateWithNullReturnsCurrentTime() {
        val date = Note.numberToDate(null)
        assertTrue(Math.abs(date.timeInMillis - System.currentTimeMillis()) < 60_000)
    }

    @Test
    fun numberToDateStringFormatsUtcTimestamp() {
        assertEquals("2013-09-12T20:47:03.000Z", Note.numberToDateString(1379018823L))
    }

    @Test
    fun creationAndModificationDatesRoundTripThroughSecondsPrecision() {
        val note = Note("test")
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        calendar.clear()
        calendar.timeInMillis = 1379018823123L

        note.creationDate = calendar
        note.modificationDate = calendar

        assertEquals(1379018823000L, note.creationDate.timeInMillis)
        assertEquals(1379018823000L, note.modificationDate.timeInMillis)
        assertEquals("2013-09-12T20:47:03.000Z", note.creationDateString)
        assertEquals("2013-09-12T20:47:03.000Z", note.modificationDateString)
    }

    @Test
    fun getContentReturnsEmptyStringWhenPropertyMissing() {
        assertEquals("", Note("test").content)
    }

    @Test
    fun getTagsInitializesTagsPropertyWithEmptyStringWhenMissing() {
        val note = Note("test")
        assertTrue(note.tags.isEmpty())
        assertEquals("", note.getProperty(Note.TAGS_PROPERTY))
    }

    @Test
    fun getTagStringReturnsEmptyStringWhenNoTags() {
        assertEquals("", Note("test").tagString.toString())
    }

    @Test
    fun isDeletedTreatsNonZeroNumbersAsTrue() {
        val note = Note("test")
        note.setProperty(Note.DELETED_PROPERTY, 1)
        assertTrue(note.isDeleted)
        note.setProperty(Note.DELETED_PROPERTY, 0)
        assertFalse(note.isDeleted)
    }

    @Test
    fun isSharedReflectsSharedSystemTag() {
        val note = Note("test")
        note.setProperty(Note.SYSTEM_TAGS_PROPERTY, JSONArray(listOf(Note.SHARED_TAG)))
        assertTrue(note.isShared)
    }

    @Test
    fun enableMarkdownTurnsMarkdownOn() {
        val note = Note("test")
        note.enableMarkdown()
        assertTrue(note.isMarkdownEnabled)
    }

    @Test
    fun findTitleLineEndReturnsNewlineIndexWithinTitleLineLimit() {
        assertEquals(5, Note.findTitleLineEnd("title\nbody"))
        assertEquals(199, Note.findTitleLineEnd("a".repeat(199) + "\nbody"))
    }

    @Test
    fun findTitleLineEndReturnsMinusOneWithoutEarlyNewline() {
        assertEquals(-1, Note.findTitleLineEnd("single line"))
        assertEquals(-1, Note.findTitleLineEnd("a".repeat(200) + "\nbody"))
    }

    @Test
    fun stripMarkdownHeadingReturnsNonHeadingsUnchanged() {
        assertEquals("Plain text", Note.stripMarkdownHeading("Plain text"))
        assertEquals("#Heading", Note.stripMarkdownHeading("#Heading"))
    }

    @Test
    fun stripMarkdownHeadingReturnsHeadingWithoutTextUnchanged() {
        assertEquals("# ", Note.stripMarkdownHeading("# "))
    }

    @Test
    fun stripMarkdownHeadingRemovesOpeningAndClosingMarks() {
        assertEquals("Title", Note.stripMarkdownHeading("   ## Title ##"))
    }

    @Test
    fun getContentPreviewMatchesContentForSingleLineNote() {
        val note = Note("test")
        note.content = "only line"
        assertEquals("only line", note.title)
        assertEquals("only line", note.contentPreview)
    }

    @Test
    fun publishedUrlIsPrefixedWithSimplenotePublishDomain() {
        val note = Note("test")
        note.setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
        assertEquals("http://simp.ly/p/abc123", note.publishedUrl)
    }

    @Test
    fun fromContentSetsContentAndCurrentDates() {
        val notesBucket: Bucket<Note> = mock()
        whenever(notesBucket.newObject()).thenReturn(Note("imported"))

        val note = Note.fromContent(notesBucket, "imported content")

        assertEquals("imported content", note.content)
        assertTrue(Math.abs(note.creationDate.timeInMillis - System.currentTimeMillis()) < 60_000)
        assertEquals(note.creationDate.timeInMillis, note.modificationDate.timeInMillis)
    }

    @Test
    fun fromExportedJsonParsesAllFields() {
        val notesBucket: Bucket<Note> = mock()
        whenever(notesBucket.newObject()).thenReturn(Note("imported"))
        val noteJson = JSONObject()
            .put("content", "exported content")
            .put("creationDate", "2013-09-12T20:47:03.000Z")
            .put("lastModified", "2013-09-12T20:47:04.000Z")
            .put("tags", JSONArray(listOf("tag1", "tag2")))
            .put("pinned", true)
            .put("markdown", true)

        val note = Note.fromExportedJson(notesBucket, noteJson)

        assertEquals("exported content", note.content)
        assertEquals("2013-09-12T20:47:03.000Z", note.creationDateString)
        assertEquals("2013-09-12T20:47:04.000Z", note.modificationDateString)
        assertEquals(listOf("tag1", "tag2"), note.tags)
        assertTrue(note.isPinned)
        assertTrue(note.isMarkdownEnabled)
    }

    @Test
    fun fromExportedJsonFallsBackToDefaultsForMissingFields() {
        val notesBucket: Bucket<Note> = mock()
        whenever(notesBucket.newObject()).thenReturn(Note("imported"))

        val note = Note.fromExportedJson(notesBucket, JSONObject())

        assertEquals("", note.content)
        assertTrue(note.tags.isEmpty())
        assertFalse(note.isPinned)
        assertFalse(note.isMarkdownEnabled)
        assertTrue(Math.abs(note.creationDate.timeInMillis - System.currentTimeMillis()) < 60_000)
    }

    @Test
    fun allQueryExcludesDeletedNotes() {
        val (bucket, query) = mockedQuery()
        Note.all(bucket)
        verify(query).where(Note.DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
    }

    @Test
    fun allDeletedQuerySelectsOnlyDeletedNotes() {
        val (bucket, query) = mockedQuery()
        Note.allDeleted(bucket)
        verify(query).where(Note.DELETED_PROPERTY, ComparisonType.EQUAL_TO, true)
    }

    @Test
    fun searchQueryMatchesContentSubstringAndExcludesDeleted() {
        val (bucket, query) = mockedQuery()
        Note.search(bucket, "needle")
        verify(query).where(Note.DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
        verify(query).where(Note.CONTENT_PROPERTY, ComparisonType.LIKE, "%needle%")
    }

    @Test
    fun allWithNoTagQueryMatchesNullTags() {
        val (bucket, query) = mockedQuery()
        Note.allWithNoTag(bucket)
        verify(query).where(Note.DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
        verify(query).where(Note.TAGS_PROPERTY, ComparisonType.EQUAL_TO, null)
    }

    private fun mockedQuery(): Pair<Bucket<Note>, Query<Note>> {
        val bucket: Bucket<Note> = mock()
        val query: Query<Note> = mock()
        whenever(bucket.query()).thenReturn(query)
        whenever(query.where(any(), any(), any())).thenReturn(query)
        whenever(query.where(any(), any(), isNull())).thenReturn(query)
        return bucket to query
    }
}
