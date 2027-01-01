package com.automattic.simplenote

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * [text] of the note [key] that the server didn't have when a download came to replace it. [base] is what the note had
 * when it was last synced, and [note] the properties of it that a copy takes over.
 */
internal data class Unsent(
    val account: String,
    val key: String,
    val text: String,
    val base: String,
    val note: String,
    val id: Long = 0,
)

/**
 * Kept in Simperium's database until the download is over, and looked at again after a process died before that. Only
 * the first one of a text counts.
 *
 * Unlike [UnwrittenRows], [add] throws, as the write that would lose the text must not happen without it.
 */
internal class UnsentTexts(private val database: SQLiteDatabase) {
    @Volatile
    private var isMade = false

    fun add(unsent: Unsent) {
        make()
        val text = unsent.text.toByteArray()
        val values = ContentValues().apply {
            put("account", unsent.account)
            put("key", unsent.key)
            put("hash", UUID.nameUUIDFromBytes(text).toString())
            put("text", text)
            put("base", unsent.base.toByteArray())
            put("note", unsent.note.toByteArray())
        }
        database.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun ids(): List<Long> = attempt {
        database.rawQuery("SELECT rowid FROM $TABLE ORDER BY rowid", null).use { cursor ->
            List(cursor.count) {
                cursor.moveToPosition(it)
                cursor.getLong(0)
            }
        }
    }.orEmpty()

    /** One at a time, as each can be long. Null if it can't be read, which leaves the others. */
    fun read(id: Long): Unsent? = attempt {
        database.rawQuery("SELECT account, key FROM $TABLE WHERE rowid = $id", null).use {
            if (!it.moveToFirst()) return@attempt null
            Unsent(it.getString(0), it.getString(1), column(id, "text"), column(id, "base"), column(id, "note"), id)
        }
    }

    // In pieces, as a row that a cursor can't hold is one that can't be read.
    private fun column(id: Long, name: String): String {
        val bytes = ByteArrayOutputStream()
        do {
            val query = "SELECT substr($name, ${bytes.size() + 1}, $PIECE) FROM $TABLE WHERE rowid = $id"
            val piece = database.rawQuery(query, null).use { if (it.moveToFirst()) it.getBlob(0) else null }
            if (piece != null) bytes.write(piece)
        } while (piece?.size == PIECE)
        return bytes.toString(Charsets.UTF_8.name())
    }

    fun remove(unsent: Unsent) {
        attempt { database.delete(TABLE, "rowid = ${unsent.id}", null) }
    }

    /** Of a note that was deleted here. */
    fun removeAll(key: String) {
        attempt { database.delete(TABLE, "key = ?", arrayOf(key)) }
    }

    fun clear() {
        attempt { database.delete(TABLE, null, null) }
    }

    // At the first use, so that a phone without room can still start. An older app leaves the table as it is.
    private fun make() {
        if (isMade) return
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE (account TEXT NOT NULL, key TEXT NOT NULL, hash TEXT NOT NULL, " +
                "text BLOB NOT NULL, base BLOB NOT NULL, note BLOB NOT NULL, PRIMARY KEY (account, key, hash))",
        )
        // A transaction that is rolled back takes the table with it.
        isMade = !database.inTransaction()
    }

    private fun <T> attempt(action: () -> T): T? = try {
        make()
        action()
    } catch (exception: SQLiteException) {
        Log.w("UnsentTexts", "Couldn't use the record of unsent texts", exception)
        null
    }

    private companion object {
        const val TABLE = "unsent_texts"
        const val PIECE = 500_000
    }
}
