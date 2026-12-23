package com.automattic.simplenote.models

import com.simperium.client.BucketSchema.Index
import com.simperium.client.BucketSchema.Indexer

class NoteIndexer : Indexer<Note> {
    override fun index(note: Note): List<Index> =
        listOf(
            Index(Note.PINNED_INDEX_NAME, note.isPinned),
            Index(Note.CONTENT_PREVIEW_INDEX_NAME, note.contentPreview),
            Index(Note.TITLE_INDEX_NAME, note.title),
            Index(
                Note.MODIFIED_INDEX_NAME,
                getDateIndex(note, Note.MODIFICATION_DATE_PROPERTY, Note.CREATION_DATE_PROPERTY)
            ),
            Index(
                Note.CREATED_INDEX_NAME,
                getDateIndex(note, Note.CREATION_DATE_PROPERTY, Note.MODIFICATION_DATE_PROPERTY)
            ),
            Index(Note.HAS_COLLABORATORS_INDEX_NAME, note.hasCollaborators()),
            Index(Note.PUBLISHED_INDEX_NAME, publishedState(note)),
            Index(Note.MARKDOWN_INDEX_NAME, note.isMarkdownEnabled),
            Index(Note.PREVIEW_INDEX_NAME, note.isPreviewEnabled),
        )

    private fun publishedState(note: Note): Int = when {
        note.isPublished -> Note.PUBLISHED_INDEX_PUBLISHED
        note.publishedUrl.isNotEmpty() -> Note.PUBLISHED_INDEX_LINK_ONLY
        else -> Note.PUBLISHED_INDEX_NONE
    }

    private fun getDateIndex(note: Note, primaryProperty: String, fallbackProperty: String): Long {
        val date = (note.getProperty(primaryProperty) as? Number)
            ?: (note.getProperty(fallbackProperty) as? Number)
            ?: return 0L
        return Note.numberToDateMillis(date)
    }
}
