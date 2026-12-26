package com.automattic.simplenote

import android.database.sqlite.SQLiteDatabase

/** Lets the database take no more pages than it has, as a full disk does. */
fun SQLiteDatabase.fill() {
    val pages = compileStatement("PRAGMA page_count").use { it.simpleQueryForLong() }
    rawQuery("PRAGMA max_page_count = $pages", null).use { it.moveToFirst() }
}

fun SQLiteDatabase.makeRoom() {
    rawQuery("PRAGMA max_page_count = 1000000", null).use { it.moveToFirst() }
}

/** Far more than fits in what is free in the pages of a full database. */
val TOO_MUCH_TEXT = "word ".repeat(20_000)
