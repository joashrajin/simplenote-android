package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.BucketSchema.Index
import com.simperium.client.BucketSchema.Indexer

class NoteCountIndexer(private val notesBucket: Bucket<Note>) : Indexer<Tag> {

    override fun index(tag: Tag): List<Index> {
        val count = Note.allInTag(notesBucket, tag.getName()).count()
        return listOf(Index(Tag.NOTE_COUNT_INDEX_NAME, count))
    }
}
