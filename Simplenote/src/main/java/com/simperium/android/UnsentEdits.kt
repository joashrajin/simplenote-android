package com.simperium.android

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.automattic.simplenote.utils.AppLog

/**
 * The edits made here that may not be in Simperium's queue of changes. Simperium stores an edit and then queues it in
 * another commit, so a process that dies between the two leaves a note that is sent only if it is edited again.
 *
 * An edit is marked before it is stored, with the version of the synced copy it was made from, and a trigger drops the
 * mark once a change of the note is queued. A mark that a start of the app finds is queued, unless that is not the
 * version of the synced copy any more: the stored note could then lack what the server has, and sending it would undo
 * that. Rows that differ from their synced copy without a mark are left alone, as the difference doesn't tell which of
 * the two is newer.
 */
internal class UnsentEdits(private val database: SQLiteDatabase) {
    @Volatile
    private var isMade = false

    /**
     * Before [key] is stored by a save that was made from [version] of its synced copy. That can be behind the stored
     * copy, if a change from another device has arrived while the save waited.
     */
    fun mark(bucketName: String, key: String, version: Int) {
        attempt {
            database.execSQL(
                "INSERT OR REPLACE INTO $TABLE (bucket, key, version) " +
                    "SELECT bucketName, simperiumKey, ? FROM ghosts WHERE bucketName = ? AND simperiumKey = ?",
                arrayOf<Any>(version, bucketName, key),
            )
        }
    }

    /** Queues what was marked and never queued. Only before the bucket's channel reads the queue. */
    fun queue(bucketName: String) {
        attempt {
            database.execSQL(
                "CREATE TRIGGER IF NOT EXISTS edit_queued AFTER INSERT ON ${QueueSerializer.TABLE_NAME} " +
                    "BEGIN DELETE FROM $TABLE WHERE bucket = new.bucket AND key = new.key; END",
            )
            if (!hasMarks(bucketName)) return@attempt

            database.beginTransaction()
            try {
                val keys = unsent(bucketName)
                keys.forEach {
                    database.execSQL(
                        "INSERT INTO ${QueueSerializer.TABLE_NAME} (bucket, key, status, operation, ccid) " +
                            "VALUES (?, ?, 'Q', 'M', lower(hex(randomblob(16))))",
                        arrayOf(bucketName, it),
                    )
                }
                // The rest are notes that are gone, have a change waiting, or must not be sent.
                delete(bucketName)
                database.setTransactionSuccessful()
                if (keys.isNotEmpty()) {
                    AppLog.add(AppLog.Type.SYNC, "Queued ${keys.size} edits that were stored and not queued")
                }
            } finally {
                database.endTransaction()
            }
        }
    }

    fun clear(bucketName: String) {
        attempt { delete(bucketName) }
    }

    private fun delete(bucketName: String) {
        database.delete(TABLE, "bucket = ?", arrayOf(bucketName))
    }

    private fun hasMarks(bucketName: String) =
        database.rawQuery("SELECT 1 FROM $TABLE WHERE bucket = ? LIMIT 1", arrayOf(bucketName)).use { it.moveToFirst() }

    private fun unsent(bucketName: String): List<String> {
        var query = "SELECT e.key FROM $TABLE AS e " +
            "JOIN ghosts AS g ON g.bucketName = e.bucket AND g.simperiumKey = e.key AND g.version = e.version " +
            "WHERE e.bucket = ? " +
            "AND EXISTS (SELECT 1 FROM objects AS o WHERE o.bucket = e.bucket AND o.key = e.key) " +
            // A change that is queued sends the note as it is then, and a queued deletion must stay the last.
            "AND NOT EXISTS (SELECT 1 FROM ${QueueSerializer.TABLE_NAME} AS q " +
            "WHERE q.bucket = e.bucket AND q.key = e.key AND (q.status = 'Q' OR q.operation = '-'))"
        // The synced copy was stored and the row never got it: see UnwrittenRows.
        if (hasTable("unwritten_rows")) {
            query += " AND NOT EXISTS (SELECT 1 FROM unwritten_rows AS u WHERE u.bucket = e.bucket AND u.key = e.key)"
        }

        return database.rawQuery(query, arrayOf(bucketName)).use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
    }

    private fun hasTable(name: String) = database.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
        arrayOf(name),
    ).use { it.moveToFirst() }

    private fun attempt(action: () -> Unit) {
        try {
            if (!isMade) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS $TABLE " +
                        "(bucket TEXT NOT NULL, key TEXT NOT NULL, version INTEGER NOT NULL, " +
                        "PRIMARY KEY (bucket, key))",
                )
                isMade = true
            }
            action()
        } catch (exception: SQLiteException) {
            AppLog.add(AppLog.Type.SYNC, "Record of unsent edits failed: ${exception.javaClass.simpleName}")
        }
    }

    internal companion object {
        const val TABLE = "unsent_edits"
    }
}
