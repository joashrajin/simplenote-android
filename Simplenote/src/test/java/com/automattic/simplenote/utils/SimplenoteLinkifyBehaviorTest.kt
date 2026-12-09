package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.text.Spannable
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NotesRepositoryEntryPoint
import com.automattic.simplenote.R
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.eq
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteLinkifyBehaviorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun getNoteLinkWrapsPrefixAndIdInParentheses() {
        assertEquals("(simplenote://note/abc-123)", SimplenoteLinkify.getNoteLink("abc-123"))
    }

    @Test
    fun getNoteLinkWithNullTitleUsesLiteralNullString() {
        assertEquals("[null](simplenote://note/abc-123)", SimplenoteLinkify.getNoteLinkWithTitle(null, "abc-123"))
    }

    @Test
    fun addLinksReturnsFalseForZeroMask() {
        val textView = TextView(context)
        textView.text = SpannableString("https://simplenote.com")

        assertFalse(SimplenoteLinkify.addLinks(textView, 0))
    }

    @Test
    fun addLinksOnSpannableLinksSimplenoteSchemeAndReturnsStandardLinkifyResult() {
        val textView = TextView(context)
        val spannable = SpannableString("simplenote://note/note_1-abc")
        textView.setText(spannable, TextView.BufferType.SPANNABLE)

        val linked = SimplenoteLinkify.addLinks(textView, Linkify.WEB_URLS)

        assertFalse(linked)
        val spans = (textView.text as Spannable).let {
            it.getSpans(0, it.length, URLSpan::class.java)
        }
        assertEquals(1, spans.size)
        assertEquals("simplenote://note/note_1-abc", spans[0].url)
    }

    @Test
    fun openNoteShowsErrorToastWhenLifecycleOwnerReceivesNullNote() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val entryPoint = mock(NotesRepositoryEntryPoint::class.java)
        val repository = mock(NotesRepository::class.java)
        runBlocking {
            `when`(repository.getNote("missing-key")).thenReturn(null)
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

                SimplenoteLinkify.openNote(activity, "missing-key")
                ShadowLooper.idleMainLooper()

                verify(toast).show()
            }
        }
    }

    @Test
    fun openNoteShowsErrorToastForNonLifecycleActivityWhenBucketThrowsMissing() {
        val activity = mock(Activity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        `when`(activity.getString(R.string.open_note_error)).thenReturn("Error opening note")
        val entryPoint = mock(AppEntryPoint::class.java)
        @Suppress("UNCHECKED_CAST")
        val bucket = mock(Bucket::class.java) as Bucket<Note>
        `when`(entryPoint.notesBucket()).thenReturn(bucket)
        `when`(bucket.get("missing-key")).thenThrow(BucketObjectMissingException())
        val toast = mock(Toast::class.java)

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            mockStatic(Toast::class.java).use { toastStatic ->
                accessors.`when`<AppEntryPoint> {
                    EntryPointAccessors.fromApplication(
                        context,
                        AppEntryPoint::class.java
                    )
                }.thenReturn(entryPoint)
                toastStatic.`when`<Toast> {
                    Toast.makeText(activity, R.string.open_note_error, Toast.LENGTH_SHORT)
                }.thenReturn(toast)

                SimplenoteLinkify.openNote(activity, "missing-key")

                verify(toast).show()
            }
        }
    }

    @Test
    fun openNoteShowsErrorToastForUnknownActivitySubclassWhenNoteExists() {
        val activity = mock(Activity::class.java)
        `when`(activity.applicationContext).thenReturn(context)
        val entryPoint = mock(AppEntryPoint::class.java)
        @Suppress("UNCHECKED_CAST")
        val bucket = mock(Bucket::class.java) as Bucket<Note>
        `when`(entryPoint.notesBucket()).thenReturn(bucket)
        `when`(bucket.get("valid-key")).thenReturn(Note("valid-key"))
        val toast = mock(Toast::class.java)

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            mockStatic(Toast::class.java).use { toastStatic ->
                accessors.`when`<AppEntryPoint> {
                    EntryPointAccessors.fromApplication(
                        context,
                        AppEntryPoint::class.java
                    )
                }.thenReturn(entryPoint)
                toastStatic.`when`<Toast> {
                    Toast.makeText(activity, R.string.open_note_error, Toast.LENGTH_SHORT)
                }.thenReturn(toast)

                SimplenoteLinkify.openNote(activity, "valid-key")

                verify(toast).show()
            }
        }
    }
}
