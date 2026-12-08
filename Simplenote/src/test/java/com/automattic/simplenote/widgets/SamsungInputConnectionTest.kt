package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Selection
import android.text.SpannableString
import android.text.Spanned
import android.text.style.SuggestionSpan
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Pins the wrapper's forwarding and the checklist-only spellchecker interception. In particular, the
 * interception is deliberately narrow: plain text and suggestions outside a checklist go to the
 * Samsung connection, and a suggestion ending exactly at the editor end is dropped by its strict
 * bounds check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SamsungInputConnectionTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val base = mock<InputConnection>()
    private lateinit var editText: SimplenoteEditText
    private lateinit var connection: SamsungInputConnection

    @Before
    fun setUp() {
        editText = SimplenoteEditText(context)
        connection = SamsungInputConnection(editText, base)
    }

    @Test
    fun editingCommandsAreForwardedToTheWrappedConnection() {
        whenever(base.beginBatchEdit()).thenReturn(true)
        whenever(base.endBatchEdit()).thenReturn(false)
        whenever(base.clearMetaKeyStates(3)).thenReturn(true)
        whenever(base.setSelection(1, 2)).thenReturn(true)

        assertTrue(connection.beginBatchEdit())
        assertEquals(false, connection.endBatchEdit())
        assertTrue(connection.clearMetaKeyStates(3))
        assertTrue(connection.setSelection(1, 2))

        verify(base).beginBatchEdit()
        verify(base).endBatchEdit()
        verify(base).clearMetaKeyStates(3)
        verify(base).setSelection(1, 2)
    }

    @Test
    fun keyEventsAreHandledLocallyRatherThanForwarded() {
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))

        verify(base, never()).sendKeyEvent(any())
    }

    @Test
    fun editableIsTheEditorsOwnEditable() {
        editText.setText("Hello")

        assertSame(editText.text, connection.editable)
    }

    @Test
    fun extractedTextCopiesTheEditorsCurrentText() {
        editText.setText("Hello")

        val extracted = connection.getExtractedText(ExtractedTextRequest(), 0)

        assertNotNull(extracted)
        assertEquals("Hello", extracted!!.text.toString())
    }

    @Test
    fun plainTextCommitsAreForwardedToTheKeyboard() {
        whenever(base.commitText(any(), anyInt())).thenReturn(true)

        assertTrue(connection.commitText("typed", 1))

        verify(base).commitText("typed", 1)
        assertEquals("", editText.text.toString())
    }

    @Test
    fun suggestionsOutsideAChecklistAreForwardedToTheKeyboard() {
        editText.setText("Task rest")
        Selection.setSelection(editText.text!!, 0, 4)
        whenever(base.commitText(any(), anyInt())).thenReturn(true)

        assertTrue(connection.commitText(suggested("Task"), 1))

        verify(base).commitText(any(), anyInt())
        assertEquals("Task rest", editText.text.toString())
        assertEquals(0, suggestionSpans().size)
    }

    @Test
    fun suggestionsInsideAChecklistAreCopiedWithoutReplacingEditorText() {
        editText.setText("Task rest")
        val editable = editText.text!!
        editable.setSpan(CheckableSpan(), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        Selection.setSelection(editable, 0, 4)

        assertTrue(connection.commitText(suggested("Task"), 1))

        assertEquals("Task rest", editable.toString())
        assertEquals(1, suggestionSpans().size)
        val span = suggestionSpans().single()
        assertEquals(0, editable.getSpanStart(span))
        assertEquals(4, editable.getSpanEnd(span))
        assertEquals(4, Selection.getSelectionStart(editable))
        verify(base, never()).commitText(any(), anyInt())
    }

    @Test
    fun suggestionEndingExactlyAtTheEditorEndIsDropped() {
        editText.setText("Task")
        val editable = editText.text!!
        editable.setSpan(CheckableSpan(), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        Selection.setSelection(editable, 0, 4)

        assertTrue(connection.commitText(suggested("Task"), 1))

        assertEquals("Task", editable.toString())
        assertEquals(0, suggestionSpans().size)
        verify(base, never()).commitText(any(), anyInt())
    }

    private fun suggested(text: String): SpannableString = SpannableString(text).apply {
        setSpan(
            SuggestionSpan(Locale.US, arrayOf(text), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE),
            0,
            length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    private fun suggestionSpans() = editText.text!!
        .getSpans(0, editText.text!!.length, SuggestionSpan::class.java)
        .toList()
}
