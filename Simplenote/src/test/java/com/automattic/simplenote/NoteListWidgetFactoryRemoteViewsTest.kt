package com.automattic.simplenote

import android.app.Application
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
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
        assertFalse(factory.hasStableIds())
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
        val condensedApplied = factory.getViewAt(0).apply(context, FrameLayout(context))
        assertEquals(View.GONE, condensedApplied.findViewById<View>(R.id.note_content).visibility)
    }
}
