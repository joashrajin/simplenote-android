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
}
