package com.automattic.simplenote.repositories

import com.automattic.simplenote.models.Note
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket

/** A search for words, read in parts: the order of all its matches first, then the rows of some of them. */
interface TextSearch {
    /** Every match, in the order of the list. */
    val keys: List<String>

    /** The rows of [keys], in any order. A note that no longer matches has none, and a note can come up twice. */
    suspend fun rows(keys: List<String>): Bucket.ObjectCursor<Note>
}

/** The database behind the notes bucket, to read it without the notes' data. Without one the bucket is queried. */
fun interface NoteSearchDatabase {
    fun statements(): SearchStatements<Note>?
}
