package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Selection
import android.view.ContextThemeWrapper
import android.widget.Adapter
import android.widget.AdapterView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextTest {
    @Test
    fun missingSelectionIsNotEnoughToFilter() {
        val editText = createEditText()
        editText.setText("[n")
        Selection.removeSelection(editText.text)

        assertEquals(-1, editText.selectionEnd)
        assertFalse(editText.enoughToFilter())
    }

    @Test
    fun openLinkTokenWithASelectionIsEnoughToFilter() {
        val editText = createEditText()
        editText.setText("[n")
        editText.setSelection(editText.length())

        assertTrue(editText.enoughToFilter())
    }

    @Test
    fun checklistPatternsAreNotEnoughToFilter() {
        val editText = createEditText()
        for (pattern in listOf("- [ ", "- [x", "- [X", "  - [ ", "\t- [x", "- [ ]", "- [x] Task")) {
            editText.setText(pattern)
            editText.setSelection(editText.length())
            assertFalse("Expected false for '$pattern'", editText.enoughToFilter())
        }
    }

    @Test
    fun linkInsideBulletListItemIsEnoughToFilter() {
        val editText = createEditText()
        editText.setText("- [Proj")
        editText.setSelection(editText.length())

        assertTrue(editText.enoughToFilter())
    }

    @Test
    fun typingOnNewLineAfterChecklistOrCompletedLinkIsNotEnoughToFilter() {
        val editText = createEditText()
        editText.setText("- [x] Task\nContinuing to write")
        editText.setSelection(editText.length())
        assertFalse(editText.enoughToFilter())

        editText.setText("[Doc](simplenote://note/abc)\nNext paragraph")
        editText.setSelection(editText.length())
        assertFalse(editText.enoughToFilter())
    }

    @Test
    fun tokenExceedingMaxLengthIsNotEnoughToFilter() {
        val editText = createEditText()
        val atLimit = "[" + "a".repeat(SimplenoteEditText.MAX_INTERNOTE_LINK_TOKEN_LENGTH)
        editText.setText(atLimit)
        editText.setSelection(editText.length())
        assertTrue(editText.enoughToFilter())

        val overLimit = "[" + "a".repeat(SimplenoteEditText.MAX_INTERNOTE_LINK_TOKEN_LENGTH + 1)
        editText.setText(overLimit)
        editText.setSelection(editText.length())
        assertFalse(editText.enoughToFilter())
    }

    @Test
    fun replaceTextOnlyReplacesActiveTokenOnCurrentLine() {
        val editText = TestableSimplenoteEditText(
            ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_Simplestyle)
        )
        editText.setText("First [unclosed\nNext up: [Proj")
        editText.setSelection(editText.length())

        editText.invokeReplaceText("Project Roadmap")
        val parent = mockAdapterViewForKey("note42")
        editText.onItemClick(parent, editText, 0, 0L)

        assertEquals(
            "First [unclosed\nNext up: [Project Roadmap]" + SimplenoteLinkify.getNoteLink("42"),
            editText.text.toString(),
        )
    }

    @Test
    fun replaceTextRefusesCrossLineSpanAndSkipsItemClick() {
        val editText = TestableSimplenoteEditText(
            ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_Simplestyle)
        )
        val original = "First [unclosed\nNext line text"
        editText.setText(original)
        editText.setSelection(editText.length())

        editText.invokeReplaceText("Project Roadmap")
        val parent = mockAdapterViewForKey("note42")
        editText.onItemClick(parent, editText, 0, 0L)

        assertEquals(original, editText.text.toString())
    }

    private fun mockAdapterViewForKey(key: String): AdapterView<Adapter> {
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { getColumnIndexOrThrow(Note.KEY_PROPERTY) } doReturn 0
            on { getString(0) } doReturn key
        }
        val adapter = mock<Adapter> { on { getItem(0) } doReturn cursor }
        return mock { on { getAdapter() } doReturn adapter }
    }

    private fun createEditText(): SimplenoteEditText {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SimplenoteEditText(ContextThemeWrapper(context, R.style.Theme_Simplestyle))
    }

    private class TestableSimplenoteEditText(context: Context) : SimplenoteEditText(context) {
        fun invokeReplaceText(text: CharSequence?) {
            replaceText(text)
        }
    }
}
