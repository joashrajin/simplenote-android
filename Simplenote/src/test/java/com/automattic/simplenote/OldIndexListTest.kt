package com.automattic.simplenote

import android.content.Intent
import android.database.Cursor
import android.database.CursorWrapper
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import com.simperium.storage.StorageProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * An index stored by the released app, which lacks four columns the list shows: after an update, until the reindex
 * has reached a note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OldIndexListTest {
    private lateinit var application: Simplenote
    private lateinit var bucket: Bucket<Note>
    private lateinit var repository: SimperiumNotesRepository

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        bucket = application.mBuckets.notes
        repository = SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.IO)

        save("plain")
        save("markdown", systemTags = listOf("markdown"))
        save("preview", systemTags = listOf("markdown", "preview"))
        save("published", systemTags = listOf("published"), link = "abc")
        save("unpublished", link = "def")
        save("publishing", systemTags = listOf("published"))
        save("shared", tags = listOf("work", "someone@example.com"))
        save("tagged", tags = listOf("markdown", "preview", "published"))
        save("pinned", systemTags = listOf("pinned", "markdown"))
        save("trashed", systemTags = listOf("markdown"), isDeleted = true)
        // A note's index is written after the note, so wait for that.
        waitUntil("the notes are indexed") { newColumnRows() == NEW_COLUMN_ROWS }
    }

    @Test
    fun theListShowsTheSameFromAnOldIndexWithoutReadingANote() = runBlocking {
        val requests = listOf(
            request(NoteFilter.AllNotes),
            request(NoteFilter.Trash),
            request(NoteFilter.InTag("work")),
            request(NoteFilter.Untagged),
            NoteSearchRequest(NoteFilter.AllNotes, "Some", SortOrder.MODIFIED_DESC, pinnedFirst = true),
        )
        val current = requests.map { read(it).first }
        removeNewColumns()

        val old = requests.map { read(it) }

        assertEquals(current, old.map { it.first })
        assertEquals(List(requests.size) { 0 }, old.map { it.second })
    }

    @Test
    fun theWidgetShowsTheSameFromAnOldIndexWithoutReadingANote() {
        val current = widgetRows().first
        removeNewColumns()

        val (old, notesRead) = widgetRows()

        assertEquals(current, old)
        assertEquals(0, notesRead)
    }

    // As during the reindex: some notes have the new columns and some don't yet.
    @Test
    fun aPartlyReindexedListAndWidgetReadNoNote() = runBlocking {
        val request = request(NoteFilter.AllNotes)
        val list = read(request).first
        val widget = widgetRows().first
        assertEquals(12, removeRows("name IN $NEW_COLUMNS AND key IN ('preview', 'published', 'shared')"))

        assertEquals(list to 0, read(request))
        assertEquals(widget to 0, widgetRows())
    }

    @Test
    fun theOldRowsAreReadOnceForAList() = runBlocking {
        removeNewColumns()
        val cursor = cursor(request(NoteFilter.AllNotes))

        NoteListViewModel(repository, mock(), mock(), Dispatchers.Unconfined).readCursorItems(cursor)

        assertEquals(1, cursor.databaseLookups)
    }

    @Test
    fun aMarkdownNoteOpenedFromAnOldIndexOpensAsMarkdown() {
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        fun stored() = bucket.get("preview").diffableValue.toString()
        val before = stored()
        removeNewColumns()

        val list = Robolectric.buildActivity(NotesActivity::class.java).setup()
        fun row() = list.get().getNoteListFragment().mNotesAdapter.currentList
            .firstOrNull { it.item.simperiumKey == "preview" }
        waitUntil("the list shows the note") { row() != null }
        list.get().getNoteListFragment().onNoteClick(row()!!.item, 0)
        val open = shadowOf(list.get()).nextStartedActivityForResult.intent

        assertTrue(open.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(open.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        val editor = Robolectric.buildActivity(NoteEditorActivity::class.java, open).setup()
        waitUntil("the preview is open") { editor.get().isPreviewTabSelected() }
        editor.pause().stop().destroy()
        list.pause().stop().destroy()
        // Saves run in the background; give a wrong one time to land.
        repeat(25) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(before, stored())
    }

    @Test
    fun theListDoesNotChangeWhenTheReindexFillsTheColumns() = runBlocking {
        removeNewColumns()
        val request = request(NoteFilter.AllNotes)
        val before = read(request).first

        ReflectionHelpers.getField<StorageProvider.BucketStore<Note>>(bucket, "mStorage").prepare(bucket)
        waitUntil("the reindex is done") { newColumnRows() == NEW_COLUMN_ROWS }

        assertEquals(before, read(request).first)
    }

    private fun newColumnRows(): Int = application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
        database.rawQuery("SELECT count(*) FROM indexes WHERE name IN $NEW_COLUMNS", null).use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    private fun request(filter: NoteFilter) =
        NoteSearchRequest(filter, null, SortOrder.MODIFIED_DESC, pinnedFirst = true)

    // Counts the notes read in full.
    private class CountingCursor(private val rows: Bucket.ObjectCursor<Note>) :
        CursorWrapper(rows), Bucket.ObjectCursor<Note> {
        var notesRead = 0

        // The old rows are read from the database of the cursor underneath.
        var databaseLookups = 0

        override fun getWrappedCursor(): Cursor {
            databaseLookups++
            return super.getWrappedCursor()
        }

        override fun getSimperiumKey(): String = rows.simperiumKey

        override fun getObject(): Note {
            notesRead++
            return rows.getObject()
        }
    }

    private suspend fun cursor(request: NoteSearchRequest) =
        CountingCursor((repository.search(request) as NoteQueryResult.Notes).cursor)

    private suspend fun read(request: NoteSearchRequest): Pair<List<NoteListItem>, Int> {
        val viewModel = NoteListViewModel(repository, mock(), mock(), Dispatchers.Unconfined)
        val cursor = cursor(request)
        val items = viewModel.readCursorItems(cursor)
        assertTrue("$request found nothing", items.isNotEmpty())
        return items to cursor.notesRead
    }

    private fun widgetRows(): Pair<List<String>, Int> {
        val cursor = runBlocking { cursor(request(NoteFilter.AllNotes)) }
        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<Any> { WidgetStreams.notesRepository(application) }.thenReturn(repository)
            streams.`when`<Any> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .thenReturn(NoteQueryResult.Notes(cursor, null))
            val factory = NoteListWidgetFactory(application, Intent())
            factory.onDataSetChanged()
            val rows = ReflectionHelpers.getField<List<Any>>(factory, "rows").map { row ->
                listOf("key", "title", "isPinned", "isPublished", "isMarkdownEnabled", "isPreviewEnabled")
                    .joinToString { "$it=${ReflectionHelpers.getField<Any>(row, it)}" }
            }
            assertEquals(9, rows.size)
            return rows to cursor.notesRead
        }
    }

    private fun removeNewColumns() {
        assertEquals(NEW_COLUMN_ROWS, removeRows("name IN $NEW_COLUMNS"))
    }

    private fun removeRows(where: String): Int {
        val database = application.openOrCreateDatabase("simperium-store", 0, null)
        return database.delete("indexes", where, null).also { database.close() }
    }

    private fun save(
        key: String,
        tags: List<String> = emptyList(),
        systemTags: List<String> = emptyList(),
        link: String = "",
        isDeleted: Boolean = false,
    ) {
        val note = bucket.newObject(key)
        note.content = "Title of $key\nSome words"
        note.creationDate = Calendar.getInstance().apply { timeInMillis = NOW }
        note.modificationDate = note.creationDate
        note.properties.put(Note.TAGS_PROPERTY, JSONArray(tags))
        note.properties.put(Note.SYSTEM_TAGS_PROPERTY, JSONArray(systemTags))
        note.properties.put(Note.PUBLISH_URL_PROPERTY, link)
        note.isDeleted = isDeleted
        note.save()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    companion object {
        private const val NOW = 1_700_000_000_000L
        private const val NEW_COLUMNS = "('hasCollaborators', 'published', 'markdown', 'preview')"

        // Four for each of the ten notes.
        private const val NEW_COLUMN_ROWS = 40
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
