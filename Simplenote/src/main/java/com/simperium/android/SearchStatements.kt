package com.simperium.android

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Query
import com.simperium.client.Syncable
import org.json.JSONObject

/**
 * The SQL that Simperium builds for a query, without each note's stored data. With it, SQLite gets through a few
 * hundred rows at a time, and runs the whole query again for each such part of a long list. A full-text search can
 * also be run in parts, which Simperium's queries can't be: the order of the matches alone, and the rows of some of
 * them. It is in Simperium's package because the builder is private to it.
 */
class SearchStatements<T : Syncable>(
    private val database: SQLiteDatabase,
    private val bucketName: String,
    private val schema: BucketSchema<T>,
) {
    @Suppress("UNCHECKED_CAST")
    private val store = PersistentStore(database).createStore(bucketName, schema) as PersistentStore.DataStore<T>
    private val fullText = "`${bucketName}_ft`"

    /** The rows of [query] in its order. */
    fun allRows(query: Query<T>, signal: CancellationSignal): Cursor =
        allRowsInternal(query, signal, null)

    /** The rows of [query] in its order, excluding the object with [excludeKey]. */
    fun allRows(query: Query<T>, signal: CancellationSignal, excludeKey: String): Cursor =
        allRowsInternal(query, signal, excludeKey)

    private fun allRowsInternal(query: Query<T>, signal: CancellationSignal, excludeKey: String?): Cursor {
        val builder = PersistentStore.QueryBuilder(store, query)
        val statement: String
        val args: Array<String>
        if (excludeKey != null) {
            val orderIndex = builder.mStatement.lastIndexOf("ORDER BY")
            statement = if (orderIndex >= 0) {
                builder.mStatement.substring(0, orderIndex) +
                    " AND objects.key != ? " +
                    builder.mStatement.substring(orderIndex)
            } else {
                builder.mStatement + " AND objects.key != ?"
            }
            args = builder.mArgs + excludeKey
        } else {
            statement = builder.mStatement
            args = builder.mArgs
        }
        val limit = if (query.hasLimit()) {
            buildString {
                append(" LIMIT ")
                append(query.limit)
                if (query.hasOffset()) {
                    append(", ")
                    append(query.offset)
                }
            }
        } else {
            ""
        }
        return database.rawQuery(columns(builder) + statement + limit, args, signal)
    }

    /** Whether a note is stored, without reading its data, which can be too long to read. */
    fun isStored(key: String): Boolean =
        database.rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf(bucketName, key))
            .use { it.moveToFirst() }

    /**
     * Up to [count] stored keys after [after], or from the start, in key order. Unlike a cursor over all of them,
     * which is read in parts, this skips no note when others are saved or deleted between two pages.
     */
    fun keys(after: String?, count: Int): List<String> {
        val args = listOfNotNull(bucketName, after)
        val following = if (after == null) "" else " AND key > ?"
        val select = "SELECT key FROM objects WHERE bucket = ?$following ORDER BY key LIMIT $count"
        return database.rawQuery(select, args.toTypedArray()).use { cursor ->
            List(cursor.count) {
                cursor.moveToPosition(it)
                cursor.getString(0)
            }
        }
    }

    /** The note as Simperium's own cursor would give it, or null if it isn't stored. */
    fun storedNote(key: String): T? = try {
        store.get(key)
    } catch (_: BucketObjectMissingException) {
        null
    }

    /** [storedNote] for data longer than a cursor window, which is read in pieces. */
    fun longNote(key: String): T? {
        // In a transaction, so that no save lands between two pieces.
        database.beginTransactionNonExclusive()
        val data = try {
            readInPieces(key).also { database.setTransactionSuccessful() }
        } finally {
            database.endTransaction()
        }
        return data?.let { schema.buildWithDefaults(key, JSONObject(it)) }
    }

    private fun readInPieces(key: String): String? {
        val data = StringBuilder()
        var start = 1
        do {
            val select = "SELECT substr(data, $start, $PIECE_CHARS) FROM objects WHERE bucket = ? AND key = ?"
            val piece = database.rawQuery(select, arrayOf(bucketName, key)).use {
                if (!it.moveToFirst()) return null
                it.getString(0)
            }
            data.append(piece)
            start += PIECE_CHARS
        } while (piece.isNotEmpty())
        return data.toString()
    }

    /** The docid of its text and the key of each match, in the query's order. A key can come up more than once. */
    fun order(query: Query<T>, signal: CancellationSignal): Cursor {
        val builder = PersistentStore.QueryBuilder(store, query)
        val select = "SELECT $fullText.docid, objects.key${fullTextFirst(builder)}"
        return database.rawQuery(select, builder.mArgs, signal)
    }

    fun rowsOfDocids(query: Query<T>, docids: List<Long>, signal: CancellationSignal): Cursor =
        rows(query, "$fullText.docid IN (${docids.joinToString()})", emptyList(), signal)

    fun rowsOfKeys(query: Query<T>, keys: List<String>, signal: CancellationSignal): Cursor =
        rows(query, "objects.key IN (${keys.joinToString { "?" }})", keys, signal)

    private fun rows(query: Query<T>, condition: String, args: List<String>, signal: CancellationSignal): Cursor {
        val builder = PersistentStore.QueryBuilder(store, query)
        // The conditions are all joined with AND, and the order comes last.
        val matches = fullTextFirst(builder).substringBeforeLast("ORDER BY")
        return database.rawQuery("${columns(builder)}$matches AND $condition", builder.mArgs + args, signal)
    }

    // Where a very long note matches, and the words around it, can be longer than a cursor window, which fails the read.
    private fun columns(builder: PersistentStore.QueryBuilder) = builder.mSelection.toString()
        .replace(DATA_COLUMN, "")
        .replace(MATCH_COLUMN) { "substr(${it.value}, 1, $MAX_MATCH_CHARS)" }

    // SQLite runs the full-text match once when it reads the text table first. Asked for some docids or keys, it
    // would otherwise start from the objects, and run the whole match again for every one of them.
    private fun fullTextFirst(builder: PersistentStore.QueryBuilder): String {
        val join = "`objects`  JOIN $fullText ON"
        val statement = builder.mStatement.toString()
        check(join in statement) { "Simperium builds its search differently" }
        return statement.replace(join, "$fullText CROSS JOIN `objects` ON")
    }

    companion object {
        // Thousands of matches. A note is also opened with them, and an intent holds less than a window.
        const val MAX_MATCH_CHARS = 100_000

        // Four bytes each at most, well within a window.
        private const val PIECE_CHARS = 200_000
        private const val DATA_COLUMN = ", objects.data as `object_data`"
        private val MATCH_COLUMN = Regex("""(offsets|snippet)\([^)]*\)""")
    }
}
