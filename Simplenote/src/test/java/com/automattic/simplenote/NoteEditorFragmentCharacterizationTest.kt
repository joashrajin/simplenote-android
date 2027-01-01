package com.automattic.simplenote

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.ContextThemeWrapper
import android.view.MenuItem
import androidx.appcompat.view.ActionMode
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentHostCallback
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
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
    fun cursorFollowsItsTextWhenBothSidesChanged() {
        assertEquals(4, newCursorLocation("Xabcde", "abcdef", 3))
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
    fun remoteUpdateWhileAnotherNoteLoadsTakesTheTextStillShown() {
        ReflectionHelpers.setField(fragment, "mNote", Note("open-key"))
        ReflectionHelpers.setField(fragment, "mIsLoadingNote", true)
        setEditor("typed")
        val incoming = Note("open-key").apply { content = "from the network" }

        fragment.onBeforeUpdateObject(null, incoming)

        assertEquals("typed", incoming.content)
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

    @Test
    fun viewInBrowserOpensTheFullAddressOfALinkTypedWithoutOne() {
        val themedContext = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
        val testFragment = NoteEditorFragment()
        ReflectionHelpers.setField(testFragment, "componentContext", themedContext)
        ReflectionHelpers.setField(testFragment, "mLinkText", "www.example.com")
        ReflectionHelpers.setField(testFragment, "mLinkUrl", "http://www.example.com")
        val callback = ReflectionHelpers.getField<ActionMode.Callback>(testFragment, "mActionModeCallback")
        val item = mock(MenuItem::class.java)
        doReturn(R.id.menu_view_link).`when`(item).itemId
        ReflectionHelpers.setField(
            testFragment,
            "mHost",
            object : FragmentHostCallback<Context>(themedContext, Handler(Looper.getMainLooper()), 0) {
                override fun onGetHost(): Context = themedContext
            }
        )

        mockStatic(BrowserUtils::class.java).use { browserUtils ->
            callback.onActionItemClicked(mock(ActionMode::class.java), item)

            browserUtils.verify {
                BrowserUtils.launchBrowserOrShowError(themedContext, "http://www.example.com")
            }
        }
    }

    @Test
    fun nonHttpLinkWithoutHandlerAppShowsErrorDialogInsteadOfCrashing() {
        val themedContext = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
        val host = object : FragmentHostCallback<Context>(themedContext, Handler(Looper.getMainLooper()), 0) {
            override fun onGetHost(): Context = themedContext

            override fun onStartActivityFromFragment(
                fragment: Fragment,
                intent: Intent,
                requestCode: Int,
                options: Bundle?,
            ) {
                throw ActivityNotFoundException("No handler")
            }
        }
        val testFragment = NoteEditorFragment()
        ReflectionHelpers.setField(testFragment, "mHost", host)
        ReflectionHelpers.setField(testFragment, "componentContext", themedContext)
        ReflectionHelpers.setField(testFragment, "mLinkText", "user@example.com")
        ReflectionHelpers.setField(testFragment, "mLinkUrl", "mailto:user@example.com")

        val callback = ReflectionHelpers.getField<ActionMode.Callback>(testFragment, "mActionModeCallback")
        val mode = mock(ActionMode::class.java)
        val item = mock(MenuItem::class.java)
        doReturn(R.id.menu_view_link).`when`(item).itemId

        mockStatic(BrowserUtils::class.java).use { browserUtils ->
            assertTrue(callback.onActionItemClicked(mode, item))

            browserUtils.verify { BrowserUtils.showDialogErrorException(themedContext, "mailto:user@example.com") }
        }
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
