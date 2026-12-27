package com.automattic.simplenote

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException

/** Lets the database take no more pages than it has, as a full disk does. */
fun SQLiteDatabase.fill() {
    val pages = compileStatement("PRAGMA page_count").use { it.simpleQueryForLong() }
    rawQuery("PRAGMA max_page_count = $pages", null).use { it.moveToFirst() }
}

/** [fill], and takes what is free in the pages too, so that not even a small row can be added. */
fun SQLiteDatabase.fillCompletely() {
    makeRoom()
    execSQL("CREATE TABLE IF NOT EXISTS filler (data TEXT)")
    fill()

    for (size in listOf(4_000, 1_000, 200, 50, 10, 1)) {
        try {
            while (true) execSQL("INSERT INTO filler VALUES (?)", arrayOf("x".repeat(size)))
        } catch (_: SQLiteFullException) {
            // On to smaller rows.
        }
    }
}

fun SQLiteDatabase.makeRoom() {
    rawQuery("PRAGMA max_page_count = 1000000", null).use { it.moveToFirst() }
}

/** Far more than fits in what is free in the pages of a full database. */
val TOO_MUCH_TEXT = "word ".repeat(20_000)
