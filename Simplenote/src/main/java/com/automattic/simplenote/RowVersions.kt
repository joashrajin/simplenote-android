package com.automattic.simplenote

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/**
 * The version of the synced copy that the row of each entity was last written for, kept in Simperium's database. A
 * process that dies between the two leaves an older one here.
 */
internal class RowVersions(private val database: SQLiteDatabase) {
    init {
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE " +
                "(bucket TEXT NOT NULL, key TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY (bucket, key))",
        )
    }

    operator fun get(bucketName: String, key: String): Int {
        val query = "SELECT version FROM $TABLE WHERE bucket = ? AND key = ?"
        return database.rawQuery(query, arrayOf(bucketName, key)).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    operator fun set(bucketName: String, key: String, version: Int) {
        val values = ContentValues().apply {
            put("bucket", bucketName)
            put("key", key)
            put("version", version)
        }
        database.replaceOrThrow(TABLE, null, values)
    }

    fun remove(bucketName: String, key: String) {
        database.delete(TABLE, "bucket = ? AND key = ?", arrayOf(bucketName, key))
    }

    fun removeAll(bucketName: String) {
        database.delete(TABLE, "bucket = ?", arrayOf(bucketName))
    }

    private companion object {
        const val TABLE = "row_versions"
    }
}
