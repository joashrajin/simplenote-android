package com.automattic.simplenote

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log

/**
 * The version of each synced copy that was stored for a row that is still to be written, kept in Simperium's database.
 * One that is left here shows that a process died between the two. It only counts while the copy is at that version.
 *
 * Nothing that syncs or saves stops for this record: what fails is logged, and answers are then stored as if no row
 * were behind. The table is made at the first use, so that a phone without room can still start.
 */
internal class UnwrittenRows(private val database: SQLiteDatabase) {
    @Volatile
    private var isMade = false

    operator fun get(bucketName: String, key: String): Int? = attempt {
        val query = "SELECT version FROM $TABLE WHERE bucket = ? AND key = ?"
        database.rawQuery(query, arrayOf(bucketName, key)).use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    operator fun set(bucketName: String, key: String, version: Int) {
        val values = ContentValues().apply {
            put("bucket", bucketName)
            put("key", key)
            put("version", version)
        }
        attempt { database.replaceOrThrow(TABLE, null, values) }
    }

    fun remove(bucketName: String, key: String) {
        attempt { database.delete(TABLE, "bucket = ? AND key = ?", arrayOf(bucketName, key)) }
    }

    fun removeAll(bucketName: String) {
        attempt { database.delete(TABLE, "bucket = ?", arrayOf(bucketName)) }
    }

    fun clear() {
        attempt { database.delete(TABLE, null, null) }
    }

    private fun <T> attempt(action: () -> T): T? = try {
        if (!isMade) {
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS $TABLE " +
                    "(bucket TEXT NOT NULL, key TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY (bucket, key))",
            )
            isMade = true
        }
        action()
    } catch (exception: SQLiteException) {
        Log.w("UnwrittenRows", "Couldn't use the record of unwritten rows", exception)
        null
    }

    private companion object {
        const val TABLE = "unwritten_rows"
    }
}
