package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins processChecklists. processChecklists(start, count) scans and converts checklists only within the paragraphs
 * touched by the edit, skipping span sorting and layout/accessibility invalidation when no checklist matches.
 *
 * processChecklists posts its icon window update instead of running it inline, so tests idle the main looper before
 * reading icons, except those that pin that the conversion itself has already added them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextProcessChecklistsTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val errors = mutableListOf<Throwable>()

    @After
    fun noChecklistErrors() {
        assertEquals(emptyList<Throwable>(), errors)
    }

    @Test
    fun editInParagraphWithoutBracketLeavesMarkdownElsewhere() {
        val editText = editText("Title\n- [ ] Task\nBody")

        editText.processChecklists(17, 4)
        idleIconWindow()

        assertEquals("Title\n- [ ] Task\nBody", editText.text.toString())
        assertEquals(emptyList<Pair<Int, Boolean>>(), checkboxes(editText))
    }

    @Test
    fun editInChecklistParagraphConvertsIt() {
        val editText = editText("Title\n- [ ] Task\nBody")

        editText.processChecklists(8, 0)
        idleIconWindow()

        assertEquals("Title\n\u00a0 Task\nBody", editText.text.toString())
        assertEquals(listOf(6 to false), checkboxes(editText))
    }

    @Test
    fun bracketInEditedParagraphLeavesChecklistsInOtherParagraphs() {
        val editText = editText("- [x] Done\nSee [link]")

        editText.processChecklists(15, 1)
        idleIconWindow()

        assertEquals("- [x] Done\nSee [link]", editText.text.toString())
        assertEquals(emptyList<Pair<Int, Boolean>>(), checkboxes(editText))
    }

    @Test
    fun bracketInEditedParagraphWithoutChecklistSkipsSortSpansAndSpanMutations() {
        val editText = editText("- [x] Earlier\nSee [link] here\n- [ ] Later")
        val text = editText.text!!
        var spanEvents = 0
        var textChanges = 0
        text.setSpan(
            object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                    spanEvents++
                }

                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                    spanEvents++
                }

                override fun onSpanChanged(
                    text: Spannable,
                    what: Any,
                    ostart: Int,
                    oend: Int,
                    nstart: Int,
                    nend: Int
                ) {
                    spanEvents++
                }
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )
        editText.addTextChangedListener(afterEachChange { textChanges++ })
        spanEvents = 0

        editText.processChecklists(18, 1)

        assertEquals(0, spanEvents)
        assertEquals(0, textChanges)
        assertEquals("- [x] Earlier\nSee [link] here\n- [ ] Later", text.toString())
        assertEquals(emptyList<Pair<Int, Boolean>>(), checkboxes(editText))
    }

    @Test
    fun rangeScopedConversionPreservesChainedAndEmptyBracketsAtNonZeroOffset() {
        val content = "- [ ] Before\n- [x] - [ ] b\n- [] Empty\n- [x] After"
        val editText = editText(content)
        val rangeStart = content.indexOf("- [x] - [ ] b")
        val rangeEnd = content.indexOf("- [] Empty") + "- [] Empty".length

        editText.processChecklists(rangeStart, rangeEnd - rangeStart)
        idleIconWindow()

        assertEquals("- [ ] Before\n\u00a0 \u00a0 b\n\u00a0 Empty\n- [x] After", editText.text.toString())
        assertEquals(listOf(13 to true, 15 to false, 19 to false), checkboxes(editText))
    }

    @Test
    fun editSpanningParagraphsChecksEveryTouchedParagraph() {
        val editText = editText("Intro\nMore\n- [ ] Task")

        editText.processChecklists(2, 10)
        idleIconWindow()

        assertEquals("Intro\nMore\n\u00a0 Task", editText.text.toString())
        assertEquals(listOf(11 to false), checkboxes(editText))
    }

    @Test
    fun outOfRangeStartAndNegativeCountAreClamped() {
        val beyond = editText("- [ ] Task")
        beyond.processChecklists(100, -5)

        val before = editText("- [x] Task")
        before.processChecklists(-3, 2)
        idleIconWindow()

        assertEquals("\u00a0 Task", beyond.text.toString())
        assertEquals("\u00a0 Task", before.text.toString())
        assertEquals(listOf(0 to false), checkboxes(beyond))
        assertEquals(listOf(0 to true), checkboxes(before))
    }

    @Test
    fun emptyTextIsIgnored() {
        val editText = editText("")

        editText.processChecklists(0, 0)
        editText.processChecklists()
        idleIconWindow()

        assertEquals("", editText.text.toString())
    }

    @Test
    fun fullPassConvertsCheckedAndUncheckedMarkers() {
        val editText = editText("- [ ] Todo\n- [x] Done")

        editText.processChecklists()
        idleIconWindow()

        assertEquals("\u00a0 Todo\n\u00a0 Done", editText.text.toString())
        assertEquals(listOf(0 to false, 7 to true), checkboxes(editText))
    }

    @Test
    fun emptyBracketsAreConvertedByTheCheckedPassAsUnchecked() {
        val editText = editText("- [] Empty")

        editText.processChecklists()
        idleIconWindow()

        assertEquals("\u00a0 Empty", editText.text.toString())
        assertEquals(listOf(0 to false), checkboxes(editText))
    }

    @Test
    fun noCheckboxIconIsShiftedWhileANoteIsConverted() {
        val editText = editText("- [ ] a\n- [x] b\nplain\n- [ ] c\n- [x] d\n- [ ] e\n- [x] f")
        val shifted = ShiftedSpans(editText.text!!)

        editText.processChecklists()

        assertEquals(0, shifted.icons)
        assertEquals(0, shifted.checkables)
        // Every icon is there before the posted icon window update runs.
        val expected = listOf(0 to false, 4 to true, 14 to false, 18 to true, 22 to false, 26 to true)
        assertEquals(expected, checkboxes(editText))
    }

    @Test
    fun aPassShiftsNoneOfItsOwnCheckboxes() {
        val editText = editText("- [ ] a\n- [ ] b\nplain\n- [ ] c\n- [ ] d")
        val shifted = ShiftedSpans(editText.text!!)

        editText.processChecklists()

        assertEquals(0, shifted.checkables)
        assertEquals(0, shifted.icons)
        assertEquals(listOf(0 to false, 4 to false, 14 to false, 18 to false), checkboxes(editText))
    }

    @Test
    fun markersOfDifferentLengthsAreReplacedInTheSamePass() {
        val editText = editText("- [] a\n- [x] b\n-  [ ] c\n- [ ] d")

        editText.processChecklists()

        assertEquals("\u00a0 a\n\u00a0 b\n\u00a0 c\n\u00a0 d", editText.text.toString())
        assertEquals("- [ ] a\n- [x] b\n- [ ] c\n- [ ] d", editText.plainTextContent)
        assertEquals(listOf(0 to false, 4 to true, 8 to false, 12 to false), checkboxes(editText))
    }

    /**
     * The note editor's own text watcher converts after each change, and it can be listening during a conversion. A '['
     * is what lets that nested call through, whichever end of the note the replacements start from.
     */
    @Test
    fun aConversionAskedForDuringAConversionLeavesTheTextAlone() {
        val content = "- [ ] see [link]\n- [ ] second item\n- [ ] third [link]"
        val editText = editText(content)
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                editText.removeTextChangedListener(this)
                editText.processChecklists(start, count)
                editText.addTextChangedListener(this)
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        editText.processChecklists()

        assertEquals(content, editText.plainTextContent)
        assertEquals("\u00a0 see [link]\n\u00a0 second item\n\u00a0 third [link]", editText.text.toString())
    }

    @Test
    fun aThrowWhileAChecklistIsReplacedLosesNoMarker() {
        val content = "- [ ] a\n- [x] b\n- [ ] c"
        val editText = editText(content)
        val failure = IllegalStateException()
        editText.addTextChangedListener(afterEachChange { throw failure })

        editText.processChecklists()

        assertEquals(listOf<Throwable>(failure), errors)
        assertEquals(content, editText.plainTextContent)
        errors.clear()
    }

    @Test
    fun autofillIsToldAgainAfterAConversionThrows() {
        val editText = editText("- [ ] a\n- [x] b")
        val failure = IllegalStateException()
        editText.addTextChangedListener(afterEachChange { throw failure })

        editText.processChecklists()

        assertEquals(listOf<Throwable>(failure), errors)
        assertEquals(View.AUTOFILL_TYPE_TEXT, editText.autofillType)
        errors.clear()
    }

    @Test
    fun indentedMarkersAndMarkersAfterBlankLinesKeepTheirPlace() {
        val content = "  - [ ] a\n\n\t- [x] b\n  - [ ] c\n\n\n    - [x] d"
        val editText = editText(content)

        editText.processChecklists()

        assertEquals("  \u00a0 a\n\n\t\u00a0 b\n  \u00a0 c\n\n\n    \u00a0 d", editText.text.toString())
        assertEquals(content, editText.plainTextContent)
        assertEquals(listOf(2 to false, 8 to true, 14 to false, 24 to true), checkboxes(editText))
    }

    @Test
    fun aMarkerAfterACheckedOneOnTheSameLineIsConvertedToo() {
        val editText = editText("- [x] - [ ] b")

        editText.processChecklists()

        assertEquals(listOf(0 to true, 2 to false), checkboxes(editText))
        assertEquals("- [x] - [ ] b", editText.plainTextContent)
    }

    @Test
    fun aMixedNoteReadsBackAsItWasWritten() {
        val content = "Shopping\n\n- [ ] milk\n- [x] eggs\nAsk about [the sale]\n- a bullet\n  - [ ] bread\n" +
            "- [x] jam\n\nLast line\n"
        val editText = editText(content)

        editText.processChecklists()

        assertEquals(content, editText.plainTextContent)
        assertEquals(4, checkboxes(editText).size)
    }

    @Test
    fun hundredsOfChecklistsInALaidOutEditorAreConvertedWithoutShiftingAny() {
        val content = (1..400).joinToString("\n") { "- [${if (it % 3 == 0) "x" else " "}] item $it" }
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editText = editText(content)
        activity.setContentView(NestedScrollView(activity).apply { addView(editText) })
        idleIconWindow()
        requireNotNull(editText.layout)
        val shifted = ShiftedSpans(editText.text!!)

        editText.processChecklists()

        val text = editText.text!!
        val checkables = text.getSpans(0, text.length, CheckableSpan::class.java)
            .map { text.getSpanStart(it) }
            .sorted()
        val images = text.getSpans(0, text.length, CenteredImageSpan::class.java)
            .map { text.getSpanStart(it) }
            .sorted()
        assertEquals(0, shifted.icons)
        assertEquals(0, shifted.checkables)
        assertEquals(400, checkables.size)
        assertEquals(checkables.take(images.size), images)
        assertEquals(content, editText.plainTextContent)
    }

    @Test
    fun autofillIsNotToldAboutTheTextWhileItIsConverted() {
        val editText = editText("- [ ] a\n- [x] b\n- [ ] c")
        val typesAtEachChange = mutableListOf<Int>()
        editText.addTextChangedListener(afterEachChange { typesAtEachChange += editText.autofillType })

        editText.processChecklists()

        assertEquals(List(3) { View.AUTOFILL_TYPE_NONE }, typesAtEachChange)
        assertEquals(View.AUTOFILL_TYPE_TEXT, editText.autofillType)
    }

    private fun afterEachChange(action: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(s: Editable?) = action()
    }

    private fun idleIconWindow() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun checkboxes(editText: SimplenoteEditText): List<Pair<Int, Boolean>> {
        val text = editText.text!!
        val images = text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }
        val checkboxes = text.getSpans(0, text.length, CheckableSpan::class.java)
            .map { text.getSpanStart(it) to it.isChecked }
            .sortedBy { it.first }
        assertEquals(checkboxes.map { it.first }, images.sorted())
        return checkboxes
    }

    /**
     * Counts the checkbox spans reported as moved. A DynamicLayout reflows the paragraph of an icon twice for every
     * report, so a conversion that shifts the icons it has already placed costs a reflow for every pair of checklists.
     */
    private class ShiftedSpans(text: Spannable) : SpanWatcher {
        var icons = 0
            private set
        var checkables = 0
            private set

        init {
            text.setSpan(this, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }

        override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = Unit

        override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

        override fun onSpanChanged(text: Spannable, what: Any, ostart: Int, oend: Int, nstart: Int, nend: Int) {
            if (what is CenteredImageSpan) {
                icons++
            } else if (what is CheckableSpan) {
                checkables++
            }
        }
    }
}
