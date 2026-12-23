package com.automattic.simplenote.utils

import android.app.Application
import android.content.Intent
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NoteEditorFragment
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.NotesRepositoryEntryPoint
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.eq
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteLinkifyNoteLinkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun addLinksOnCharSequenceTextLinksWebUrlsAndReplacesText() {
        val textView = TextView(context)
        textView.text = "visit https://example.com today"

        assertTrue(SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS))

        val text = textView.text as Spanned
        val spans = text.getSpans(0, text.length, URLSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("https://example.com", spans[0].url)
    }

    @Test
    fun addLinksOnCharSequenceTextWithoutWebUrlsReturnsFalseAndKeepsOriginalText() {
        val textView = TextView(context)
        textView.text = "plain text without links"

        assertFalse(SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS))

        assertFalse(textView.text is Spannable)
        assertEquals("plain text without links", textView.text.toString())
    }

    @Test
    fun addLinksOnCharSequenceTextWithOnlySimplenoteLinkReturnsTrueAndAddsSpan() {
        val textView = TextView(context)
        textView.text = "see simplenote://note/abc-123"

        assertTrue(SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS))

        val text = textView.text as Spanned
        val spans = text.getSpans(0, text.length, URLSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("simplenote://note/abc-123", spans[0].url)
    }

    @Test
    fun addLinksOnSpannableTextLinksWebAndSimplenoteUrlsTogether() {
        val textView = TextView(context)
        val spannable = SpannableString("web https://example.com and note simplenote://note/abc-123")
        textView.setText(spannable, TextView.BufferType.SPANNABLE)

        assertTrue(SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS))

        val spans = (textView.text as Spannable).let {
            it.getSpans(0, it.length, URLSpan::class.java)
        }
        assertEquals(2, spans.size)
        assertEquals(
            setOf("https://example.com", "simplenote://note/abc-123"),
            spans.map { it.url }.toSet()
        )
    }

    @Test
    fun addLinksOnSpannableTextWithoutLinksReturnsFalseAndAddsNoSpans() {
        val textView = TextView(context)
        val spannable = SpannableString("plain text without links")
        textView.setText(spannable, TextView.BufferType.SPANNABLE)

        assertFalse(SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS))

        val spans = (textView.text as Spannable).let {
            it.getSpans(0, it.length, URLSpan::class.java)
        }
        assertTrue(spans.isEmpty())
    }

    @Test
    fun openNoteStartsNoteEditorActivityWithoutFinishingForDifferentNote() {
        val activity = mock(NoteEditorActivity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        `when`(activity.lifecycle).thenReturn(LifecycleRegistry(activity))
        `when`(activity.currentNoteId).thenReturn("source-note")

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.stubRepositoryEntryPoint(noteWithFlags("note-key", markdown = true, preview = true))

            SimplenoteLinkify.openNote(activity, "note-key")
            ShadowLooper.idleMainLooper()
        }

        val captor = ArgumentCaptor.forClass(Intent::class.java)
        verify(activity).startActivity(captor.capture())
        val intent = captor.value
        assertEquals(NoteEditorActivity::class.java.name, intent.component?.className)
        assertEquals(false, intent.getBooleanExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true))
        assertEquals("note-key", intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
        verify(activity, never()).finish()
    }

    @Test
    fun openNoteReplacesNoteEditorActivityInPlaceForSameNoteReload() {
        val activity = mock(NoteEditorActivity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        `when`(activity.lifecycle).thenReturn(LifecycleRegistry(activity))
        `when`(activity.currentNoteId).thenReturn("note-key")

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.stubRepositoryEntryPoint(noteWithFlags("note-key", markdown = true, preview = true))

            SimplenoteLinkify.openNote(activity, "note-key")
            ShadowLooper.idleMainLooper()
        }

        val captor = ArgumentCaptor.forClass(Intent::class.java)
        verify(activity).startActivity(captor.capture())
        val intent = captor.value
        assertEquals("note-key", intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
        verify(activity).finish()
    }

    @Test
    fun openNoteSelectsAndScrollsNoteInNotesActivity() {
        val activity = mock(NotesActivity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        `when`(activity.lifecycle).thenReturn(LifecycleRegistry(activity))

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.stubRepositoryEntryPoint(noteWithFlags("note-key", markdown = true, preview = false))

            SimplenoteLinkify.openNote(activity, "note-key")
            ShadowLooper.idleMainLooper()
        }

        verify(activity).selectDefaultTag()
        verify(activity, never()).selectTrashTag()
        verify(activity).onNoteSelected("note-key", null, true, false)
        verify(activity).scrollToSelectedNote("note-key")
    }

    @Test
    fun openNoteSelectsTrashAndScrollsTrashedNoteInNotesActivity() {
        val activity = mock(NotesActivity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        `when`(activity.lifecycle).thenReturn(LifecycleRegistry(activity))
        val trashedNote = noteWithFlags("note-key", markdown = false, preview = false).apply {
            isDeleted = true
        }

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.stubRepositoryEntryPoint(trashedNote)

            SimplenoteLinkify.openNote(activity, "note-key")
            ShadowLooper.idleMainLooper()
        }

        verify(activity).selectTrashTag()
        verify(activity, never()).selectDefaultTag()
        verify(activity).onNoteSelected("note-key", null, false, false)
        verify(activity).scrollToSelectedNote("note-key")
    }

    @Test
    fun openNoteForLifecycleOwnerLoadsNoteAndShowsErrorForUnsupportedActivity() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val entryPoint = mock(NotesRepositoryEntryPoint::class.java)
        val repository = mock(NotesRepository::class.java)
        runBlocking {
            `when`(repository.getNote("note-key")).thenReturn(Note("note-key"))
        }
        `when`(entryPoint.notesRepository()).thenReturn(repository)
        val toast = mock(Toast::class.java)

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            mockStatic(Toast::class.java).use { toastStatic ->
                accessors.`when`<NotesRepositoryEntryPoint> {
                    EntryPointAccessors.fromApplication(
                        context,
                        NotesRepositoryEntryPoint::class.java
                    )
                }.thenReturn(entryPoint)
                toastStatic.`when`<Toast> {
                    Toast.makeText(eq(activity), eq(R.string.open_note_error), eq(Toast.LENGTH_SHORT))
                }.thenReturn(toast)

                SimplenoteLinkify.openNote(activity, "note-key")
                ShadowLooper.idleMainLooper()

                verify(toast).show()
            }
        }
    }

    private fun noteWithFlags(key: String, markdown: Boolean, preview: Boolean): Note {
        val note = Note(key)
        note.isMarkdownEnabled = markdown
        note.isPreviewEnabled = preview
        return note
    }

    private fun org.mockito.MockedStatic<EntryPointAccessors>.stubRepositoryEntryPoint(note: Note) {
        val entryPoint = mock(NotesRepositoryEntryPoint::class.java)
        val repository = mock(NotesRepository::class.java)
        runBlocking {
            `when`(repository.getNote("note-key")).thenReturn(note)
        }
        `when`(entryPoint.notesRepository()).thenReturn(repository)
        `when`<NotesRepositoryEntryPoint> {
            EntryPointAccessors.fromApplication(context, NotesRepositoryEntryPoint::class.java)
        }.thenReturn(entryPoint)
    }
}