package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins the editing behaviour of insertChecklist() and toggleCheckbox(CheckableSpan). The checklist conversion itself
 * is covered by SimplenoteEditTextProcessChecklistsTest; here processChecklists() is only used to produce the
 * CheckableSpan/CenteredImageSpan pairs that the editing methods operate on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextChecklistEditingTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val errors = mutableListOf<Throwable>()

    @After
    fun noChecklistErrors() {
        assertEquals(emptyList<Throwable>(), errors)
    }

    @Test
    fun insertChecklistOnEmptyLineAddsUncheckedMarkdownAndMovesCursorByCheckboxLength() {
        val editText = editText("Title\n\nBody")
        editText.setSelection(6)

        editText.insertChecklist()

        // CHECKBOX_LENGTH (2) undercounts the six inserted characters ("- [ ] "), so the cursor lands on '['.
        assertEquals("Title\n- [ ] \nBody", editText.text.toString())
        assertEquals(8, editText.selectionStart)
        assertEquals(8, editText.selectionEnd)
    }

    @Test
    fun insertChecklistMidLinePrependsToTheWholeLine() {
        val editText = editText("Hello world")
        editText.setSelection(5)

        editText.insertChecklist()

        assertEquals("- [ ] Hello world", editText.text.toString())
        assertEquals(7, editText.selectionStart)
        assertEquals(7, editText.selectionEnd)
    }

    @Test
    fun insertChecklistOnMultiLineSelectionConvertsEveryLineOfTheSelection() {
        val editText = editText("one\ntwo\nthree")
        editText.setSelection(0, 7)

        editText.insertChecklist()

        assertEquals("- [ ] one\n- [ ] two\nthree", editText.text.toString())
        assertEquals(4, editText.selectionStart)
        assertEquals(4, editText.selectionEnd)
    }

    @Test
    fun insertChecklistExtendsToTheEndOfTheLineContainingTheSelectionEnd() {
        val editText = editText("one\ntwo\nthree")
        editText.setSelection(0, 9)

        editText.insertChecklist()

        // The selection ends mid-word on the third line, but the whole line is converted.
        assertEquals("- [ ] one\n- [ ] two\n- [ ] three", editText.text.toString())
        assertEquals(6, editText.selectionStart)
        assertEquals(6, editText.selectionEnd)
    }

    @Test
    fun insertChecklistOnUncheckedChecklistLineStripsTheCheckbox() {
        val editText = editText("- [ ] Task")
        editText.processChecklists()
        assertEquals("\u00a0 Task", editText.text.toString())
        editText.setSelection(2)

        editText.insertChecklist()

        assertEquals("Task", editText.text.toString())
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
        assertEquals(emptyList<ImageSpan>(), imageSpans(editText))
        assertEquals(0, editText.selectionStart)
    }

    @Test
    fun insertChecklistOnCheckedChecklistLineStripsTheCheckboxAndKeepsTheCursorInBounds() {
        val editText = editText("- [x] Done")
        editText.processChecklists()
        assertEquals("\u00a0 Done", editText.text.toString())
        assertTrue(checkableSpans(editText).single().isChecked)
        editText.setSelection(1)

        editText.insertChecklist()

        // The cursor was one character past the stripped checkbox, so it is clamped to the start of the line.
        assertEquals("Done", editText.text.toString())
        assertEquals(0, editText.selectionStart)
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
    }

    @Test
    fun insertChecklistOnACheckboxWithNoSpaceAfterItKeepsTheFirstLetterOfTheItem() {
        val editText = editText("- [ ]Buy milk")
        editText.processChecklists()
        assertEquals(" Buy milk", editText.text.toString())
        editText.setSelection(1)

        editText.insertChecklist()

        assertEquals("Buy milk", editText.text.toString())
        assertEquals(0, editText.selectionStart)
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
        assertEquals(emptyList<ImageSpan>(), imageSpans(editText))
    }

    @Test
    fun insertChecklistOnACheckboxAtTheEndOfTheTextRemovesIt() {
        val editText = editText("Buy milk\n- [ ]")
        editText.processChecklists()
        assertEquals("Buy milk\n ", editText.text.toString())
        editText.setSelection(10)

        // Before the fix this threw IndexOutOfBoundsException, which the fragment swallowed.
        editText.insertChecklist()

        assertEquals("Buy milk\n", editText.text.toString())
        assertEquals(9, editText.selectionStart)
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
    }

    @Test
    fun insertChecklistOnACheckboxFollowedByASpaceRemovesBothAndMovesTheCursorBack() {
        val editText = editText("- [x] Done today")
        editText.processChecklists()
        assertEquals("  Done today", editText.text.toString())
        editText.setSelection(6)

        editText.insertChecklist()

        assertEquals("Done today", editText.text.toString())
        assertEquals(4, editText.selectionStart)
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
    }

    @Test
    fun insertChecklistOnAMultiLineSelectionRemovesEveryCheckboxAndKeepsTheText() {
        val editText = editText("- [ ] one\n- [ ]two\n- [ ]\n- [x] three")
        editText.processChecklists()
        assertEquals("  one\n two\n \n  three", editText.text.toString())
        editText.setSelection(0, editText.text.length)

        editText.insertChecklist()

        // Before the fix the box without a space took the 't' of "two" and the empty box took its line break.
        assertEquals("one\ntwo\n\nthree", editText.text.toString())
        assertEquals(emptyList<CheckableSpan>(), checkableSpans(editText))
        assertEquals(emptyList<ImageSpan>(), imageSpans(editText))
    }

    @Test
    fun toggleCheckboxSwapsTheImageSpanAndNotifiesWithoutFlippingTheCheckedState() {
        val editText = editText("- [ ] Task")
        editText.processChecklists()
        val text = editText.text!!
        val checkableSpan = checkableSpans(editText).single()
        val oldImageSpan = imageSpans(editText).single()
        editText.setSelection(2, 4)
        var toggledCount = 0
        editText.setOnCheckboxToggledListener { toggledCount++ }

        editText.toggleCheckbox(checkableSpan)
        shadowOf(Looper.getMainLooper()).idle()

        // Flipping isChecked is CheckableSpan.onClick's job, not toggleCheckbox's.
        assertFalse(checkableSpan.isChecked)
        assertEquals("\u00a0 Task", editText.text.toString())
        val imageSpans = imageSpans(editText)
        assertEquals(1, imageSpans.size)
        assertNotSame(oldImageSpan, imageSpans[0])
        assertTrue(imageSpans[0] is CenteredImageSpan)
        assertEquals(0, editText.text.getSpanStart(imageSpans[0]))
        assertEquals(1, editText.text.getSpanEnd(imageSpans[0]))
        assertEquals(2, editText.selectionStart)
        assertEquals(4, editText.selectionEnd)
        assertEquals(1, toggledCount)
    }

    @Test
    fun toggleCheckboxOfACheckedCheckboxRendersTheCheckedIcon() {
        val editText = editText("- [x] Done")
        editText.processChecklists()
        val checkableSpan = checkableSpans(editText).single()
        val oldImageSpan = imageSpans(editText).single()
        var toggledCount = 0
        editText.setOnCheckboxToggledListener { toggledCount++ }

        editText.toggleCheckbox(checkableSpan)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(checkableSpan.isChecked)
        assertEquals("\u00a0 Done", editText.text.toString())
        assertEquals(1, imageSpans(editText).size)
        assertNotSame(oldImageSpan, imageSpans(editText)[0])
        assertEquals(1, toggledCount)
    }

    @Test
    fun checkableSpanClickFlipsTheCheckedStateAndTogglesTheCheckbox() {
        val editText = editText("- [ ] Task")
        editText.processChecklists()
        val checkableSpan = checkableSpans(editText).single()
        var toggledCount = 0
        editText.setOnCheckboxToggledListener { toggledCount++ }

        checkableSpan.onClick(editText)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(checkableSpan.isChecked)
        assertEquals("\u00a0 Task", editText.text.toString())
        assertEquals(1, imageSpans(editText).size)
        assertEquals(1, toggledCount)
    }

    @Test
    fun toggleCheckboxWithoutAnImageSpanOnlyNotifiesTheListener() {
        val editText = editText("plain")
        val checkableSpan = CheckableSpan()
        editText.text.setSpan(checkableSpan, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        var toggledCount = 0
        editText.setOnCheckboxToggledListener { toggledCount++ }

        editText.toggleCheckbox(checkableSpan)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("plain", editText.text.toString())
        // The toggle itself adds no ImageSpan; since #320 it then reschedules the icon window, which gives every
        // checklist its icon when there is no scrolling ancestor.
        assertEquals(1, imageSpans(editText).size)
        assertEquals(listOf(checkableSpan), checkableSpans(editText))
        assertEquals(1, toggledCount)
    }

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun checkableSpans(editText: SimplenoteEditText): List<CheckableSpan> {
        val text = editText.text!!
        return text.getSpans(0, text.length, CheckableSpan::class.java).toList()
    }

    private fun imageSpans(editText: SimplenoteEditText): List<ImageSpan> {
        val text = editText.text!!
        return text.getSpans(0, text.length, ImageSpan::class.java).toList()
    }
}