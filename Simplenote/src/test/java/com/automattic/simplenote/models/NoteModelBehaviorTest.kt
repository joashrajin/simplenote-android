package com.automattic.simplenote.models

import android.app.Application
import com.simperium.client.Bucket
import com.simperium.client.Query
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteModelBehaviorTest {

    private fun systemTags(note: Note): List<String> {
        val array = note.getSystemTags()
        return (0 until array.length()).map { array.getString(it) }
    }

    @Test
    fun publishedUrlIsEmptyWhenNoUrlCode() {
        assertEquals("", Note("k").publishedUrl)
        val note = Note("k")
        note.setProperty(Note.PUBLISH_URL_PROPERTY, "")
        assertEquals("", note.publishedUrl)
    }

    @Test
    fun isPublishedRequiresBothSystemTagAndUrl() {
        val note = Note("k")
        note.isPublished = true
        assertFalse(note.isPublished)

        note.setProperty(Note.PUBLISH_URL_PROPERTY, "abc")
        assertTrue(note.isPublished)

        note.isPublished = false
        assertFalse(note.isPublished)
        assertFalse(systemTags(note).contains(Note.PUBLISHED_TAG))
    }

    @Test
    fun urlWithoutPublishedTagIsNotPublished() {
        val note = Note("k")
        note.setProperty(Note.PUBLISH_URL_PROPERTY, "abc")
        assertFalse(note.isPublished)
    }

    @Test
    fun hasCollaboratorsDetectsEmailTags() {
        val note = Note("k")
        assertFalse(note.hasCollaborators())
        note.tags = listOf("work", "home")
        assertFalse(note.hasCollaborators())
        note.tags = listOf("work", "friend@example.com")
        assertTrue(note.hasCollaborators())
    }

    @Test
    fun systemTagsAreAddedOnceAndRemovedIndividually() {
        val note = Note("k")
        note.isPinned = true
        note.isPinned = true
        note.isPreviewEnabled = true
        note.isMarkdownEnabled = true
        assertEquals(listOf("pinned", "preview", "markdown"), systemTags(note))

        note.isPreviewEnabled = false
        assertEquals(listOf("pinned", "markdown"), systemTags(note))
        assertTrue(note.isPinned)
        assertFalse(note.isPreviewEnabled)
    }

    @Test
    fun removingAbsentSystemTagLeavesOthersUntouched() {
        val note = Note("k")
        note.isPinned = true
        note.isPinned = false
        note.isPinned = false
        assertEquals(emptyList<String>(), systemTags(note))
    }

    @Test
    fun getSystemTagsReturnsAnEmptyArrayWithoutStoringItWhenMissing() {
        val note = Note("k")
        assertNull(note.getProperty(Note.SYSTEM_TAGS_PROPERTY))
        val tags = note.getSystemTags()
        assertEquals(0, tags.length())
        assertNull(note.getProperty(Note.SYSTEM_TAGS_PROPERTY))
    }

    @Test
    fun togglingMarkdownRecomputesTitleAndPreview() {
        val note = Note("k")
        note.content = "# Heading\nbody"
        assertEquals("# Heading", note.title)
        note.isMarkdownEnabled = true
        assertEquals("Heading", note.title)
        note.isMarkdownEnabled = false
        assertEquals("# Heading", note.title)
    }

    @Test
    fun markdownSinglelinePreviewFollowsStrippedTitle() {
        val note = Note("k")
        note.isMarkdownEnabled = true
        note.content = "## Only heading ##"
        assertEquals("Only heading", note.title)
        assertEquals("Only heading", note.contentPreview)
    }

    @Test
    fun previewJoinsBodyLinesWithSpacesAndExcludesTitle() {
        val note = Note("k")
        note.content = "Title\nline one\nline two"
        assertEquals("Title", note.title)
        assertEquals("line one line two", note.contentPreview)
    }

    @Test
    fun previewCollapsesBlankLinesIntoSingleSpace() {
        val note = Note("k")
        note.content = "Title\nline one\n\nline two"
        assertEquals("line one line two", note.contentPreview)
    }

    @Test
    fun titleIsLimitedToFirstLineAndTrimmed() {
        val note = Note("k")
        note.content = "   padded title   \nrest"
        assertEquals("padded title", note.title)
    }

    @Test
    fun longContentIsTruncatedForPreview() {
        val note = Note("k")
        note.content = "x".repeat(500)
        assertEquals(299, note.title.length)
        assertEquals(299, note.contentPreview.length)
    }

    @Test
    fun longFirstLineWithoutEarlyNewlineIsWholeTitle() {
        val note = Note("k")
        note.content = "a".repeat(250) + "\nbody"
        assertEquals(255, note.title.length)
        assertEquals(note.title, note.contentPreview)
    }

    @Test
    fun settingContentInvalidatesCachedTitle() {
        val note = Note("k")
        note.content = "first"
        assertEquals("first", note.title)
        note.content = "second"
        assertEquals("second", note.title)
    }

    @Test
    fun contentAfterTitleLineStartsAtNewline() {
        val note = Note("k")
        note.content = "  Title\nbody\nmore  "
        assertEquals("\nbody\nmore", note.contentAfterTitleLine)
    }

    @Test
    fun isDeletedHandlesMissingBooleanAndNumericValues() {
        val note = Note("k")
        assertFalse(note.isDeleted)
        note.isDeleted = true
        assertTrue(note.isDeleted)
        note.setProperty(Note.DELETED_PROPERTY, 0)
        assertFalse(note.isDeleted)
        note.setProperty(Note.DELETED_PROPERTY, "yes")
        assertFalse(note.isDeleted)
    }

    @Test
    fun setTagStringSplitsOnSpacesAndDropsCaseInsensitiveDuplicates() {
        val note = Note("k")
        note.setTagString("alpha Beta ALPHA  gamma")
        assertEquals(listOf("alpha", "Beta", "gamma"), note.tags)
        assertEquals("alpha Beta gamma", note.tagString.toString())
    }

    @Test
    fun setTagStringNullClearsTags() {
        val note = Note("k")
        note.tags = listOf("a", "b")
        note.setTagString(null)
        assertEquals(emptyList<String>(), note.tags)
    }

    @Test
    fun tagsGetterSkipsBlankEntries() {
        val note = Note("k")
        note.setTags(JSONArray(listOf("a", "", "b")))
        assertEquals(listOf("a", "b"), note.tags)
    }

    @Test
    fun hasTagIsCaseInsensitiveAndAcceptsTagObjects() {
        val note = Note("k")
        note.tags = listOf("Work")
        assertTrue(note.hasTag("work"))
        assertFalse(note.hasTag("home"))
        assertTrue(note.hasTag(Tag("WORK")))
    }

    @Test
    fun addTagSavesAndUpdatesModificationDate() {
        val note = Note("k")
        note.bucket = mock<Bucket<Note>>()
        val before = Calendar.getInstance().timeInMillis / 1000 - 1
        note.addTag("one")
        assertEquals(listOf("one"), note.tags)
        assertTrue((note.getProperty(Note.MODIFICATION_DATE_PROPERTY) as Number).toLong() >= before)
        verify(note.bucket).sync(note)
    }

    @Test
    fun removeTagSavesAndDropsMatchingTag() {
        val note = Note("k")
        note.bucket = mock<Bucket<Note>>()
        note.tags = listOf("one", "two")
        note.removeTag("one")
        assertEquals(listOf("two"), note.tags)
        verify(note.bucket).sync(note)
    }

    @Test
    fun hasChangesComparesEachField() {
        val note = Note("k")
        note.content = "c"
        note.isPinned = true
        assertFalse(note.hasChanges("c", true, false, false))
        assertTrue(note.hasChanges("d", true, false, false))
        assertTrue(note.hasChanges("c", false, false, false))
        assertTrue(note.hasChanges("c", true, true, false))
        assertTrue(note.hasChanges("c", true, false, true))
    }

    @Test
    fun enableMarkdownAddsMarkdownSystemTag() {
        val note = Note("k")
        note.enableMarkdown()
        assertTrue(systemTags(note).contains(Note.MARKDOWN_TAG))
    }

    @Test
    fun creationDateStringFormatsStoredSeconds() {
        val note = Note("k")
        note.setProperty(Note.CREATION_DATE_PROPERTY, 1379018823L)
        assertEquals("2013-09-12T20:47:03.000Z", note.creationDateString)
        assertEquals(1379018823000L, note.creationDate.timeInMillis)
    }

    @Test
    fun numberToDateStringHandlesFractionalSeconds() {
        assertEquals("2013-09-12T20:47:03.500Z", Note.numberToDateString(1379018823.5))
    }

    @Test
    fun findTitleLineEndBoundaryIsExclusiveAtLimit() {
        assertEquals(199, Note.findTitleLineEnd("a".repeat(199) + "\nb"))
        assertEquals(-1, Note.findTitleLineEnd("a".repeat(200) + "\nb"))
    }

    @Test
    fun stripMarkdownHeadingAllowsUpToThreeLeadingSpaces() {
        assertEquals("Hi", Note.stripMarkdownHeading("   # Hi"))
        assertEquals("    # Hi", Note.stripMarkdownHeading("    # Hi"))
    }

    @Test
    fun allInTagQueryFiltersDeletedAndMatchesTag() {
        val query: Query<Note> = mock()
        val bucket: Bucket<Note> = mock()
        whenever(bucket.query()).thenReturn(query)
        whenever(query.where(any<String>(), any<Query.ComparisonType>(), any())).thenReturn(query)

        assertEquals(query, Note.allInTag(bucket, "work"))
        verify(query).where(Note.DELETED_PROPERTY, Query.ComparisonType.NOT_EQUAL_TO, true)
        verify(query).where(Note.TAGS_PROPERTY, Query.ComparisonType.EQUAL_TO, "work")
    }

    @Test
    fun schemaBuildsNotesAndExposesRemoteName() {
        val schema = Note.Schema()
        assertEquals("note", schema.remoteName)
        val note = schema.build("key1", JSONObject().put(Note.CONTENT_PROPERTY, "hello"))
        assertEquals("key1", note.simperiumKey)
        assertEquals("hello", note.content)
    }

    @Test
    fun schemaUpdateReplacesPropertiesAndClearsCachedTitle() {
        val schema = Note.Schema()
        val note = Note("k", JSONObject().put(Note.CONTENT_PROPERTY, "old title"))
        assertEquals("old title", note.title)

        schema.update(note, JSONObject().put(Note.CONTENT_PROPERTY, "new title"))

        assertNotNull(note.properties)
        assertEquals("new title", note.title)
        assertEquals("new title", note.contentPreview)
    }
}
