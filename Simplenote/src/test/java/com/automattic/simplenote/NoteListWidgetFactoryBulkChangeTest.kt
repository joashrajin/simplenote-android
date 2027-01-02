package com.automattic.simplenote

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The list widget over Simperium's own SQLite store, with more notes than one cursor window holds. Notes change after
 * the widget loaded its rows, as a sync with the app closed does, and the launcher asks for rows again before the
 * widget is told to reload. Until then the widget shows the rows it loaded, and it never fails to show one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteListWidgetFactoryBulkChangeTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    // Left open: Simperium's store reads it on a thread of its own a second later.
    private val fixture = NotesBucketFixture(SQLiteDatabase.create(null))
    private val repository = SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined)
    private lateinit var streams: MockedStatic<WidgetStreams>
    private lateinit var factory: NoteListWidgetFactory
    private var beforeRowRead: () -> Unit = {}

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        repeat(NOTE_COUNT) { fixture.addSyncedNote("note$it", "Note $it\n" + "x".repeat(NOTE_LENGTH)) }
        fixture.pool.holds = false
        val request = WidgetStreams.widgetListRequest(context)
        streams = mockStatic(WidgetStreams::class.java)
        streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.thenReturn(repository)
        streams.`when`<NoteSearchRequest> {
            WidgetStreams.widgetListRequest(context, limit = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES)
        }.thenReturn(request)
        streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }.thenAnswer { call ->
            when (val result = runBlocking { repository.search(call.getArgument(1)) }) {
                is NoteQueryResult.Notes -> NoteQueryResult.Notes(interceptingCursor(result.cursor), result.searchSnapshot)
                else -> result
            }
        }
        factory = NoteListWidgetFactory(context, Intent())
        factory.onDataSetChanged()
    }

    @After
    fun tearDown() {
        factory.onDestroy()
        streams.close()
    }

    @Test
    fun rowsTrashedElsewhereStillShowUntilTheWidgetReloads() {
        assertEquals(NOTE_COUNT, factory.count)
        val loaded = shownTitles()
        val trashed = loaded.take(TRASHED_COUNT)
        trashed.forEach { title -> fixture.bucket.get(keyOf(title)).apply { isDeleted = true }.save() }

        assertEquals(loaded, shownTitles())

        factory.onDataSetChanged()
        assertEquals(loaded.drop(TRASHED_COUNT), shownTitles())
    }

    @Test
    fun rowsDeletedElsewhereStillShowUntilTheWidgetReloads() {
        val loaded = shownTitles()
        loaded.take(TRASHED_COUNT).forEach { title -> fixture.bucket.get(keyOf(title)).delete() }

        assertEquals(loaded, shownTitles())

        factory.onDataSetChanged()
        assertEquals(loaded.drop(TRASHED_COUNT), shownTitles())
    }

    @Test
    fun rowsPinnedElsewhereDoNotMoveOtherRowsUntilTheWidgetReloads() {
        val loaded = shownTitles()
        val pinned = loaded.takeLast(PINNED_COUNT)
        pinned.forEach { title -> fixture.bucket.get(keyOf(title)).apply { isPinned = true }.save() }

        assertEquals(loaded, shownTitles())

        factory.onDataSetChanged()
        val reloaded = shownTitles()
        assertEquals(NOTE_COUNT, reloaded.size)
        assertEquals(pinned.toSet(), reloaded.take(PINNED_COUNT).toSet())
        assertEquals(loaded.dropLast(PINNED_COUNT), reloaded.drop(PINNED_COUNT))
    }

    @Test
    fun aReloadThatFailsKeepsTheRowsAlreadyLoaded() {
        val loaded = shownTitles()
        streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
            .thenReturn(NoteQueryResult.InvalidQuery)

        factory.onDataSetChanged()

        assertEquals(loaded, shownTitles())
    }

    @Test
    fun notesPinnedWhileTheWidgetReadsItsRowsAreReadAgain() {
        val pinned = shownTitles().takeLast(PINNED_COUNT)
        changeAtRowRead(CHANGE_AT_READ) {
            pinned.forEach { title -> fixture.bucket.get(keyOf(title)).apply { isPinned = true }.save() }
        }

        factory.onDataSetChanged()

        val fresh = freshlyQueriedTitles()
        assertEquals(pinned.toSet(), fresh.take(PINNED_COUNT).toSet())
        assertEquals(fresh, shownTitles())
    }

    @Test
    fun notesTrashedWhileTheWidgetReadsItsRowsAreReadAgain() {
        val trashed = shownTitles().take(PINNED_COUNT)
        changeAtRowRead(CHANGE_AT_READ) {
            trashed.forEach { title -> fixture.bucket.get(keyOf(title)).apply { isDeleted = true }.save() }
        }

        factory.onDataSetChanged()

        val fresh = freshlyQueriedTitles()
        assertEquals(NOTE_COUNT - PINNED_COUNT, fresh.size)
        assertEquals(fresh, shownTitles())
    }

    private fun interceptingCursor(delegate: Bucket.ObjectCursor<Note>): Bucket.ObjectCursor<Note> =
        object : Bucket.ObjectCursor<Note> by delegate {
            override fun moveToPosition(position: Int): Boolean {
                beforeRowRead()
                return delegate.moveToPosition(position)
            }
        }

    /** Runs [change] once, just before the [number]th row read from the widget's cursor. */
    private fun changeAtRowRead(number: Int, change: () -> Unit) {
        var reads = 0
        beforeRowRead = {
            if (++reads == number) {
                beforeRowRead = {}
                change()
            }
        }
    }

    /** The rows of a widget that loads them now, with nothing changing meanwhile. */
    private fun freshlyQueriedTitles(): List<String> {
        val freshFactory = NoteListWidgetFactory(context, Intent())
        freshFactory.onDataSetChanged()
        return shownTitles(freshFactory).also { freshFactory.onDestroy() }
    }

    /** The title of every row the widget says it has, read from the first row to the last. */
    private fun shownTitles(factory: NoteListWidgetFactory = this.factory): List<String> =
        List(factory.count) { position ->
            factory.getViewAt(position).apply(context, FrameLayout(context))
                .findViewById<TextView>(R.id.note_title).text.toString()
        }

    private fun keyOf(title: String) = "note" + title.removePrefix("Note ")

    companion object {
        // About a hundred of these notes fill a 2 MB cursor window, so 300 take three windows.
        private const val NOTE_COUNT = 300
        private const val NOTE_LENGTH = 20_000
        private const val TRASHED_COUNT = 200
        private const val PINNED_COUNT = 50

        // Well inside the first cursor window, so the change lands before the next window is loaded.
        private const val CHANGE_AT_READ = 10
    }
}
