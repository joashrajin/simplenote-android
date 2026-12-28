package com.automattic.simplenote.models

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema.Index
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Query
import com.simperium.client.User
import org.json.JSONArray
import org.json.JSONObject
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.util.concurrent.Executor

/** Notes in Simperium's own store, in a database file, and what the app's queries give for them. */
class StoredNotes(autoVacuum: Int = 1) {
    private val context: Application = ApplicationProvider.getApplicationContext()
    val database: SQLiteDatabase = context.openOrCreateDatabase("stored-notes", 0, null).apply {
        execSQL("PRAGMA auto_vacuum = $autoVacuum")
        // Takes effect on a file that already has a page only after this.
        execSQL("VACUUM")
    }
    private val schema = Note.Schema()
    private val store = PersistentStore(database).createStore(Note.BUCKET_NAME, schema)
    private val ghosts = mock<GhostStorageProvider> {
        on { getGhost(any(), any()) } doAnswer { Ghost(it.getArgument<String>(1)) }
    }
    val bucket: Bucket<Note> =
        Bucket(Executor { it.run() }, Note.BUCKET_NAME, schema, User(), store, ghosts).also(store::prepare)

    fun save(key: String, properties: JSONObject, rows: (Note) -> List<Index> = schema::indexesFor) {
        val note = schema.buildWithDefaults(key, JSONObject(properties.toString()))
        note.bucket = bucket
        store.save(note, key, "${note.diffableValue}", rows(note).toMutableList())
    }

    /** The reindex that each start of the app begins, but run here and now. */
    fun reindex() = database.rawQuery("SELECT key FROM objects ORDER BY rowid", null).use { it.strings() }
        .forEach { key -> save(key, JSONObject(data(key))) }

    /** Each save writes the note's text again, as the reindex does. */
    fun pileUp(words: Int = 0) = repeat(600) { save ->
        val properties = properties(save % 60)
        val more = (0 until words).joinToString(" ") { "word${save}x$it" }
        properties.put(Note.CONTENT_PROPERTY, "${properties.getString(Note.CONTENT_PROPERTY)} $more")
        save("note${save % 60}", properties)
    }

    fun data(key: String): String =
        database.rawQuery("SELECT data FROM objects WHERE key = ?", arrayOf(key)).use { it.strings().single() }

    /** Notes with ties in every order: the same dates, the same text, and several tags. */
    fun addNotes(count: Int, rows: (Note) -> List<Index> = schema::indexesFor) {
        for (i in 0 until count) {
            save("note$i", properties(i), rows)
        }
    }

    fun properties(i: Int): JSONObject {
        val tags = JSONArray()
        if (i % 3 == 0) tags.put("work")
        if (i % 4 == 0) tags.put("Home")
        if (i % 7 == 0) tags.put("friend@example.com")
        val systemTags = JSONArray()
        if (i % 5 == 0) systemTags.put("pinned")
        if (i % 6 == 0) systemTags.put("markdown")
        if (i % 8 == 0) systemTags.put("published")
        val link = if (i % 9 == 0) " [link](simplenote://note/note1)" else ""
        val title = listOf("Alpha", "beta", "Ärger", "Same title", "заметка", "📝 list")[i % 6]
        return JSONObject()
            .put(Note.CONTENT_PROPERTY, "$title ${i / 12}\nshared words apple$link number ${i / 2}")
            .put(Note.TAGS_PROPERTY, tags)
            .put(Note.SYSTEM_TAGS_PROPERTY, systemTags)
            .put(Note.DELETED_PROPERTY, i % 11 == 0)
            .put(Note.CREATION_DATE_PROPERTY, 1_600_000_000 + i % 10)
            .put(Note.MODIFICATION_DATE_PROPERTY, 1_700_000_000 + i % 13)
            .put(Note.PUBLISH_URL_PROPERTY, if (i % 8 == 0) "abc$i" else "")
            .put(Note.SHARE_URL_PROPERTY, "")
    }

    /** The rows of each list, search, link and tag query of the app, in their order. */
    fun results(): Map<String, List<String>> {
        val results = LinkedHashMap<String, List<String>>()
        val filters = listOf(NoteFilter.AllNotes, NoteFilter.Trash, NoteFilter.Untagged, NoteFilter.InTag("work"))
        val searches = listOf(null, "apple", "apple tag:work", "tag:Ho", "number 1")
        val builder = SearchQueryBuilder()
        for (filter in filters) {
            for (sort in SortOrder.values()) {
                for (pinnedFirst in listOf(true, false)) {
                    for (search in searches) {
                        val request = NoteSearchRequest(filter, search, sort, pinnedFirst, isLastTagPrefix = true)
                        results["$request"] = rows(builder.build(bucket, request))
                    }
                }
            }
        }
        results["suggestions"] = rows(
            bucket.query()
                .include(Note.PINNED_INDEX_NAME)
                .include(Note.TITLE_INDEX_NAME)
                .where(Note.DELETED_PROPERTY, Query.ComparisonType.NOT_EQUAL_TO, true)
                .where(Note.TITLE_INDEX_NAME, Query.ComparisonType.LIKE, "%a%")
                .order(Note.PINNED_INDEX_NAME, Query.SortType.DESCENDING)
                .order(Note.MODIFIED_INDEX_NAME, Query.SortType.DESCENDING)
                .limit(SUGGESTIONS_LIMIT)
        )
        results["links to a note"] = rows(Note.search(bucket, "simplenote://note/note1"))
        results["trash count"] = listOf("${Note.allDeleted(bucket).count()}")
        results["tag counts"] = tagCounts("")
        // As SimperiumTagsRepository asks, which leaves out the trash for suggestions.
        results["tag counts outside the trash"] = tagCounts(
            "AND key NOT IN (SELECT key FROM indexes WHERE bucket = 'note' AND name = 'deleted' AND value = 1) "
        )
        return results
    }

    private fun tagCounts(condition: String): List<String> = database.rawQuery(
        "SELECT value, COUNT(DISTINCT key) FROM indexes WHERE bucket = 'note' AND name = 'tags' " +
            "AND key IN (SELECT key FROM objects WHERE bucket = 'note') ${condition}GROUP BY value",
        null,
    ).use { cursor -> cursor.allRows() }

    private fun rows(query: Query<Note>): List<String> = query.execute().use { cursor -> cursor.allRows() }

    private fun Cursor.allRows(): List<String> = buildList {
        while (moveToNext()) {
            add((0 until columnCount).filterNot { getColumnName(it) == "_id" }.joinToString("|") { "${getString(it)}" })
        }
    }

    private fun Cursor.strings(): List<String> = buildList { while (moveToNext()) add(getString(0)) }

    fun long(sql: String): Long = database.rawQuery(sql, null).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private companion object {
        const val SUGGESTIONS_LIMIT = 20
    }
}
