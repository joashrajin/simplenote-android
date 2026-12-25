package com.automattic.simplenote.utils

import android.database.Cursor
import android.database.CursorWrapper
import android.database.MergeCursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase

/** Rows of two queries on one database, the one [first] reads. */
class JoinedRows(val first: Cursor, rest: Cursor) : MergeCursor(arrayOf(first, rest))

/** The database a Simperium cursor reads, for what its query builder can't ask. Null for a cursor not over one. */
internal fun Cursor.database(): SQLiteDatabase? = when (this) {
    is SQLiteCursor -> database
    // Simperium's cursors wrap the database's own.
    is CursorWrapper -> wrappedCursor.database()
    is JoinedRows -> first.database()
    else -> null
}
