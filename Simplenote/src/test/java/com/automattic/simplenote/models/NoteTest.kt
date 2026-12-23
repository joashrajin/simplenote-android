package com.automattic.simplenote.models

import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import java.util.Calendar

class NoteTest {

    private lateinit var note: Note
    @Suppress("UNCHECKED_CAST")
    private val mockBucket: Bucket<Note> = Mockito.mock(Bucket::class.java) as Bucket<Note>

    @Before
    fun setUp() {
        note = Note(KEY)
    }

    @Test
    fun testKey() {
        assertEquals(KEY, note.simperiumKey)
    }

    @Test
    fun testTagString() {
        note.setTagString(" one two three  four ")
        assertEquals(tagList("one", "two", "three", "four"), note.tags)
        assertEquals("one two three four", note.tagString.toString())
    }

    @Test
    fun testTagStringNull() {
        note.tags = tagList("one", "two", "three")
        note.setTagString(null)
        assertEquals(emptyList<String>(), note.tags)
    }

    @Test
    fun testTagStringWithSingleCharacterTag() {
        note.setTagString("a")
        assertEquals(tagList("a"), note.tags)

        note.setTagString("家")
        assertEquals(tagList("家"), note.tags)
    }

    @Test
    fun testTagStringWithOnlyASpaceHasNoTags() {
        note.setTagString(" ")
        assertEquals(emptyList<String>(), note.tags)

        note.setTagString("")
        assertEquals(emptyList<String>(), note.tags)
    }

    @Test
    fun testRemoveDupsFromTagString() {
        note.setTagString(" one two tWo three two four ")
        assertEquals(tagList("one", "two", "three", "four"), note.tags)
        assertEquals("one two three four", note.tagString.toString())
    }

    @Test
    fun testParseTitleAndPreview() {
        note.content = CONTENT
        assertEquals(CONTENT_TITLE, note.title)
        assertEquals(CONTENT_PREVIEW, note.contentPreview)
    }

    // Search offsets are counted from the start of the content, so the title must keep what java.lang.String.trim kept.
    @Test
    fun testTitleKeepsALeadingIdeographicSpace() {
        note.content = "\u3000\u6771\u4eac \u306e \u5929\u6c17\n\u660e\u65e5 \u3082 \u6771\u4eac"
        assertEquals("\u3000\u6771\u4eac \u306e \u5929\u6c17", note.title)
    }

    @Test
    fun testTitleKeepsALeadingNoBreakSpace() {
        note.content = "\u00a0Milk\nbread and milk"
        assertEquals("\u00a0Milk", note.title)
    }

    // Widgets and the WordPress post show this below the title, so both have to split at the same line.
    @Test
    fun testContentAfterTitleLineStartsAfterATitleThatIsOnlyANoBreakSpace() {
        note.content = "\u00a0\nShopping\nmilk"
        assertEquals("\u00a0", note.title)
        assertEquals("\nShopping\nmilk", note.contentAfterTitleLine)
    }

