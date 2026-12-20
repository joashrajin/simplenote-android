package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.widgets.CenteredImageSpan
import com.automattic.simplenote.widgets.ChecklistTyping
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Pins NoteEditorFragment logic that does not need the fragment attached: the argument keys its
 * callers share, the cursor position kept across remote updates, the title span, the remote-update
 * guard that copies unsaved editor text, and the placeholder and history callbacks. The fragment is
 * never attached, so Hilt never injects it; the editor view is set directly where a test needs one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteEditorFragmentCharacterizationTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val fragment = NoteEditorFragment()

    @Test
    fun argumentKeysKeepTheirValues() {
        assertEquals("is_from_widget", NoteEditorFragment.ARG_IS_FROM_WIDGET)
        assertEquals("item_id", NoteEditorFragment.ARG_ITEM_ID)
        assertEquals("new_note", NoteEditorFragment.ARG_NEW_NOTE)
        assertEquals("match_offsets", NoteEditorFragment.ARG_MATCH_OFFSETS)
        assertEquals("markdown_enabled", NoteEditorFragment.ARG_MARKDOWN_ENABLED)
        assertEquals("preview_enabled", NoteEditorFragment.ARG_PREVIEW_ENABLED)
    }

    @Test
    fun cursorMovesToEndWhenTextAfterItWasRemoved() {
        assertEquals(2, newCursorLocation("ab", "abcdef", 5))
    }

    @Test
    fun cursorStaysWhenTextWasAddedAfterIt() {
        assertEquals(3, newCursorLocation("hello world", "hello", 3))
    }

    @Test
    fun cursorAdvancesWhenTextWasAddedBeforeIt() {
        assertEquals(5, newCursorLocation("XXhello", "hello", 3))
    }

    @Test
    fun cursorRetreatsWhenTextWasRemovedBeforeIt() {
        assertEquals(3, newCursorLocation("hello", "XXhello", 5))
    }

    @Test
    fun cursorStaysWhenBothSidesChanged() {
        assertEquals(3, newCursorLocation("Xabcde", "abcdef", 3))
    }

    @Test
    fun negativeCursorIsClampedToStart() {
        assertEquals(0, newCursorLocation("Xabc", "abc", -1))
    }

    @Test
    fun cursorStaysWhenComparingTheOldTextFails() {
        assertEquals(3, newCursorLocation("abc", "ab", 3))
    }

    @Test
    fun titleSpanCoversTheFirstLine() {
        val editable = SpannableStringBuilder("Title\nBody")

        setTitleSpan(editable)

        assertTitleSpans(editable, 0, 5)
    }

    @Test
    fun titleSpanCoversEverythingWithoutANewline() {
        val editable = SpannableStringBuilder("Only a title")

        setTitleSpan(editable)

        assertTitleSpans(editable, 0, editable.length)
    }

    @Test
    fun leadingNewlineLeavesNoTitleSpan() {
        val editable = SpannableStringBuilder("\nBody")

        setTitleSpan(editable)

        assertEquals(0, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).size)
        assertEquals(0, editable.getSpans(0, editable.length, StyleSpan::class.java).size)
    }

    @Test
    fun emptyTextIsLeftAlone() {
        val editable = SpannableStringBuilder("")

        setTitleSpan(editable)

        assertEquals(0, editable.getSpans(0, 0, Any::class.java).size)
    }

    @Test
    fun titleSpanReplacesSizeAndStyleSpansButKeepsOtherMetricSpans() {
        val editable = SpannableStringBuilder("Title\nBody text")
        val staleSize = RelativeSizeSpan(2f)
        val staleStyle = StyleSpan(Typeface.ITALIC)
        val typeface = TypefaceSpan("monospace")
        editable.setSpan(staleSize, 6, 10, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(staleStyle, 6, 10, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(typeface, 6, 10, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        setTitleSpan(editable)

        assertFalse(editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).contains(staleSize))
        assertFalse(editable.getSpans(0, editable.length, StyleSpan::class.java).contains(staleStyle))
        assertTrue(editable.getSpans(0, editable.length, TypefaceSpan::class.java).contains(typeface))
        assertTitleSpans(editable, 0, 5)
    }

    @Test
    fun bodyTypingSkipsTitleSpanMutationsWithManyCenteredImageSpans() {
        val checklistCount = 400
        val bodyEdits = 200
        val editable = SpannableStringBuilder("Title\n")
        val icon = ColorDrawable(Color.BLACK).apply { setBounds(0, 0, 16, 16) }
        repeat(checklistCount) { index ->
            val iconStart = editable.length
            editable.append("\u00a0 item $index\n")
            editable.setSpan(
                CenteredImageSpan(app, icon),
                iconStart,
                iconStart + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        setTitleSpan(editable)
        val initialSizeSpan = editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single()
        val initialStyleSpan = editable.getSpans(0, editable.length, StyleSpan::class.java).single()

        var addedCount = 0
        var removedCount = 0
        var changedCount = 0
        val watcher = object : SpanWatcher {
            override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                if (what !== this) addedCount++
            }

            override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
                if (what !== this) removedCount++
            }

            override fun onSpanChanged(
                text: Spannable,
                what: Any,
                ostart: Int,
                oend: Int,
                nstart: Int,
                nend: Int
            ) {
                if (what !== this) changedCount++
            }
        }
        editable.setSpan(watcher, 0, editable.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)

        val startNanos = System.nanoTime()
        repeat(bodyEdits) {
            val insertAt = editable.length
            editable.insert(insertAt, "a")
            fragment.onTextChanged(editable, insertAt, 0, 1)
            fragment.afterTextChanged(editable)
        }
        repeat(50) {
            val deleteAt = editable.length - 1
            editable.delete(deleteAt, deleteAt + 1)
            fragment.onTextChanged(editable, deleteAt, 1, 0)
            fragment.afterTextChanged(editable)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        println("Body keystroke timing ($checklistCount CenteredImageSpans, ${bodyEdits + 50} edits): $elapsedMs ms")

        assertEquals(0, addedCount)
        assertEquals(0, removedCount)
        assertEquals(0, changedCount)
        assertTitleSpans(editable, 0, 5)
        assertSame(initialSizeSpan, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single())
        assertSame(initialStyleSpan, editable.getSpans(0, editable.length, StyleSpan::class.java).single())
        assertEquals(checklistCount, editable.getSpans(0, editable.length, CenteredImageSpan::class.java).size)
    }

    @Test
    fun titleEditingUpdatesTitleSpansAndReusesInstances() {
        val editable = SpannableStringBuilder("Title\nBody")
        setTitleSpan(editable)
        val initialSizeSpan = editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single()
        val initialStyleSpan = editable.getSpans(0, editable.length, StyleSpan::class.java).single()

        editable.insert(0, "X")
        fragment.onTextChanged(editable, 0, 0, 1)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 6)

        editable.insert(3, "Y")
        fragment.onTextChanged(editable, 3, 0, 1)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 7)

        editable.insert(7, "Z")
        fragment.onTextChanged(editable, 7, 0, 1)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 8)

        assertSame(initialSizeSpan, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single())
        assertSame(initialStyleSpan, editable.getSpans(0, editable.length, StyleSpan::class.java).single())
    }

    @Test
    fun newlineInsertionAndDeletionUpdateTitleSpans() {
        val editable = SpannableStringBuilder("Title\nBody")
        setTitleSpan(editable)

        // Insert newline inside title -> "Ti\ntle\nBody"
        editable.insert(2, "\n")
        fragment.onTextChanged(editable, 2, 0, 1)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 2)

        // Delete inserted newline -> "Title\nBody"
        editable.delete(2, 3)
        fragment.onTextChanged(editable, 2, 1, 0)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 5)

        // Delete separator newline -> "TitleBody"
        editable.delete(5, 6)
        fragment.onTextChanged(editable, 5, 1, 0)
        fragment.afterTextChanged(editable)
        assertTitleSpans(editable, 0, 9)

        // Insert leading newline -> "\nTitleBody"
        editable.insert(0, "\n")
        fragment.onTextChanged(editable, 0, 0, 1)
        fragment.afterTextChanged(editable)
        assertEquals(0, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).size)
        assertEquals(0, editable.getSpans(0, editable.length, StyleSpan::class.java).size)
    }

    @Test
    fun richTextPasteInBodyStripsPastedStylesWithoutMutatingTitleOrOtherSpans() {
        val editable = SpannableStringBuilder("Title\nBody ")
        val icon = ColorDrawable(Color.BLACK).apply { setBounds(0, 0, 16, 16) }
        val checklistSpan = CenteredImageSpan(app, icon)
        editable.setSpan(checklistSpan, 6, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setTitleSpan(editable)
        val initialSizeSpan = editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single()
        val initialStyleSpan = editable.getSpans(0, editable.length, StyleSpan::class.java).single()

        val pasted = SpannableStringBuilder("styled paste")
        val pastedSize = RelativeSizeSpan(2.0f)
        val pastedStyle = StyleSpan(Typeface.ITALIC)
        val pastedTypeface = TypefaceSpan("monospace")
        pasted.setSpan(pastedSize, 0, pasted.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        pasted.setSpan(pastedStyle, 0, pasted.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        pasted.setSpan(pastedTypeface, 0, pasted.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val pasteStart = editable.length
        editable.insert(pasteStart, pasted)
        fragment.onTextChanged(editable, pasteStart, 0, pasted.length)
        fragment.afterTextChanged(editable)

        assertTitleSpans(editable, 0, 5)
        assertSame(initialSizeSpan, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single())
        assertSame(initialStyleSpan, editable.getSpans(0, editable.length, StyleSpan::class.java).single())
        assertTrue(editable.getSpans(0, editable.length, TypefaceSpan::class.java).contains(pastedTypeface))
        assertTrue(editable.getSpans(0, editable.length, CenteredImageSpan::class.java).contains(checklistSpan))
    }

    @Test
    fun undoAndRedoPreserveTitleSpansAcrossBodyAndTitleEdits() {
        val editor = setEditor("Title\nBody")
        fragment.afterTextChanged(editor.text!!)
        editor.addTextChangedListener(fragment)

        val connection = editor.onCreateInputConnection(EditorInfo())!!

        // Edit body
        editor.setSelection(editor.length())
        connection.commitText(" more", 1)
        assertTitleSpans(editor.text!!, 0, 5)

        // Edit title
        editor.setSelection(5)
        connection.commitText("!", 1)
        assertTitleSpans(editor.text!!, 0, 6)

        // Undo title edit
        assertTrue(editor.onTextContextMenuItem(android.R.id.undo))
        assertEquals("Title\nBody more", editor.text.toString())
        assertTitleSpans(editor.text!!, 0, 5)

        // Redo title edit
        assertTrue(editor.onTextContextMenuItem(android.R.id.redo))
        assertEquals("Title!\nBody more", editor.text.toString())
        assertTitleSpans(editor.text!!, 0, 6)
    }

    @Test
    fun switchingToNewEditableAttachesReusedTitleSpans() {
        val first = SpannableStringBuilder("First\nBody")
        setTitleSpan(first)
        val firstSize = first.getSpans(0, first.length, RelativeSizeSpan::class.java).single()
        val firstStyle = first.getSpans(0, first.length, StyleSpan::class.java).single()

        val second = SpannableStringBuilder("Second\nNote")
        fragment.onTextChanged(second, 7, 0, 4)
        fragment.afterTextChanged(second)

        assertTitleSpans(second, 0, 6)
        assertSame(firstSize, second.getSpans(0, second.length, RelativeSizeSpan::class.java).single())
        assertSame(firstStyle, second.getSpans(0, second.length, StyleSpan::class.java).single())
    }

    @Test
    fun nestedEditFromChecklistTypingFallsBackSafely() {
        val editor = setEditor("Title\n- item")
        val typing = ChecklistTyping(editor)
        ReflectionHelpers.setField(fragment, "mChecklistTyping", typing)
        editor.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        fragment.afterTextChanged(editor.text!!)
        editor.addTextChangedListener(fragment)

        editor.setSelection(editor.length())
        editor.onCreateInputConnection(EditorInfo())!!.commitText("\n", 1)

        assertEquals("Title\n- item\n- ", editor.text.toString())
        assertTitleSpans(editor.text!!, 0, 5)
    }

    @Test
    fun currentNoteKeyFollowsTheOpenNote() {
        assertNull(fragment.currentNoteKey())

        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))

        assertEquals("open-key", fragment.currentNoteKey())
    }

    @Test
    fun remoteUpdateOfTheOpenNoteTakesTheEditorText() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key").apply { content = "saved" })
        setEditor("typed but not saved")
        val incoming = Note("open-key").apply { content = "from the network" }

        fragment.onBeforeUpdateObject(null, incoming)

        assertEquals("typed but not saved", incoming.content)
    }

    @Test
    fun remoteUpdateOfAnotherNoteIsLeftAlone() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))
        setEditor("typed")
        val incoming = Note("other-key").apply { content = "from the network" }

        fragment.onBeforeUpdateObject(null, incoming)

        assertEquals("from the network", incoming.content)
    }

    @Test
    fun remoteUpdateWithoutAnOpenNoteIsLeftAlone() {
        setEditor("typed")
        val incoming = Note("open-key").apply { content = "from the network" }

        fragment.onBeforeUpdateObject(null, incoming)

        assertEquals("from the network", incoming.content)
    }

    @Test
    fun remoteUpdateWhileLoadingIsLeftAlone() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))
        ReflectionHelpers.setField(fragment, "mIsLoadingNote", true)
        setEditor("typed")
        val incoming = Note("open-key").apply { content = "from the network" }

        fragment.onBeforeUpdateObject(null, incoming)

        assertEquals("from the network", incoming.content)
    }

    @Test
    fun noteContentStringIsEmptyWithoutAnEditor() {
        assertEquals("", noteContentString())
    }

    @Test
    fun noteContentStringIsTheEditorText() {
        setEditor("Hello")

        assertEquals("Hello", noteContentString())
    }

    @Test
    fun placeholderIsHiddenWithoutAView() {
        assertFalse(fragment.isPlaceholderVisible())
    }

    @Test
    fun showingThePlaceholderClosesTheNoteAndClearsTheEditor() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))
        val editor = setEditor("Hello")

        fragment.setPlaceholderVisible(true)

        assertNull(fragment.currentNoteKey())
        assertEquals("", editor.text.toString())
    }

    @Test
    fun hidingThePlaceholderKeepsTheNote() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))
        val editor = setEditor("Hello")

        fragment.setPlaceholderVisible(false)

        assertEquals("open-key", fragment.currentNoteKey())
        assertEquals("Hello", editor.text.toString())
    }

    @Test
    fun historyUpdateShowsTheRevisionInTheEditor() {
        val editor = setEditor("current")

        fragment.onHistoryUpdateNote("older revision")

        assertEquals("older revision", editor.text.toString())
    }

    private fun newCursorLocation(newText: String, oldText: String, cursorLocation: Int): Int =
        ReflectionHelpers.callInstanceMethod(
            fragment,
            "newCursorLocation",
            ClassParameter.from(String::class.java, newText),
            ClassParameter.from(String::class.java, oldText),
            ClassParameter.from(Int::class.javaPrimitiveType, cursorLocation)
        )

    private fun setTitleSpan(editable: Editable) {
        ReflectionHelpers.callInstanceMethod<Any?>(
            fragment,
            "setTitleSpan",
            ClassParameter.from(Editable::class.java, editable)
        )
    }

    private fun noteContentString(): String =
        ReflectionHelpers.callInstanceMethod(fragment, "getNoteContentString")

    private fun setEditor(content: String): SimplenoteEditText {
        val editor = SimplenoteEditText(ContextThemeWrapper(app, ThemeUtils.getStyle(app)))
        editor.setText(content)
        ReflectionHelpers.setField(fragment, "mContentEditText", editor)
        return editor
    }

    private fun assertTitleSpans(editable: Spanned, start: Int, end: Int) {
        val sizes = editable.getSpans(0, editable.length, RelativeSizeSpan::class.java)
        val styles = editable.getSpans(0, editable.length, StyleSpan::class.java)
        assertEquals(1, sizes.size)
        assertEquals(1, styles.size)
        assertEquals(1.3f, sizes[0].sizeChange, 0f)
        assertEquals(Typeface.BOLD, styles[0].style)
        assertEquals(start, editable.getSpanStart(sizes[0]))
        assertEquals(end, editable.getSpanEnd(sizes[0]))
        assertEquals(start, editable.getSpanStart(styles[0]))
        assertEquals(end, editable.getSpanEnd(styles[0]))
        assertEquals(Spanned.SPAN_INCLUSIVE_EXCLUSIVE, editable.getSpanFlags(sizes[0]))
    }
}
