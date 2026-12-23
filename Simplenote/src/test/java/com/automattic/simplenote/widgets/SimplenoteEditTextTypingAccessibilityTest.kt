package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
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
 * The editor tells accessibility services to read its checkboxes again only when a change can reach one. A service
 * keeps the nodes it read until then, so after every change it was not told about, the nodes must still be the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimplenoteEditTextTypingAccessibilityTest {
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun typingInANoteWithoutCheckboxesTellsNothing() {
        val screen = screen("A plain note\nwith two lines")

        screen.assertEdit(isTold = false) { commitText("a", 1) }
        screen.assertEdit(isTold = false) { deleteSurroundingText(1, 0) }
    }

    @Test
    fun typingBelowTheLastCheckboxTellsNothing() {
        val screen = screen("- [ ] first\nand a line below")

        screen.assertEdit(isTold = false) { commitText("a", 1) }
        screen.assertEdit(isTold = false) { commitText("\n", 1) }
    }

    @Test
    fun typingInAnItemTellsOfItsNewLabel() {
        val screen = screen("- [ ] first")

        screen.assertEdit(isTold = true) { commitText("a", 1) }
    }

    @Test
    fun typingAboveACheckboxTellsOfIt() {
        val screen = screen("a line above\n- [ ] first")

        screen.assertEdit(isTold = true, at = 1) { commitText("a", 1) }
    }

    @Test
    fun deletingTheLastCheckboxTellsThatItWentAway() {
        val screen = screen("a line above\n- [ ] first")

        screen.assertEdit(isTold = true) { deleteSurroundingText(screen.editor.length() - 12, 0) }
    }

    @Test
    fun typingACheckboxTellsOfIt() {
        val screen = screen("a line above")

        screen.assertEdit(isTold = true) { commitText("\n- [ ] new", 1) }
    }

    @Test
    fun randomEditsLeaveNoChangedCheckboxUntold() {
        var edits = 0
        var untold = 0
        app.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(null, "pasted\n- [x] item\n"))
        repeat(SEQUENCES) { sequence ->
            val random = Random(sequence)
            val screen = screen(NOTES[sequence % NOTES.size])
            var known = screen.nodes()
            val history = ArrayList<String>()
            repeat(STEPS) {
                val told = screen.layout.told
                history.add(screen.edit(random))
                val isTold = screen.layout.told > told
                idle()
                val nodes = screen.nodes()
                edits++
                if (!isTold) {
                    assertEquals("sequence $sequence: ${history.takeLast(5)}", known, nodes)
                    untold++
                }
                known = nodes
            }
        }

        assertTrue("$untold of $edits edits told nothing", untold > edits / 8)
    }

    private fun screen(content: String): Screen {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val layout = RecordingLayout(activity)
        activity.setContentView(layout)
        val editor = SimplenoteEditText(ContextThemeWrapper(activity, ThemeUtils.getStyle(app)))
        editor.setText(content)
        // As in the app, the text starts at the top and the editor is tall enough never to scroll itself.
        editor.gravity = Gravity.TOP
        layout.addView(editor, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        editor.processChecklists()
        idle()
        val typing = ChecklistTyping(editor)
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                typing.onTextChanged(this, start, count)
            }

            override fun afterTextChanged(s: Editable) = typing.afterTextChanged(s)
        })
        editor.setSelection(editor.length())
        return Screen(layout, editor)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private data class Node(val id: Int, val label: String, val isChecked: Boolean, val bounds: Rect)

    private inner class Screen(val layout: RecordingLayout, val editor: SimplenoteEditText) {
        private val connection: InputConnection = editor.onCreateInputConnection(EditorInfo())!!

        @Suppress("DEPRECATION")
        fun nodes(): List<Node> {
            val helper = ViewCompat.getAccessibilityDelegate(editor) as ChecklistAccessibilityHelper
            val ids = mutableListOf<Int>()
            helper.getVisibleVirtualViews(ids)
            return ids.map { id ->
                val node = requireNotNull(editor.accessibilityNodeProvider.createAccessibilityNodeInfo(id))
                val bounds = Rect().also { node.getBoundsInParent(it) }
                Node(id, node.contentDescription.toString(), node.isChecked, bounds)
            }
        }

        fun assertEdit(isTold: Boolean, at: Int = editor.length(), edit: InputConnection.() -> Unit) {
            idle()
            connection.setSelection(at, at)
            val known = nodes()
            val told = layout.told

            connection.edit()

            assertEquals(isTold, layout.told > told)
            idle()
            if (!isTold) {
                assertEquals(known, nodes())
            }
        }

        /** Makes one random edit the way a keyboard, the clipboard or the toolbar would, and describes it. */
        fun edit(random: Random): String {
            val length = editor.length()
            // Half of them at the end, where nothing may follow.
            val at = if (random.nextBoolean()) length else random.nextInt(length + 1)
            val action = random.nextInt(14)
            if (action < 11) {
                connection.setSelection(at, at)
            }
            with(connection) {
                when (action) {
                    0, 1, 2 -> commitText(LETTERS[random.nextInt(LETTERS.length)].toString(), 1)
                    3 -> commitText(" some longer words that wrap the line ", 1)
                    4 -> {
                        setComposingText("wo", 1)
                        setComposingText("wordier", 1)
                        setComposingText("w", 1)
                        finishComposingText()
                    }
                    5, 6 -> deleteSurroundingText(1 + random.nextInt(4), 0)
                    7 -> commitText("\n", 1)
                    8 -> commitText("\n- [ ] typed ", 1)
                    9 -> {
                        setSelection(at, minOf(length, at + random.nextInt(30)))
                        commitText("over", 1)
                    }
                    10 -> editor.onTextContextMenuItem(android.R.id.paste)
                    11 -> editor.onTextContextMenuItem(android.R.id.undo)
                    12 -> editor.onTextContextMenuItem(android.R.id.redo)
                    else -> editor.insertChecklist()
                }
            }
            return "action $action at $at"
        }
    }

    private class RecordingLayout(context: Context) : FrameLayout(context) {
        var told = 0
            private set

        override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE != 0
            ) {
                told++
            }
            return super.requestSendAccessibilityEvent(child, event)
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 20_000
        const val SEQUENCES = 24
        const val STEPS = 60
        const val LETTERS = "abcdefghij klmnop"
        val NOTES = listOf(
            "A plain paragraph at the top that wraps onto more lines than one\n- [ ] first\n- [x] second\n" +
                "a plain line after them",
            "- [ ] one\n- [ ] an item long enough that it wraps onto a second line of its own\nplain\n- [ ] \nend",
            "intro\n\n- [ ] only\n\nmuch more text\nand more\nand still more",
            "no checkboxes here\njust lines\nof text",
            "שלום עולם שלום עולם שלום עולם שלום\n- [ ] שלום\nlatin after"
        )
    }
}
