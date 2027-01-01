package com.automattic.simplenote

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log

/**
 * [text] of the note [key] that the server didn't have when a download came to replace it. [base] is what the note had
 * when it was last synced, and [note] the properties that it had with [text].
 */
internal data class Unsent(val account: String, val key: String, val text: String, val base: String, val note: String)

/**
 * Kept in Simperium's database until the download is over, and looked at again after a process died before that. Only
 * the first one of a text counts.
 *
 * Unlike [UnwrittenRows], [add] throws, as the write that would lose the text must not happen without it.
 */
internal class UnsentTexts(private val database: SQLiteDatabase) {
    @Volatile
    private var isMade = false

    /** False once [all] has found none, and until one is added. */
    @Volatile
    var mayHaveAny = true
        private set

    fun add(unsent: Unsent) {
        make()
        val values = ContentValues().apply {
            put("account", unsent.account)
            put("key", unsent.key)
            put("text", unsent.text)
            put("base", unsent.base)
            put("note", unsent.note)
        }
        database.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE)
        mayHaveAny = true
    }

    fun all(): List<Unsent> = attempt {
        mayHaveAny = false
        database.rawQuery("SELECT account, key, text, base, note FROM $TABLE", null).use { cursor ->
            List(cursor.count) {
                cursor.moveToPosition(it)
                Unsent(
                    cursor.getString(0),
                    cursor.getString(1),
                    cursor.getString(2),
                    cursor.getString(3),
                    cursor.getString(4),
                )
            }
        }.also { if (it.isNotEmpty()) mayHaveAny = true }
    }.orEmpty()

    fun remove(unsent: Unsent) {
        val where = "account = ? AND key = ? AND text = ?"
        attempt { database.delete(TABLE, where, arrayOf(unsent.account, unsent.key, unsent.text)) }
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
            "CREATE TABLE IF NOT EXISTS $TABLE (account TEXT NOT NULL, key TEXT NOT NULL, text TEXT NOT NULL, " +
                "base TEXT NOT NULL, note TEXT NOT NULL, PRIMARY KEY (account, key, text))",
        )
        isMade = true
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
    }
}
