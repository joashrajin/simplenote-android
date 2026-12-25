package com.automattic.simplenote

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteListWidgetFactoryRemoteViewsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun defaultsAndClosedCursorReportEmptyAndNoLoadingView() {
        val factory = NoteListWidgetFactory(context, Intent())
        assertEquals(0, factory.count)
        assertEquals(0L, factory.getItemId(0))
        assertEquals(3L, factory.getItemId(3))
        assertNull(factory.loadingView)
        assertEquals(1, factory.viewTypeCount)
        assertTrue(factory.hasStableIds())
    }

    @Test
    fun getViewAtBindsNoteTitleContentStatusAndFillInIntent() {
        val note = Note("note-key-1").apply {
            content = "Widget Note Title\nBody preview text"
            isPinned = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "https://simp.ly/p/123")
            isPublished = true
            isMarkdownEnabled = true
            isPreviewEnabled = false
        }
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn 1
            on { moveToPosition(0) } doReturn true
            on { getObject() } doReturn note
        }
        val repository = mock<NotesRepository>()
        val factory = NoteListWidgetFactory(
            context,
            Intent().putExtra(NoteListWidgetFactory.EXTRA_IS_LIGHT, false),
        )

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }

        assertEquals(1, factory.count)
        val remoteViews = factory.getViewAt(0)
        val applied = remoteViews.apply(context, FrameLayout(context))
        assertEquals("Widget Note Title", applied.findViewById<TextView>(R.id.note_title).text.toString())
        assertEquals("Body preview text", applied.findViewById<TextView>(R.id.note_content).text.toString())
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_content).visibility)
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_pinned).visibility)
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_published).visibility)
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_status).visibility)

        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(PrefUtils.PREF_CONDENSED_LIST, true)
            .commit()
        // Cached from the previous onDataSetChanged(); getViewAt does not re-read SharedPreferences.
        val beforeReload = factory.getViewAt(0).apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, beforeReload.findViewById<View>(R.id.note_content).visibility)

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }
        val condensedApplied = factory.getViewAt(0).apply(context, FrameLayout(context))
        assertEquals(View.GONE, condensedApplied.findViewById<View>(R.id.note_content).visibility)
    }

    @Test
    fun getViewAtDoesNotReadSharedPreferencesPerRowAndUsesDeterministicStableIds() {
        val keys = listOf("key-alpha", "key-beta")
        val notes = keys.map { key -> Note(key).apply { content = "Title $key\nBody $key" } }
        var currentPos = -1
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn notes.size
            on { moveToPosition(anyInt()) } doAnswer { inv ->
                currentPos = inv.getArgument(0)
                currentPos in notes.indices
            }
            on { getObject() } doAnswer { notes[currentPos] }
        }
        var sharedPrefsLookups = 0
        val countingContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                sharedPrefsLookups++
                return super.getSharedPreferences(name, mode)
            }
        }
        val repository = mock<NotesRepository>()
        val factory = NoteListWidgetFactory(
            countingContext,
            Intent().putExtra(NoteListWidgetFactory.EXTRA_IS_LIGHT, true),
        )

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(countingContext) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }

        val lookupsAfterReload = sharedPrefsLookups
        factory.getViewAt(0)
        factory.getViewAt(1)
        assertEquals(
            "Expected getViewAt to perform zero SharedPreferences lookups",
            lookupsAfterReload,
            sharedPrefsLookups,
        )

        assertTrue(factory.hasStableIds())
        val alphaId = factory.getItemId(0)
        val betaId = factory.getItemId(1)
        assertEquals(NoteListWidgetFactory.stableIdForKey("key-alpha"), alphaId)
        assertEquals(NoteListWidgetFactory.stableIdForKey("key-beta"), betaId)
        assertNotEquals(alphaId, betaId)
    }

    @Test
    fun onDataSetChangedRequestsBoundedLimitAndCapsCopiedRows() {
        val totalNotes = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES + 50
        val notes = List(totalNotes) { i -> Note("note-$i").apply { content = "Title $i\nBody $i" } }
        var currentPos = -1
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn notes.size
            on { moveToPosition(anyInt()) } doAnswer { inv ->
                currentPos = inv.getArgument(0)
                currentPos in notes.indices
            }
            on { getObject() } doAnswer { notes[currentPos] }
        }
        val repository = mock<NotesRepository>()
        val requestCaptor = argumentCaptor<NoteSearchRequest>()
        val factory = NoteListWidgetFactory(context, Intent())
        val boundedRequest =
            WidgetStreams.widgetListRequest(context, limit = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES)

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteSearchRequest> {
                WidgetStreams.widgetListRequest(context, limit = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES)
            }.doReturn(boundedRequest)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))

            factory.onDataSetChanged()

            streams.verify { WidgetStreams.searchBlocking(anyOrNull(), requestCaptor.capture()) }
        }

        assertEquals(NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES, requestCaptor.firstValue.limit)
        assertEquals(NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES, factory.count)
    }

    @Test
    fun getViewAtBindsProjectedColumnsAndFillInIntentWithoutCallingGetObject() {
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn 1
            on { moveToPosition(0) } doReturn true
            on { simperiumKey } doReturn "projected-note-1"
            on { getColumnIndex(any()) } doReturn -1
            on { getColumnIndex(Note.TITLE_INDEX_NAME) } doReturn 0
            on { getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME) } doReturn 1
            on { getColumnIndex(Note.PINNED_INDEX_NAME) } doReturn 2
            on { getColumnIndex(Note.PUBLISHED_INDEX_NAME) } doReturn 3
            on { getColumnIndex(Note.MARKDOWN_INDEX_NAME) } doReturn 4
            on { getColumnIndex(Note.PREVIEW_INDEX_NAME) } doReturn 5
            on { isNull(any()) } doReturn false
            on { getString(0) } doReturn "Projected Title"
            on { getString(1) } doReturn "Projected preview body"
            on { getInt(2) } doReturn 1
            on { getInt(3) } doReturn 1
            on { getInt(4) } doReturn 1
            on { getInt(5) } doReturn 1
        }
        val repository = mock<NotesRepository>()
        val factory = NoteListWidgetFactory(
            context,
            Intent().putExtra(NoteListWidgetFactory.EXTRA_IS_LIGHT, true),
        )

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }

        val remoteViews = factory.getViewAt(0)
        verify(cursor, never()).getObject()

        val applied = remoteViews.apply(context, FrameLayout(context))
        assertEquals("Projected Title", applied.findViewById<TextView>(R.id.note_title).text.toString())
        assertEquals("Projected preview body", applied.findViewById<TextView>(R.id.note_content).text.toString())
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_pinned).visibility)
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_published).visibility)
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_status).visibility)

        val fillInIntent = extractFillInIntent(remoteViews)
        assertNotNull("Expected fill-in Intent on widget item", fillInIntent)
        assertEquals("projected-note-1", fillInIntent!!.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(fillInIntent.getBooleanExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false))
        assertTrue(fillInIntent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(fillInIntent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        @Suppress("DEPRECATION")
        assertEquals(NOTE_LIST_WIDGET_NOTE_TAPPED, fillInIntent.getSerializableExtra(KEY_LIST_WIDGET_CLICK))
    }

    @Test
    fun getViewAtFallsBackToGetObjectWhenProjectedColumnIsNull() {
        val fallbackNote = Note("legacy-widget-note").apply {
            content = "Legacy Title\nLegacy preview"
            isPinned = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "pub123")
            isPublished = true
            isMarkdownEnabled = true
            isPreviewEnabled = true
        }
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn 1
            on { moveToPosition(0) } doReturn true
            on { simperiumKey } doReturn "legacy-widget-note"
            on { getColumnIndex(any()) } doReturn -1
            on { getColumnIndex(Note.TITLE_INDEX_NAME) } doReturn 0
            on { getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME) } doReturn 1
            on { getColumnIndex(Note.PINNED_INDEX_NAME) } doReturn 2
            on { getColumnIndex(Note.PUBLISHED_INDEX_NAME) } doReturn 3
            on { getColumnIndex(Note.MARKDOWN_INDEX_NAME) } doReturn 4
            on { getColumnIndex(Note.PREVIEW_INDEX_NAME) } doReturn 5
            on { isNull(3) } doReturn true
            on { getString(0) } doReturn "Legacy Title"
            on { getString(1) } doReturn "Legacy preview"
            on { getInt(2) } doReturn 1
            on { getInt(4) } doReturn 1
            on { getInt(5) } doReturn 1
            on { getObject() } doReturn fallbackNote
        }
        val repository = mock<NotesRepository>()
        val factory = NoteListWidgetFactory(context, Intent())

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }

        val remoteViews = factory.getViewAt(0)
        verify(cursor).getObject()

        val applied = remoteViews.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, applied.findViewById<View>(R.id.note_published).visibility)
    }

    @Test
    fun aLinkWithoutTheTagDoesNotMarkTheWidgetRow() {
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { isClosed } doReturn false
            on { count } doReturn 1
            on { moveToPosition(0) } doReturn true
            on { simperiumKey } doReturn "unpublishing"
            on { getColumnIndex(any()) } doReturn -1
            on { getColumnIndex(Note.TITLE_INDEX_NAME) } doReturn 0
            on { getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME) } doReturn 1
            on { getColumnIndex(Note.PINNED_INDEX_NAME) } doReturn 2
            on { getColumnIndex(Note.PUBLISHED_INDEX_NAME) } doReturn 3
            on { getColumnIndex(Note.MARKDOWN_INDEX_NAME) } doReturn 4
            on { getColumnIndex(Note.PREVIEW_INDEX_NAME) } doReturn 5
            on { isNull(any()) } doReturn false
            on { getString(0) } doReturn "Title"
            on { getString(1) } doReturn "Preview"
            on { getInt(3) } doReturn Note.PUBLISHED_INDEX_LINK_ONLY
        }
        val repository = mock<NotesRepository>()
        val factory = NoteListWidgetFactory(context, Intent())

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.doReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .doReturn(NoteQueryResult.Notes(cursor, null))
            factory.onDataSetChanged()
        }

        val applied = factory.getViewAt(0).apply(context, FrameLayout(context))
        assertEquals(View.GONE, applied.findViewById<View>(R.id.note_published).visibility)
        assertEquals(View.GONE, applied.findViewById<View>(R.id.note_status).visibility)
    }

    private fun extractFillInIntent(remoteViews: android.widget.RemoteViews): Intent? {
        val actionsField = android.widget.RemoteViews::class.java.getDeclaredField("mActions").apply {
            isAccessible = true
        }
        val actions = actionsField.get(remoteViews) as? List<*> ?: return null
        for (action in actions) {
            if (action == null) continue
            for (field in action.javaClass.declaredFields) {
                field.isAccessible = true
                val value = field.get(action) ?: continue
                if (value is Intent) {
                    return value
                }
                if (value is android.widget.RemoteViews.RemoteResponse) {
                    for (responseField in value.javaClass.declaredFields) {
                        responseField.isAccessible = true
                        val nested = responseField.get(value)
                        if (nested is Intent) {
                            return nested
                        }
                    }
                }
            }
        }
        return null
    }
}
