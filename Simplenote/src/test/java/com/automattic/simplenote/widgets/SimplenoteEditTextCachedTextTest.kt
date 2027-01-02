package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.os.Looper
import android.text.DynamicLayout
import android.text.style.CharacterStyle
import android.text.style.ScaleXSpan
import android.util.TypedValue
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * On screen the editor draws its text from blocks it has recorded before. DynamicLayout moves those blocks only when a
 * reflow changes the number of lines, while a checkbox icon changes a line's height alone, so the lines below a change
 * of icons can stay drawn where they were, over their neighbours. The layout itself stays right.
 *
 * These tests record the blocks the way a hardware canvas does and compare where each one is drawn with where the
 * layout has its first line.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextCachedTextTest {
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun linesFollowTheirPlaceWhenTheWindowTakesIconsAwayAndGivesThemBack() {
        assertNoBlockIsLeftBehind("item")
    }

    /** No letter or digit is left to reflow a paragraph with, in the checklists or above them. */
    @Test
    fun linesFollowTheirPlaceWhenTheNoteHasNoWords() {
        assertNoBlockIsLeftBehind("...", plain = "---")
    }

    /** Recording every block again would cost tens of milliseconds a frame while scrolling a long note. */
    @Test
    fun movingTheLinesBelowDoesNotRecordThemAgain() {
        val (_, editor) = attachedEditor("plain line", "item")
        convertWithEveryIcon(editor)
        linesDrawnElsewhere(editor)
        val before = height(editor)

        idle()

        assertTrue("Expected the window to take icons away", icons(editor) < LINES / 2)
        assertNotEquals("Expected the lines below to move", before, height(editor))
        assertEquals(false, isToBeRecordedAgain(editor, LINES - 2))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    @Test
    fun theStretchedCharacterCanComeFromAboveTheFirstChange() {
        val (_, editor) = attachedEditor("plain line", "...")
        convertWithEveryIcon(editor)
        linesDrawnElsewhere(editor)
        val before = height(editor)

        idle()

        assertTrue("Expected the window to take icons away", icons(editor) < LINES / 2)
        assertNotEquals("Expected the lines below to move", before, height(editor))
        assertEquals(false, isToBeRecordedAgain(editor, LINES - 2))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    /**
     * Enter adds a checklist in the window and pushes another one out of it. The two icons would leave the text height
     * as it was, which the block move goes by, if the new one did not come with its conversion.
     */
    @Test
    fun linesFollowTheirPlaceWhenEnterAddsAChecklistInTheMiddle() {
        val (_, editor) = attachedEditor("- [ ] item", "item")
        editor.processChecklists()
        idle()
        val windowed = icons(editor)
        assertTrue("Expected a note longer than the window", windowed < LINES)
        linesDrawnElsewhere(editor)

        // What Enter and the auto bullet leave behind, converted as the fragment's text watcher does it.
        val text = requireNotNull(editor.text)
        val at = text.indexOf('\n', text.indexOf('\n') + 1)
        text.insert(at, "\n- [ ] ")
        editor.processChecklists(at, "\n- [ ] ".length)

        assertEquals("Expected the conversion to give the new checklist its icon", windowed + 1, icons(editor))
        // A frame drawn before the window catches up.
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
        val converted = height(editor)
        idle()

        assertEquals("Expected the window to take one icon away", windowed, icons(editor))
        assertNotEquals("Expected the lines below to move", converted, height(editor))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    /** Where the icons fit their lines, as with large system fonts, they change no line's height. */
    @Test
    fun iconsThatFitTheirLinesLeaveAFocusedEditorWhereItWasScrolled() {
        val (scroll, editor) = attachedEditor("plain line", "item")
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, TALLER_THAN_AN_ICON_SP)
        editor.processChecklists()
        idle()
        editor.requestFocus()
        editor.setSelection(0)
        idle()
        val iconsAtTheTop = icons(editor)

        scroll.scrollTo(0, height(editor) / 2)
        val scrolled = scroll.scrollY
        val heightBefore = height(editor)
        editor.updateChecklistIconWindow()
        // The scroll back to a cursor is a smooth one, which only moves as frames compute it.
        repeat(FRAMES) {
            idle()
            scroll.computeScroll()
        }

        assertTrue("Expected the window to give icons", icons(editor) > iconsAtTheTop)
        assertEquals("Expected the icons to fit their lines", heightBefore, height(editor))
        assertEquals(scrolled, scroll.scrollY)
    }

    private fun attachedEditor(plain: String, item: String): Pair<NestedScrollView, SimplenoteEditText> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val scroll = NestedScrollView(activity)
        val editor = SimplenoteEditText(activity)
        editor.setText((1..LINES).joinToString("\n") { if (it % 2 == 0) "- [ ] $item" else plain })
        scroll.addView(editor)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        idle()
        return scroll to editor
    }

    private fun assertNoBlockIsLeftBehind(item: String, plain: String = "plain line") {
        val (scroll, editor) = attachedEditor(plain, item)

        convertWithEveryIcon(editor)
        assertEquals("Every checklist has its icon before the window runs", LINES / 2, icons(editor))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))

        val withEveryIcon = height(editor)
        idle()
        assertTrue("Expected the window to take icons away", icons(editor) < LINES / 2)
        assertNotEquals("Expected the lines below to move", withEveryIcon, height(editor))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))

        val before = icons(editor)
        val heightBefore = height(editor)
        scroll.scrollTo(0, height(editor) / 2)
        editor.updateChecklistIconWindow()
        idle()
        assertTrue("Expected the window to give icons back", icons(editor) > before)
        assertNotEquals("Expected the lines below to move", heightBefore, height(editor))
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))

        val text = requireNotNull(editor.text)
        assertEquals(0, text.getSpans(0, text.length, CharacterStyle::class.java).count { it.underlying is ScaleXSpan })
    }

    /** The conversion only gives the window its icons, so the ones it is to take away are added here. */
    private fun convertWithEveryIcon(editor: SimplenoteEditText) {
        editor.processChecklists()
        val text = requireNotNull(editor.text)
        val size = DisplayUtils.getChecklistIconSize(editor.context, false)
        ChecklistIconWindow(editor.context).apply(text, text.length) {
            requireNotNull(ContextCompat.getDrawable(editor.context, R.drawable.ic_checkbox_editor_unchecked_24dp))
                .apply { setBounds(0, 0, size, size) }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun height(editor: SimplenoteEditText) = requireNotNull(editor.layout).height

    private fun icons(editor: SimplenoteEditText): Int {
        val text = requireNotNull(editor.text)
        return text.getSpans(0, text.length, CenteredImageSpan::class.java).size
    }

    /** Draws a frame and returns the first line of every recorded block that is not where the layout puts it. */
    private fun linesDrawnElsewhere(editor: SimplenoteEditText): List<Int> {
        val textEditor = requireNotNull(field(TextView::class.java, editor, "mEditor"))
        val layout = editor.layout as DynamicLayout
        val frame = RenderNode("frame")
        // Taller than the text, so that every block is drawn however the editor was last measured.
        frame.setPosition(0, 0, editor.width, layout.height * 2)
        val canvas: RecordingCanvas = frame.beginRecording()
        val draw = textEditor.javaClass.declaredMethods.single { it.name == "drawHardwareAccelerated" }
        draw.isAccessible = true
        draw.invoke(textEditor, canvas, layout, null, null, null, editor.paint, 0, false)
        frame.endRecording()

        val lastLines = blocks(layout, "getBlockEndLines") as IntArray
        val slots = blocks(layout, "getBlockIndices") as IntArray
        val recorded = field(textEditor.javaClass, textEditor, "mTextRenderNodes") as Array<*>
        return (0 until blocks(layout, "getNumberOfBlocks") as Int).mapNotNull { block ->
            val firstLine = if (block == 0) 0 else lastLines[block - 1] + 1
            val node = requireNotNull(recorded.getOrNull(slots[block])) { "Line $firstLine was never drawn" }
            val drawn = field(node.javaClass, node, "renderNode") as RenderNode
            firstLine.takeIf { drawn.top != layout.getLineTop(firstLine) }
        }
    }

    private fun isToBeRecordedAgain(editor: SimplenoteEditText, line: Int): Boolean {
        val textEditor = requireNotNull(field(TextView::class.java, editor, "mEditor"))
        val layout = editor.layout as DynamicLayout
        val lastLines = blocks(layout, "getBlockEndLines") as IntArray
        val slots = blocks(layout, "getBlockIndices") as IntArray
        val recorded = field(textEditor.javaClass, textEditor, "mTextRenderNodes") as Array<*>
        val node = requireNotNull(recorded.getOrNull(slots[lastLines.indexOfFirst { it >= line }])) {
            "Line $line was never drawn"
        }
        return field(node.javaClass, node, "isDirty") as Boolean
    }

    private fun field(owner: Class<*>, target: Any, name: String): Any? =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun blocks(layout: DynamicLayout, getter: String): Any =
        requireNotNull(DynamicLayout::class.java.getDeclaredMethod(getter).apply { isAccessible = true }.invoke(layout))

    private companion object {
        const val LINES = 60
        const val WIDTH = 400
        const val HEIGHT = 300
        const val TALLER_THAN_AN_ICON_SP = 60f
        const val FRAMES = 10
    }
}
