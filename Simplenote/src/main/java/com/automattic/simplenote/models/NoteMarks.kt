package com.automattic.simplenote.models

import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.utils.StrUtils

/** What the list and the widgets show about a note besides its text. */
data class NoteMarks(
    val publishedState: Int = Note.PUBLISHED_INDEX_NONE,
    val hasCollaborators: Boolean = false,
    val isMarkdownEnabled: Boolean = false,
    val isPreviewEnabled: Boolean = false,
)

/**
 * The marks of the notes in [cursor]'s database, for rows whose index is from before it had columns for them, as after
 * an update until the reindex has reached a note. They are not guesses: Simperium has always indexed every property of
 * a note, and every item of its lists, under the property's name. Null for a cursor that isn't over a database.
 */
fun readOldIndexMarks(cursor: Cursor): Map<String, NoteMarks>? {
    val database = cursor.database() ?: return null
    val systemTags = HashMap<String, MutableSet<String>>()
    val linked = HashSet<String>()
    val shared = HashSet<String>()
    database.rawQuery(
        // Most notes have an empty link, which there is no need to read.
        "SELECT key, name, value FROM indexes WHERE bucket = ? AND name IN (?, ?, ?) AND value != ''",
        arrayOf(Note.BUCKET_NAME, Note.SYSTEM_TAGS_PROPERTY, Note.TAGS_PROPERTY, Note.PUBLISH_URL_PROPERTY),
    ).use { rows ->
        while (rows.moveToNext()) {
            val key = rows.getString(0)
            val value = rows.getString(2).orEmpty()
            when (rows.getString(1)) {
                Note.SYSTEM_TAGS_PROPERTY -> systemTags.getOrPut(key) { HashSet() }.add(value)
                Note.TAGS_PROPERTY -> if (StrUtils.isEmail(value)) shared.add(key)
                else -> linked.add(key)
            }
        }
    }

    return (systemTags.keys + linked + shared).associateWith { key ->
        val tags = systemTags[key].orEmpty()
        NoteMarks(
            publishedState = when {
                key !in linked -> Note.PUBLISHED_INDEX_NONE
                Note.PUBLISHED_TAG in tags -> Note.PUBLISHED_INDEX_PUBLISHED
                else -> Note.PUBLISHED_INDEX_LINK_ONLY
            },
            hasCollaborators = key in shared,
            isMarkdownEnabled = Note.MARKDOWN_TAG in tags,
            isPreviewEnabled = Note.PREVIEW_TAG in tags,
        )
    }
}

// Simperium's cursors wrap the database's own.
private fun Cursor.database(): SQLiteDatabase? = when (this) {
    is SQLiteCursor -> database
    is CursorWrapper -> wrappedCursor.database()
    else -> null
}
