package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.provider.Settings
import android.text.style.ImageSpan
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.Adapter
import android.widget.AdapterView
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.ThemeUtils
import com.simperium.client.Bucket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/**
 * Pins the SimplenoteEditText behaviour that the other editor tests leave open: selection listeners, the back key,
 * focus, the Samsung keyboard branch, internote link autocomplete, and the icon window wiring on attach and detach.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextCharacterizationTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val errors = mutableListOf<Throwable>()

    @After
    fun noChecklistErrors() {
        assertEquals(emptyList<Throwable>(), errors)
    }

    @Test
    fun selectionChangesNotifyEveryListenerInRegistrationOrder() {
        val editText = editText("Hello world")
        val calls = mutableListOf<String>()
        editText.addOnSelectionChangedListener { start, end -> calls += "first $start-$end" }
        editText.addOnSelectionChangedListener { start, end -> calls += "second $start-$end" }

        editText.setSelection(2, 5)

        assertEquals(listOf("first 2-5", "second 2-5"), calls)
    }

    @Test
    fun backKeyBeforeImeClearsFocus() {
        val editText = attachedEditText("Hello")
        assertTrue(editText.requestFocus())

        editText.onKeyPreIme(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))

        assertFalse(editText.hasFocus())
    }

    @Test
    fun otherKeysBeforeImeKeepFocus() {
        val editText = attachedEditText("Hello")
        assertTrue(editText.requestFocus())

        editText.onKeyPreIme(KeyEvent.KEYCODE_A, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))

        assertTrue(editText.hasFocus())
    }

    @Test
    fun gainingFocusShowsTheCursorAgain() {
        val editText = attachedEditText("Hello")
        editText.isCursorVisible = false

        assertTrue(editText.requestFocus())

        assertTrue(editText.isCursorVisible)
    }

    @Test
    fun samsungKeyboardOnApi33AndLaterGetsTheSamsungInputConnection() {
        useSamsungKeyboard()

        val connection = editText("Hello").onCreateInputConnection(EditorInfo())

        assertTrue(connection is SamsungInputConnection)
    }

    @Test
    @Config(sdk = [32])
    fun samsungKeyboardBeforeApi33KeepsTheDefaultInputConnection() {
        useSamsungKeyboard()

        val connection = editText("Hello").onCreateInputConnection(EditorInfo())

        assertNotNull(connection)
        assertFalse(connection is SamsungInputConnection)
    }

    @Test
    fun otherKeyboardOnASamsungPhoneKeepsTheDefaultInputConnection() {
        ShadowBuild.setManufacturer("SAMSUNG")
        Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, "com.google.gboard/.Ime")

        val connection = editText("Hello").onCreateInputConnection(EditorInfo())

        assertNotNull(connection)
        assertFalse(connection is SamsungInputConnection)
    }

    @Test
    fun samsungKeyboardOnAnotherManufacturerKeepsTheDefaultInputConnection() {
        useSamsungKeyboard()
        ShadowBuild.setManufacturer("Google")

        val connection = editText("Hello").onCreateInputConnection(EditorInfo())

        assertNotNull(connection)
        assertFalse(connection is SamsungInputConnection)
    }

    @Test
    fun emptyTextIsNotEnoughToFilter() {
        val editText = editText("")

        assertFalse(editText.enoughToFilter())
    }

    @Test
    fun editingTheTitleOfAnExistingInternoteLinkIsNotEnoughToFilter() {
        val link = SimplenoteLinkify.getNoteLink("abc")
        val editText = editText("[Title]$link")
        editText.setSelection(3)

        assertFalse(editText.enoughToFilter())
    }

    @Test
    fun bracketWithoutAnInternoteLinkAfterTheCursorIsEnoughToFilter() {
        val editText = editText("see [Ti] more")
        editText.setSelection(7)

        assertTrue(editText.enoughToFilter())
    }

    @Test
    fun choosingANoteReplacesTheSelectionWithItsLink() {
        val editText = editText("see [Ti more")
        editText.setSelection(8, 5)
        val cursor = mock<Bucket.ObjectCursor<Note>> {
            on { getColumnIndexOrThrow(Note.KEY_PROPERTY) } doReturn 3
            on { getString(3) } doReturn "note123"
        }
        val adapter = mock<Adapter> { on { getItem(4) } doReturn cursor }
        val parent = mock<AdapterView<Adapter>> { on { getAdapter() } doReturn adapter }

        editText.onItemClick(parent, editText, 4, 0L)

        assertEquals("see [" + SimplenoteLinkify.getNoteLink("123") + "more", editText.text.toString())
    }

    @Test
    fun insertChecklistOnASelectionEndingAtALineStartDropsTheTrailingEmptyLine() {
        val editText = editText("a\nb\n")
        editText.setSelection(0, 2)

        editText.insertChecklist()

        // The working text is "a\n": String.split drops the trailing empty string, so "b" gets no checkbox.
        assertEquals("- [ ] a\nb\n", editText.text.toString())
        assertEquals(2, editText.selectionStart)
    }

    @Test
    fun insertChecklistKeepsANonBreakingSpaceAfterTheCheckbox() {
        val editText = editText(" x")
        editText.setSelection(1)

        editText.insertChecklist()

        // String.trim() only strips characters up to ' ', so the non-breaking space is not leading whitespace.
        assertEquals("- [ ]  x", editText.text.toString())
    }

    @Test
    fun insertChecklistMovesLeadingControlCharactersBeforeTheCheckbox() {
        val editText = editText(" \u0001x")
        editText.setSelection(2)

        editText.insertChecklist()

        // String.trim() strips the control character, and indexOf() of the trimmed text counts it as leading space.
        assertEquals("  - [ ] x", editText.text.toString())
    }

    @Test
    fun detachingCancelsThePendingIconWindowUpdateAndALaterUpdateStillRuns() {
        val editText = attachedEditText("- [ ] Task\nplain")
        editText.processChecklists()
        idle()
        editText.text!!.removeSpan(imageSpans(editText).single())
        val plainStart = editText.text.toString().indexOf("plain")

        // An edit in a paragraph without '[' only schedules the icon window update.
        editText.processChecklists(plainStart, 1)
        (editText.parent as FrameLayout).removeView(editText)
        idle()

        assertEquals(0, imageSpans(editText).size)

        editText.processChecklists(plainStart, 1)
        idle()

        assertEquals(1, imageSpans(editText).size)
    }

    @Test
    fun scrollingWhileAttachedUpdatesTheIconWindow() {
        val editText = attachedEditText("- [ ] Task").withIconWindow()
        editText.processChecklists()
        idle()
        val observer = editText.viewTreeObserver
        editText.text!!.removeSpan(imageSpans(editText).single())

        dispatchScroll(observer)
        idle()

        assertEquals(1, imageSpans(editText).size)
    }

    @Test
    fun scrollingAfterDetachDoesNotUpdateTheIconWindow() {
        val editText = attachedEditText("- [ ] Task").withIconWindow()
        editText.processChecklists()
        idle()
        val observer = editText.viewTreeObserver
        (editText.parent as FrameLayout).removeView(editText)
        idle()
        editText.text!!.removeSpan(imageSpans(editText).single())

        dispatchScroll(observer)
        idle()

        assertEquals(0, imageSpans(editText).size)
    }

    private fun useSamsungKeyboard() {
        ShadowBuild.setManufacturer("samsung")
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
            "com.samsung.android.honeyboard/.service.HoneyBoardService"
        )
    }

    private fun dispatchScroll(observer: ViewTreeObserver) {
        val method = ViewTreeObserver::class.java.getDeclaredMethod("dispatchOnScrollChanged")
        method.isAccessible = true
        method.invoke(observer)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun attachedEditText(content: String): SimplenoteEditText {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)
        // Clearing focus moves it to the first focusable view, which must not be the editor.
        root.addView(View(activity).apply { isFocusable = true }, FrameLayout.LayoutParams(1, 1))
        val editText = SimplenoteEditText(ContextThemeWrapper(activity, ThemeUtils.getStyle(app))).also {
            it.setText(content)
            it.setOnChecklistErrorListener { error -> errors += error }
        }
        root.addView(editText, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
        return editText
    }

    private fun imageSpans(editText: SimplenoteEditText): List<ImageSpan> {
        val text = editText.text!!
        return text.getSpans(0, text.length, ImageSpan::class.java).toList()
    }
}