    @Test
    fun testParseTitleAndPreviewStripsMarkdownHeadingLevelOne() {
        note.isMarkdownEnabled = true
        note.content = "# Heading\nbody text"
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewStripsMarkdownHeadingWithMultipleSpaces() {
        note.isMarkdownEnabled = true
        note.content = "#   Heading\nbody text"
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewStripsMarkdownHeadingLevelSix() {
        note.isMarkdownEnabled = true
        note.content = "###### Heading\nbody text"
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewKeepsMarkdownHeadingLevelSevenUnstripped() {
        note.isMarkdownEnabled = true
        note.content = "####### Heading\nbody text"
        assertEquals("####### Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewKeepsHashtagWhenMarkdownDisabled() {
        note.isMarkdownEnabled = false
        note.content = "# Heading\nbody text"
        assertEquals("# Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewKeepsHashtagWithoutSpace() {
        note.isMarkdownEnabled = true
        note.content = "#Heading\nbody text"
        assertEquals("#Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewStripsMarkdownHeadingFromSingleLineNote() {
        note.isMarkdownEnabled = true
        note.content = "# Heading"
        assertEquals("Heading", note.title)
        assertEquals("Heading", note.contentPreview)
    }

    @Test
    fun testParseTitleAndPreviewUpdatesWhenMarkdownEnabledAfterTitleRead() {
        note.isMarkdownEnabled = false
        note.content = "# Heading\nbody text"
        assertEquals("# Heading", note.title)

        note.isMarkdownEnabled = true
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewStripsClosingHashes() {
        note.isMarkdownEnabled = true
        note.content = "# Heading #\nbody text"
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewStripsClosingHashesLevelTwo() {
        note.isMarkdownEnabled = true
        note.content = "## Heading ##\nbody text"
        assertEquals("Heading", note.title)
    }

    @Test
    fun testParseTitleAndPreviewKeepsHashWithoutPrecedingSpace() {
        note.isMarkdownEnabled = true
        note.content = "# C#\nbody text"
        assertEquals("C#", note.title)
    }

    @Test
    fun testGetContentAfterTitleLineReturnsBodyAfterTitle() {
        note.content = "# Heading\nbody text"
        assertEquals("\nbody text", note.contentAfterTitleLine)
    }

    @Test
    fun testGetContentAfterTitleLineReturnsEmptyForSingleLineNote() {
        note.content = "# Heading"
        assertEquals("", note.contentAfterTitleLine)
    }

    @Test
    fun testGetContentAfterTitleLineKeepsRepeatedTitleTextInBody() {
        note.content = "# Todo\n- Todo item"
        assertEquals("\n- Todo item", note.contentAfterTitleLine)
    }

    @Test
    fun testNoteDoesHaveTag() {
        val tag = Tag("tag")
        tag.name = "Tag"
        note.setTagString("tag tag2 tag3")
        assertEquals(true, note.hasTag(tag))
    }

    @Test
    fun testNoteDoesNotHaveTag() {
        val tag = Tag("tag")
        tag.name = "Tag"
        note.setTagString("tag2 tag3")
        assertEquals(false, note.hasTag(tag))
    }

    @Test
    fun testPinAndUnpinNote() {
        note.isPinned = true
        assertEquals(true, note.isPinned)
        note.isPinned = false
        assertEquals(false, note.isPinned)
    }

    private fun tagList(vararg tags: String): List<String> {
        return tags.toList()
    }

    @Test
    fun testGetContent() {
        note.content = CONTENT
        assertEquals(CONTENT, note.content)
    }

    @Test
    fun testEnabledAndDisabledPreview() {
        note.isPreviewEnabled = true
        assertEquals(true, note.isPreviewEnabled)
        note.isPreviewEnabled = false
        assertEquals(false, note.isPreviewEnabled)
    }

    @Test
    fun testEnabledAndDisabledMarkdown() {
        note.isMarkdownEnabled = true
        assertEquals(true, note.isMarkdownEnabled)
        note.isMarkdownEnabled = false
        assertEquals(false, note.isMarkdownEnabled)
    }

    @Test
    fun testDeletedAndUndeletedNote() {
        note.isDeleted = true
        assertEquals(true, note.isDeleted)
        note.isDeleted = false
        assertEquals(false, note.isDeleted)
    }

    @Test
    fun testNoteHasChanges() {
        val tag = "tag"
        val isPinned = true
        val isMarkdownEnabled = true
        val isPreviewEnabled = true

        val testNote = Note("note-test")
        testNote.content = CONTENT
        testNote.setTagString(tag)
        testNote.isPinned = isPinned
        testNote.isMarkdownEnabled = isMarkdownEnabled
        testNote.isPreviewEnabled = isPreviewEnabled

        assertEquals(false, testNote.hasChanges(CONTENT, isPinned, isMarkdownEnabled, isPreviewEnabled))

        testNote.content = "New content"
        testNote.setTagString("New tag")
        testNote.isPinned = false
        testNote.isMarkdownEnabled = false
        testNote.isPreviewEnabled = false

        assertEquals(true, testNote.hasChanges(CONTENT, isPinned, isMarkdownEnabled, isPreviewEnabled))
    }

    @Test
    fun testAddTag() {
        val initialTags = mutableListOf("tag1", "tag2")

        val testNote = Note("note-test")
        testNote.content = CONTENT
        testNote.tags = initialTags
        testNote.bucket = mockBucket

        testNote.addTag("tag3")

        val expectedTags = listOf("tag1", "tag2", "tag3")

        assertEquals(expectedTags, testNote.tags)
    }

    @Test
    fun testAddSameCanonicalTagDoesNotDuplicateTag() {
        val initialTags = mutableListOf("tag1", "tag2")

        val testNote = Note("note-test")
        testNote.content = CONTENT
        testNote.tags = initialTags
        testNote.bucket = mockBucket

        testNote.addTag("TAG2")

        assertEquals(initialTags, testNote.tags)
    }

    @Test
    fun testRemoveTag() {
        val initialTags = mutableListOf("tag1", "tag2")

        val testNote = Note("note-test")
        testNote.content = CONTENT
        testNote.tags = initialTags
        testNote.bucket = mockBucket

        testNote.removeTag("tag2")

        val expectedTags = listOf("tag1")

        assertEquals(expectedTags, testNote.tags)
    }

    @Test
    fun removingATagDatesTheNoteUnlessItIsInTheTrash() {
        for (isTrashed in listOf(false, true)) {
            val testNote = Note("note-test")
            testNote.tags = listOf("tag1", "tag2")
            testNote.isDeleted = isTrashed
            testNote.modificationDate = Calendar.getInstance().apply { timeInMillis = 1_000 }
            testNote.bucket = mockBucket

            testNote.removeTag("tag2")

            assertEquals(listOf("tag1"), testNote.tags)
            assertEquals(isTrashed, testNote.modificationDate.timeInMillis == 1_000L)
        }
    }

    @Test
    fun testRemoveTagSameCanonicalName() {
        val initialTags = mutableListOf("tag1", "tag2")

        val testNote = Note("note-test")
        testNote.content = CONTENT
        testNote.tags = initialTags
        testNote.bucket = mockBucket

        testNote.removeTag("TAG2")

        val expectedTags = listOf("tag1")

        assertEquals(expectedTags, testNote.tags)
    }

    @Test
    fun testHasCollaboratorsScansTagsDirectly() {
        assertEquals(false, note.hasCollaborators())

        note.setTagString("work personal")
        assertEquals(false, note.hasCollaborators())

        note.setTagString("work teammate@example.com")
        assertEquals(true, note.hasCollaborators())
    }

    @Test
    fun testNumberToDateMillisHandlesSecondsAndMilliseconds() {
        assertEquals(1_379_018_823_000L, Note.numberToDateMillis(1_379_018_823L))
        assertEquals(1_500_000_000_000L, Note.numberToDateMillis(1_500_000_000_000.0))
    }

    private companion object {
        private const val CONTENT_PREVIEW = "consectetur adipisicing elit," +
            "sed do eiusmod tempor incididunt ut labore et dolore magna aliqua." +
            "Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat." +
            "Duis aute irure dolor in reprehenderit in voluptate velit esse cil."
        private const val CONTENT_TITLE = "Lorem ipsum dolor sit amet"
        private const val CONTENT = "$CONTENT_TITLE\n$CONTENT_PREVIEW"
        private const val KEY = "test"
    }
}
