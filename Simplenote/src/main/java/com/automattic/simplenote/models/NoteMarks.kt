package com.automattic.simplenote.models

import android.database.Cursor
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.database

/** What the list and the widgets show about a note besides its text. */
data class NoteMarks(
    val publishedState: Int = Note.PUBLISHED_INDEX_NONE,
    val hasCollaborators: Boolean = false,
    val isMarkdownEnabled: Boolean = false,
    val isPreviewEnabled: Boolean = false,
)

/** One scan of an old index for all the cursors of one load. */
class OldIndexMarks {
    private var marks: Map<String, NoteMarks>? = null

    fun of(cursor: Cursor): Map<String, NoteMarks>? = marks ?: readOldIndexMarks(cursor)?.also { marks = it }
}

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
        // Most notes have an empty link, and of the tags only an address matters. Reading no more than needed keeps
        // the result in one cursor window, which a save can't change while it is read.
        "SELECT key, name, value FROM indexes WHERE bucket = ? AND name IN (?, ?, ?) AND value != '' " +
            "AND (name != ? OR value LIKE '%@%')",
        arrayOf(
            Note.BUCKET_NAME,
            Note.SYSTEM_TAGS_PROPERTY,
            Note.TAGS_PROPERTY,
            Note.PUBLISH_URL_PROPERTY,
            Note.TAGS_PROPERTY,
        ),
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
