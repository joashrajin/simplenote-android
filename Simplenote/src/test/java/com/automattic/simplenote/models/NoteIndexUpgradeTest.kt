package com.automattic.simplenote.models

import android.app.Application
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
import com.simperium.client.User
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** Notes stored by the released index, which lacks the metadata columns the list now reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteIndexUpgradeTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun theReindexAtLaunchFillsTheNewColumns() {
        val database = SQLiteDatabase.create(null)
        val schema = Note.Schema()
        val store = PersistentStore(database).createStore("note", schema)
        val ghosts = mock<GhostStorageProvider> {
            on { getGhost(any(), any()) } doAnswer { Ghost(it.getArgument<String>(1)) }
        }
        val bucket = Bucket(Executor { it.run() }, "note", schema, User(), store, ghosts)
        store.prepare(bucket)
        val note = Note("old-note", JSONObject().put(Note.CONTENT_PROPERTY, "Title\nBody"))
        note.bucket = bucket
        store.save(note, note.simperiumKey, "${note.diffableValue}", schema.indexesFor(note).releasedOnly())
        assertEquals(0, database.metadataRows())

        store.prepare(bucket)

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && database.metadataRows() < NEW_COLUMNS.size) Thread.sleep(50)
        val request = NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, pinnedFirst = true)
        SearchQueryBuilder().build(bucket, request).execute().use { cursor ->
            cursor.moveToFirst()
            NEW_COLUMNS.forEach { assertFalse(it, cursor.isNull(cursor.getColumnIndexOrThrow(it))) }
        }
    }

    private fun List<Index>.releasedOnly() = filterNot { it.name in NEW_COLUMNS }

    private fun SQLiteDatabase.metadataRows(): Int = rawQuery(
        "SELECT count(*) FROM indexes WHERE name IN (${NEW_COLUMNS.joinToString { "'$it'" }})",
        null,
    ).use {
        it.moveToFirst()
        it.getInt(0)
    }

    private companion object {
        val NEW_COLUMNS = listOf(
            Note.HAS_COLLABORATORS_INDEX_NAME,
            Note.PUBLISHED_INDEX_NAME,
            Note.MARKDOWN_INDEX_NAME,
            Note.PREVIEW_INDEX_NAME,
        )
    }
}
