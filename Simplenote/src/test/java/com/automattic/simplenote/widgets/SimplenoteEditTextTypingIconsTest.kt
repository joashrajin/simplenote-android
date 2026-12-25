package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.random.Random

/**
 * A plain insertion does not look at every checklist again when the icon window moves over none. Whatever was typed,
 * the icons must be those a full recalculation gives: exactly the checklists up to the window's limit. Native graphics
 * wrap the lines as a device does, so typing moves checklists across that limit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimplenoteEditTextTypingIconsTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun typingWordsOnOneLineDoesNotRecalculate() {
        val screen = screen()
        screen.connection.setSelection(3, 3)
        val recalculations = screen.editor.recalculations

        "ab".forEach { screen.step { commitText(it.toString(), 1) } }
        screen.step { setComposingText("c", 1) }
        screen.step { setComposingText("cd", 1) }

        assertEquals(recalculations, screen.editor.recalculations)
        screen.assertIconsAreThoseOfTheWindow("after typing")
    }

    @Test
    fun typingThatWrapsChecklistsPastTheLimitTakesTheirIconsAway() {
        val screen = screen()
        screen.connection.setSelection(3, 3)
        val icons = screen.icons().size

        repeat(30) {
            screen.step { commitText("words ", 1) }
            screen.assertIconsAreThoseOfTheWindow("after word $it")
        }

        assertTrue("Expected checklists to have left the window", screen.icons().size < icons)
    }

    @Test
    fun typingAtTheEndOfTheNoteDoesNotRecalculate() {
        val screen = screen("Title\n- [ ] one\n- [ ] two")
        val end = screen.editor.length()
        screen.connection.setSelection(end, end)
        val recalculations = screen.editor.recalculations

        "ab".forEach { screen.step { commitText(it.toString(), 1) } }
        screen.step { setComposingText("c", 1) }
        screen.step { setComposingText("cd", 1) }

        assertEquals(recalculations, screen.editor.recalculations)
        screen.assertIconsAreThoseOfTheWindow("after typing at the end")
    }

    @Test
    fun typingAtTheLimitPushesTheChecklistThereOutOfTheWindow() {
        // Every line is a short checklist, so the window ends where one starts, and that one is in it.
        val screen = screen((0 until LINES).joinToString("\n") { "- [ ] $it" })
        val limit = screen.limit()
        assertEquals(limit, screen.icons().last())
        screen.connection.setSelection(limit, limit)

        screen.step { commitText("a", 1) }

        screen.assertIconsAreThoseOfTheWindow("after typing at the limit")
        assertEquals(limit, screen.limit())
        assertFalse(limit + 1 in screen.icons())
    }

    @Test
    fun aCheckboxPutInAsItIsRecalculates() {
        val box = SpannableString("\u00a0").apply { setSpan(CheckableSpan(), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

        assertRecalculates { commitText(box, 1) }
    }

    @Test
    fun deletingRecalculates() {
        assertRecalculates { deleteSurroundingText(1, 0) }
    }

    @Test
    fun composingTextThatShrinksRecalculates() {
        val screen = screen()
        screen.connection.setSelection(3, 3)
        screen.step { setComposingText("abc", 1) }

        screen.assertNextStepRecalculates { setComposingText("a", 1) }
    }

    @Test
    fun aLineBreakRecalculates() {
        assertRecalculates { commitText("\n", 1) }
    }

    @Test
    fun aTypedChecklistRecalculates() {
        assertRecalculates { commitText("\n- [ ] new", 1) }
    }

    @Test
    fun pasteUndoAndRedoRecalculate() {
        val screen = screen()
        screen.connection.setSelection(3, 3)
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, "pasted"))

        screen.assertNextStepRecalculates { screen.editor.onTextContextMenuItem(android.R.id.paste) }
        screen.assertNextStepRecalculates { screen.editor.onTextContextMenuItem(android.R.id.undo) }
        screen.assertNextStepRecalculates { screen.editor.onTextContextMenuItem(android.R.id.redo) }
    }

    @Test
    fun aHeldLimitRecalculates() {
        // No checklist follows the first line, so only the hold asks for a look at them all.
        val screen = screen("- [ ] one\n" + (0 until LINES).joinToString("\n") { "Plain line $it" })
        screen.connection.setSelection(3, 3)
        screen.step { commitText("a", 1) }
        val recalculations = screen.editor.recalculations

        screen.editor.scrollViewportToOffset(screen.scroll, screen.editor.length(), false)

        assertTrue(screen.editor.recalculations > recalculations)
    }

    @Test
    fun scrollingAndViewportChangesInAWindowRecalculate() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = CountingEditText(activity)
        val scroll = NestedScrollView(activity)
        editor.setText(note())
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        layOut(scroll, HEIGHT)
        editor.processChecklists()
        idle()
        var recalculations = editor.recalculations

        scroll.scrollTo(0, 1)
        // What the window does once a frame in which something scrolled has been drawn.
        ViewTreeObserver::class.java.getDeclaredMethod("dispatchOnScrollChanged")
            .apply { isAccessible = true }
            .invoke(editor.viewTreeObserver)
        idle()
        assertTrue("after a scroll", editor.recalculations > recalculations)
        recalculations = editor.recalculations

        layOut(scroll, HEIGHT + 1)
        idle()
        assertTrue("after the viewport changed", editor.recalculations > recalculations)
    }

    @Test
    fun randomEditsLeaveTheIconsAFullRecalculationGives() {
        var updates = 0
        var recalculations = 0
        repeat(SEQUENCES) { sequence ->
            val random = Random(sequence)
            // Every other note is short enough to end inside the window.
            val screen = screen(note(if (sequence % 2 == 0) LINES else SHORT_LINES))
            val history = ArrayList<String>()
            repeat(STEPS) {
                history.add(screen.edit(random))
                screen.assertIconsAreThoseOfTheWindow("sequence $sequence: ${history.takeLast(5)}")
            }
            updates += screen.updatesAfterEdits
            recalculations += screen.recalculationsAfterEdits
        }

        assertTrue("$recalculations recalculations in $updates updates after edits", recalculations < updates * 3 / 4)
    }

    private fun assertRecalculates(edit: InputConnection.() -> Unit) {
        val screen = screen()
        screen.connection.setSelection(3, 3)
        screen.step { commitText("a", 1) }

        screen.assertNextStepRecalculates(edit)
    }

    private fun screen(content: String = note()): Screen {
        val editor = CountingEditText(context)
        val scroll = NestedScrollView(context)
        editor.setText(content)
        scroll.addView(editor)
        layOut(scroll, HEIGHT)
        editor.processChecklists()
        idle()
        layOut(scroll, HEIGHT)
        val typing = ChecklistTyping(editor)
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                typing.onTextChanged(this, start, count)
            }

            override fun afterTextChanged(s: Editable) = typing.afterTextChanged(s)
        })
        editor.updateChecklistIconWindow()
        return Screen(scroll, editor)
    }

    private inner class Screen(val scroll: NestedScrollView, val editor: CountingEditText) {
        val connection: InputConnection = editor.onCreateInputConnection(EditorInfo())!!
        private val text: Editable get() = editor.text!!

        // What the edits themselves asked for, without the updates that the assertions run.
        var updatesAfterEdits = 0
            private set
        var recalculationsAfterEdits = 0
            private set

        fun icons(): List<Int> =
            text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }.sorted()

        fun limit(): Int = ChecklistIconWindow(context)
            .limitOffset(editor.layout, scroll.scrollY - editor.top + scroll.height, scroll.height, text.length)

        private fun checklistsInTheWindow(): List<Int> {
            val limit = limit()
            return text.getSpans(0, text.length, CheckableSpan::class.java)
                .map { text.getSpanStart(it) }
                .filter { it <= limit }
                .sorted()
        }

        /** The window is computed from the layout the update finds, before the icons it moves change that layout. */
        fun step(edit: InputConnection.() -> Unit) {
            val updates = editor.updates
            val recalculations = editor.recalculations
            connection.edit()
            layOut(scroll, HEIGHT)
            idle()
            updatesAfterEdits += editor.updates - updates
            recalculationsAfterEdits += editor.recalculations - recalculations
        }

        fun assertIconsAreThoseOfTheWindow(message: String) {
            layOut(scroll, HEIGHT)
            val expected = checklistsInTheWindow()
            editor.updateChecklistIconWindow()
            assertEquals(message, expected, icons())
        }

        fun assertNextStepRecalculates(edit: InputConnection.() -> Unit) {
            val recalculations = editor.recalculations
            step(edit)
            assertTrue(editor.recalculations > recalculations)
        }

        /** Makes one random edit the way a keyboard, the clipboard, the toolbar or a finger would. */
        fun edit(random: Random): String {
            // Mostly near the top, where the window's limit is within reach of what is typed, and often right at that
            // limit or at the end.
            val at = when (random.nextInt(8)) {
                0 -> text.length
                1 -> limit()
                2 -> random.nextInt(text.length + 1)
                else -> random.nextInt(minOf(text.length, NEAR) + 1)
            }
            val action = random.nextInt(14)
            if (action < 11) {
                connection.setSelection(at, at)
            }
            var description = "action $action at $at"
            step {
                when (action) {
                    0, 1, 2, 3 -> commitText(LETTERS[random.nextInt(LETTERS.length)].toString(), 1)
                    4 -> commitText(" some longer words ".repeat(1 + random.nextInt(4)), 1)
                    5 -> {
                        setComposingText("wo", 1)
                        setComposingText("wor", 1)
                        setComposingText("wordier and wordier", 1)
                        finishComposingText()
                    }
                    6 -> {
                        setComposingText("composed text", 1)
                        setComposingText("c", 1)
                        finishComposingText()
                    }
                    7 -> deleteSurroundingText(1 + random.nextInt(6), 0)
                    8 -> commitText("\n", 1)
                    9 -> commitText("\n- [ ] typed ", 1)
                    10 -> {
                        setSelection(at, minOf(text.length, at + random.nextInt(40)))
                        commitText("over", 1)
                    }
                    11 -> editor.onTextContextMenuItem(android.R.id.undo)
                    12 -> editor.onTextContextMenuItem(android.R.id.redo)
                    else -> {
                        val y = random.nextInt(editor.height)
                        scroll.scrollTo(0, y)
                        description = "scroll to $y"
                    }
                }
            }
            return description
        }
    }

    private fun layOut(scroll: NestedScrollView, height: Int) {
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, height)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun note(lines: Int = LINES): String = (0 until lines).joinToString("\n") {
        if (it % 4 == 0) "Paragraph $it of plain words that is long enough to wrap" else "- [ ] item $it"
    }

    private class CountingEditText(context: Context) : SimplenoteEditText(context) {
        var updates = 0
            private set
        var recalculations = 0
            private set

        override fun updateChecklistIconWindow() {
            updates++
            super.updateChecklistIconWindow()
        }

        override fun recalculateChecklistIcons(editable: Editable, limit: Int): Int {
            recalculations++
            return super.recalculateChecklistIcons(editable, limit)
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 200
        const val LINES = 80
        const val SHORT_LINES = 6
        const val NEAR = 600
        const val SEQUENCES = 20
        const val STEPS = 80
        const val LETTERS = "abcdefghij klmnop"
    }
}
