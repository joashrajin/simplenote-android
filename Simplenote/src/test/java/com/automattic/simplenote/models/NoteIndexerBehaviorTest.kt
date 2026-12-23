package com.automattic.simplenote.models

import com.simperium.client.BucketSchema.Index
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteIndexerBehaviorTest {
    private val indexer = NoteIndexer()

    @Test
    fun indexIncludesPinnedTitleAndContentPreview() {
        val note = Note("note-key")
        note.content = "First Line Title\nSecond line preview"
        note.isPinned = true

        val indexes = indexer.index(note).associate { it.name to it.value }

        assertEquals(true, indexes[Note.PINNED_INDEX_NAME])
        assertEquals(note.title, indexes[Note.TITLE_INDEX_NAME])
        assertEquals(note.contentPreview, indexes[Note.CONTENT_PREVIEW_INDEX_NAME])
    }

    @Test
    fun indexIncludesUnpinnedFalseFlag() {
        val note = Note("note-key")
        note.isPinned = false

        val indexes: List<Index> = indexer.index(note)
        val pinnedIndex = indexes.first { it.name == Note.PINNED_INDEX_NAME }

        assertEquals(false, pinnedIndex.value)
    }

    @Test
    fun indexIncludesMetadataFlagsWhenEnabled() {
        val note = Note("note-key")
        note.setTagString("work collaborator@example.com")
        note.setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
        note.isPublished = true
        note.isMarkdownEnabled = true
        note.isPreviewEnabled = true

        val indexes = indexer.index(note).associate { it.name to it.value }

        assertEquals(true, indexes[Note.HAS_COLLABORATORS_INDEX_NAME])
        assertEquals(Note.PUBLISHED_INDEX_PUBLISHED, indexes[Note.PUBLISHED_INDEX_NAME])
        assertEquals(true, indexes[Note.MARKDOWN_INDEX_NAME])
        assertEquals(true, indexes[Note.PREVIEW_INDEX_NAME])
    }

    @Test
    fun indexIncludesMetadataFlagsWhenDisabled() {
        val note = Note("note-key")
        note.setTagString("work personal")

        val indexes = indexer.index(note).associate { it.name to it.value }

        assertEquals(false, indexes[Note.HAS_COLLABORATORS_INDEX_NAME])
        assertEquals(Note.PUBLISHED_INDEX_NONE, indexes[Note.PUBLISHED_INDEX_NAME])
        assertEquals(false, indexes[Note.MARKDOWN_INDEX_NAME])
        assertEquals(false, indexes[Note.PREVIEW_INDEX_NAME])
    }

    @Test
    fun publishedIndexTellsAPublishedNoteFromALinkWithoutTheTag() {
        val tagOnly = Note("tag-only").apply { isPublished = true }
        val urlOnly = Note("url-only").apply { setProperty(Note.PUBLISH_URL_PROPERTY, "abc123") }

        val tagOnlyIndexes = indexer.index(tagOnly).associate { it.name to it.value }
        val urlOnlyIndexes = indexer.index(urlOnly).associate { it.name to it.value }

        assertEquals(Note.PUBLISHED_INDEX_NONE, tagOnlyIndexes[Note.PUBLISHED_INDEX_NAME])
        assertEquals(Note.PUBLISHED_INDEX_LINK_ONLY, urlOnlyIndexes[Note.PUBLISHED_INDEX_NAME])
    }
}
