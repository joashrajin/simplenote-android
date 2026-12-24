package com.automattic.simplenote.utils

import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase

/** The database a Simperium cursor reads, for what its query builder can't ask. Null for a cursor not over one. */
internal fun Cursor.database(): SQLiteDatabase? = when (this) {
    is SQLiteCursor -> database
    // Simperium's cursors wrap the database's own.
    is CursorWrapper -> wrappedCursor.database()
    else -> null
}
