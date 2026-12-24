package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Looper
import android.text.DynamicLayout
import android.text.Editable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector
import java.time.Duration
import java.util.Random

/**
 * Every checklist keeps its [CenteredImageSpan], and the layout is not told of the ones that only moved. So typing,
 * scrolling and jumping cost what the change itself costs, and the layout has to stay the one a fresh build gives.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], shadows = [ReflowCounter::class])
class SimplenoteEditTextQuietIconsTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private var drawnScrollY = 0

    @Before
    fun setUp() = ReflowCounter.reflows.clear()

    @Test
    @Config(qualifiers = "w384dp-h832dp-450dpi")
    fun openingGivesEveryCheckboxItsIconInTheBlocksOfAFreshLayout() {
        val (scroll, editor) = noteEditor()

        editor.setText(longNote())
        ReflowCounter.reflows.clear()
        editor.processChecklistsOutsideUndoHistory()
        settle(scroll)

        val partial = ReflowCounter.reflows.filter { it.before > 0 }
        assertEquals("Only whole layouts are built", emptyList<Reflow>(), partial)
        assertTrue("Expected a long checklist", checkboxes(editor) > 200)
        assertEquals(checkboxes(editor), icons(editor).size)
        assertTrue((editor.text as IconQuietText).isQuiet)
        val blocks = numberOfBlocks(editor)
        editor.fixLineSpacing()
        settle(scroll)
        assertEquals(numberOfBlocks(editor), blocks)
    }

    @Test
    fun jumpingToTheEndAndOpeningTheKeyboardBuildsNoLayoutAndAddsNoIcon() {
        val (scroll, editor) = openedNote()
        val layout = editor.layout
        val before = icons(editor)
        ReflowCounter.reflows.clear()

        editor.setSelection(editor.length())
        settle(scroll)
        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)

        assertCursorInView(scroll, editor)
        assertSame(layout, editor.layout)
        assertEquals(before, icons(editor))
        assertEquals(emptyList<Reflow>(), ReflowCounter.reflows)
    }

    @Test
    fun aKeyboardOpeningDuringTheScrollToTheCursorLeavesItInView() {
        val (scroll, editor) = openedNote()

        editor.setSelection(editor.length())
        scroll.viewTreeObserver.dispatchOnPreDraw()
        assertTrue("Expected the scroll still on its way", scroll.scrollY < editor.layout.height - HEIGHT)
        scroll.layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT / 2)
        settle(scroll)

        assertCursorInView(scroll, editor)
    }

    @Test
    fun scrollingCausesNoLayoutPass() {
        val scroll = activityScrollView()
        val editor = CountingEditor(scroll.context)
        attach(scroll, editor)
        open(scroll, editor, checklistNote())
        val layout = editor.layout
        val before = icons(editor)
        val passes = editor.layoutPasses
        val updates = editor.iconUpdates
        ReflowCounter.reflows.clear()

        for (y in (HEIGHT / 3)..layout.height step HEIGHT / 3) {
            scroll.scrollTo(0, y)
            settle(scroll)
            assertFalse(editor.isLayoutRequested)
        }

        assertEquals(passes, editor.layoutPasses)
        assertEquals("Scrolling has no icon to give or take away", updates, editor.iconUpdates)
        assertSame(layout, editor.layout)
        assertEquals(before, icons(editor))
        assertEquals(emptyList<Reflow>(), ReflowCounter.reflows)
    }

    @Test
    fun aLetterNearTheTopReflowsOneParagraph() {
        val (scroll, editor) = openedNote()
        typeAsTheFragmentDoes(editor)
        val at = editor.text.indexOf("plain 3") + 1
        editor.setSelection(at)
        settle(scroll)
        ReflowCounter.reflows.clear()

        editor.text.insert(at, "x")
        settle(scroll)

        // The others are of the title, which the fragment styles again after every change.
        assertEquals(listOf(Reflow(at, 0, 1)), ReflowCounter.reflows.filter { it.where > 0 })
        assertEquals(checkboxes(editor), icons(editor).size)
        assertSameAsFresh(editor, "after a letter")
    }

    /** A keystroke that draws the whole note again is what typing in a long list must not come to. */
    @Test
    fun editsAtTheTopMiddleAndEndRecordFewLinesAgain() {
        val (scroll, editor) = openedNote(checklistNote(200))
        typeAsTheFragmentDoes(editor)
        linesDrawnElsewhere(editor)

        for (where in listOf("plain 3", "plain 101", "plain 199")) {
            val at = editor.text.indexOf(where) + 1
            warmUp(scroll, editor, at)

            editor.text.insert(at, "x")
            settle(scroll)
            assertFewLinesToBeRecorded(editor, "after a letter at $where")

            editor.text.insert(at, "\n")
            settle(scroll)
            assertFewLinesToBeRecorded(editor, "after a new line at $where")
        }
    }

    @Test
    fun enterAfterAChecklistItemRecordsFewLinesAgain() {
        val (scroll, editor) = openedNoteWithIconsTallerThanItsLines(200)
        typeAsTheFragmentDoes(editor)
        val end = editor.text.indexOf("item 100") + "item 100".length
        warmUp(scroll, editor, end)
        val boxes = checkboxes(editor)

        editor.text.insert(end + 1, "\n")
        settle(scroll)

        assertEquals("Expected the list to go on", boxes + 1, checkboxes(editor))
        assertFewLinesToBeRecorded(editor, "after Enter in the list")
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    /** The paragraph reflowed to move the blocks is the first one there is something to wrap in. */
    @Test
    fun aNoteThatStartsWithoutAWordRecordsFewLinesAgainToo() {
        for (start in listOf("\n", "---\n\n", "a\n")) {
            val (scroll, editor) = openedNote(start + checklistNote(200))
            editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, SHORTER_THAN_AN_ICON_SP)
            settle(scroll)
            typeAsTheFragmentDoes(editor)
            // The first move gives that paragraph a block of its own, which records the rest of its block once.
            val first = editor.text.indexOf("item 50") + "item 50".length
            editor.setSelection(first)
            editor.text.insert(first, "\n")
            settle(scroll)
            val end = editor.text.indexOf("item 100") + "item 100".length
            warmUp(scroll, editor, end)

            editor.text.insert(end + 1, "\n")
            settle(scroll)

            assertFewLinesToBeRecorded(editor, "after Enter in a note that starts with $start")
            assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
        }
    }

    /** A line above the paragraph that is reflowed is not moved with the others, so none that draws may be there. */
    @Test
    fun aBoxThatComesAndGoesAboveSymbolsLeavesNoLineDrawnElsewhere() {
        for (start in listOf("\n---\n", "\n***\n", "\nx\n", "x\n\n---\n", "\n\uD83C\uDF89\n", "\n\n")) {
            val (scroll, editor) = openedNote(start + checklistNote(200))
            editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, SHORTER_THAN_AN_ICON_SP)
            typeAsTheFragmentDoes(editor)
            editor.setSelection(0)
            settle(scroll)
            val boxes = checkboxes(editor)
            linesDrawnElsewhere(editor)

            for (expected in listOf(boxes + 1, boxes)) {
                editor.insertChecklist()
                settle(scroll)

                assertEquals(expected, checkboxes(editor))
                // An empty line shows nothing wherever it was recorded.
                val shown = linesDrawnElsewhere(editor).filter { editor.text[editor.layout.getLineStart(it)] != '\n' }
                assertEquals("in a note that starts with $start", emptyList<Int>(), shown)
            }
        }
    }

    /** Icons that fit no line of theirs change its height only, so the blocks below are moved before the frame. */
    @Test
    fun iconsThatArriveWhileScrolledAwayLeaveTheViewWhereItIs() {
        val (scroll, editor) = openedNoteWithIconsTallerThanItsLines(200)
        editor.requestFocus()
        editor.setSelection(0)
        icons(editor).takeLast(3).forEach { editor.text.removeSpan(it) }
        settle(scroll)
        scroll.scrollTo(0, HEIGHT * 3)
        settle(scroll)
        linesDrawnElsewhere(editor)

        editor.updateChecklistIconWindow()
        settle(scroll)

        assertEquals(checkboxes(editor), icons(editor).size)
        assertEquals(HEIGHT * 3, scroll.scrollY)
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    @Test
    fun aBoxThatGoesRecordsFewLinesAgain() {
        val (scroll, editor) = openedNoteWithIconsTallerThanItsLines(200)
        typeAsTheFragmentDoes(editor)
        warmUp(scroll, editor, editor.text.getSpanStart(icons(editor)[3]) + 2)
        val box = editor.text.getSpanStart(icons(editor)[3])

        editor.text.delete(box, box + 1)
        settle(scroll)

        assertFewLinesToBeRecorded(editor, "after a box was deleted")
    }

    /** A first keystroke splits the block of lines it lands in, which are about 400 characters as a note opens. */
    private fun warmUp(scroll: NestedScrollView, editor: SimplenoteEditText, at: Int) {
        editor.setSelection(at)
        settle(scroll)
        editor.text.insert(at, "a")
        settle(scroll)
        linesDrawnElsewhere(editor)
        assertEquals(0, linesToBeRecorded(editor))
    }

    private fun assertFewLinesToBeRecorded(editor: SimplenoteEditText, what: String) {
        val recorded = linesToBeRecorded(editor)
        assertTrue("$recorded of ${editor.layout.lineCount} lines to be recorded $what", recorded <= FEW_LINES)
    }

    @Test
    fun aFewChecklistsInALongNoteKeepTheLayoutItOpenedWith() {
        val (scroll, editor) = noteEditor()
        editor.setText("- [ ] a\n" + "plain line\n".repeat(200))
        val layout = editor.layout

        editor.processChecklistsOutsideUndoHistory()
        settle(scroll)

        assertSame(layout, editor.layout)
        assertEquals(1, icons(editor).size)
    }

    @Test
    fun aLayoutThatStaysWhileANoteOpensGoesOnFollowingTheText() {
        val scroll = activityScrollView()
        // Without line spacing the editor cannot make TextView let go of its layout.
        val editor = SimplenoteEditText(scroll.context)
        attach(scroll, editor)

        editor.setText(checklistNote(200))
        editor.processChecklistsOutsideUndoHistory()
        settle(scroll)

        assertTrue((editor.text as IconQuietText).isQuiet)
        assertSameAsFresh(editor, "after opening")
        editor.text.insert(0, "new first line\n")
        settle(scroll)
        assertSameAsFresh(editor, "after an edit")
    }

    @Test
    @Config(sdk = [23, 26, 27, 28, 29, 30, 33, 34, 35])
    fun randomEditsGiveTheLayoutAFreshBuildGives() {
        for (seed in 1..SEEDS) {
            val scroll = activityScrollView()
            val editor = SimplenoteEditText(scroll.context)
            editor.setLineSpacing(LINE_SPACING, 1f)
            attach(scroll, editor)
            open(scroll, editor, checklistNote(30))
            typeAsTheFragmentDoes(editor)
            editor.requestFocus()
            val random = Random(seed.toLong())

            repeat(EDITS) { step ->
                val done = randomEdit(editor, random, step)
                settle(scroll)

                val what = "SDK ${Build.VERSION.SDK_INT}, seed $seed, edit $step, $done"
                assertSameAsFresh(editor, what)
                assertEquals(what, checkboxes(editor), icons(editor).size)
                assertTrue(what, (editor.text as IconQuietText).isQuiet)
            }
        }
    }

    @Test
    @Config(sdk = [29, 33, 35])
    fun randomEditsLeaveNoLineDrawnElsewhere() {
        for (seed in 1..SEEDS) {
            val (scroll, editor) = openedNoteWithIconsTallerThanItsLines()
            typeAsTheFragmentDoes(editor)
            editor.requestFocus()
            val random = Random(seed.toLong())
            linesDrawnElsewhere(editor)

            repeat(EDITS) { step ->
                val done = randomEdit(editor, random, step)
                settle(scroll)

                assertEquals("seed $seed, edit $step, $done", emptyList<Int>(), linesDrawnElsewhere(editor))
            }
        }
    }

    @Test
    fun deletingABoxLeavesNoLineDrawnElsewhere() {
        val (scroll, editor) = openedNoteWithIconsTallerThanItsLines()
        typeAsTheFragmentDoes(editor)
        linesDrawnElsewhere(editor)
        val box = editor.text.getSpanStart(icons(editor).first())
        val height = editor.layout.height
        val lines = editor.layout.lineCount

        editor.text.delete(box, box + 1)
        settle(scroll)

        assertTrue("Expected a shorter line", editor.layout.height < height)
        assertEquals(lines, editor.layout.lineCount)
        assertEquals(emptyList<Int>(), linesDrawnElsewhere(editor))
    }

    @Test
    fun aLayoutWatcherThatIsNotRecognisedLeavesTheWindowInCharge() =
        assertTheWindowIsInCharge(IconQuietText.Factory(layoutWatcherName = "android.text.RenamedWatcher"))

    @Test
    fun aViewWatcherThatIsNotRecognisedLeavesTheWindowInCharge() =
        assertTheWindowIsInCharge(IconQuietText.Factory(viewWatcherName = "android.widget.RenamedWatcher"))

    private fun assertTheWindowIsInCharge(factory: IconQuietText.Factory) {
        val scroll = activityScrollView()
        val editor = SimplenoteEditText(scroll.context)
        editor.setEditableFactory(factory)
        attach(scroll, editor)

        open(scroll, editor, checklistNote())

        assertFalse((editor.text as IconQuietText).isQuiet)
        assertTrue("Expected only the icons in view", icons(editor).size in 1 until checkboxes(editor) / 2)
        assertSameAsFresh(editor, "after opening")
        scroll.scrollTo(0, editor.layout.height - HEIGHT)
        settle(scroll)
        val last = editor.text.getSpans(0, editor.length(), CheckableSpan::class.java)
            .maxOf { editor.text.getSpanStart(it) }
        assertTrue(icons(editor).any { editor.text.getSpanStart(it) == last })
    }

    /** TextView takes its old watcher off a text by asking it for spans of that class, as the layout does. */
    @Test
    fun settingTextOverAndOverLeavesOneWatcherOfEach() {
        val (scroll, editor) = openedNote()

        repeat(50) {
            editor.setText("- [ ] box $it\nplain")
            editor.processChecklistsOutsideUndoHistory()
            editor.setText(editor.text)
            // A new layout of the same text takes the old one's watcher off it.
            editor.fixLineSpacing()
            settle(scroll)
        }

        val text = editor.text
        for (name in listOf("android.text.DynamicLayout\$ChangeWatcher", "android.widget.TextView\$ChangeWatcher")) {
            assertEquals(name, 1, text.getSpans(0, text.length, Class.forName(name)).size)
        }
        val all = text.getSpans(0, text.length, Any::class.java)
        assertEquals(2, all.count { it.javaClass.name.endsWith("QuietWatcher") })
    }

    @Test
    fun everyWayTextGetsIntoTheEditorKeepsIconMovesFromTheLayout() {
        val (scroll, editor) = noteEditor()
        fun assertQuiet(how: String) {
            settle(scroll)
            val text = editor.text
            assertTrue("$how gave ${text.javaClass.name}", text is IconQuietText)
            assertTrue(how, (text as IconQuietText).isQuiet)
        }

        editor.setText("- [ ] one\ntwo")
        editor.processChecklistsOutsideUndoHistory()
        assertQuiet("setText")

        editor.setText(SpannableStringBuilder("spanned"))
        assertQuiet("setText with spans")

        editor.setTextKeepState("kept")
        assertQuiet("setTextKeepState")

        editor.append(" appended")
        assertQuiet("append")

        val state = editor.onSaveInstanceState()
        editor.setText("")
        editor.onRestoreInstanceState(state)
        assertEquals("kept appended", editor.text.toString())
        assertQuiet("restored state")

        editor.inputType = editor.inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertQuiet("a new input type")

        editor.requestFocus()
        editor.setSelection(0)
        paste(editor, "- [ ] pasted\n")
        assertQuiet("paste")
        editor.onTextContextMenuItem(android.R.id.undo)
        assertQuiet("undo")
        editor.onTextContextMenuItem(android.R.id.redo)
        assertQuiet("redo")
    }

    private fun randomEdit(editor: SimplenoteEditText, random: Random, step: Int): String {
        val text = editor.text
        val at = random.nextInt(text.length + 1)
        editor.setSelection(at)
        return when (random.nextInt(EDIT_KINDS)) {
            0, 1 -> "insert at $at".also { text.insert(at, "ab") }
            2 -> "newline at $at".also { text.insert(at, "\n") }
            3 -> "typed checklist at $at".also { text.insert(at, "\n- [ ] new $step\n") }
            4 -> "paste at $at".also { paste(editor, "pasted\n- [x] done $step\n- [ ] to do") }
            5 -> "backspace at $at".also { if (at > 0) text.delete(at - 1, at) }
            6 -> "range delete at $at".also { text.delete(at, minOf(text.length, at + random.nextInt(60))) }
            7 -> "toggle".also {
                val boxes = text.getSpans(0, text.length, CheckableSpan::class.java)
                if (boxes.isNotEmpty()) boxes[random.nextInt(boxes.size)].onClick(editor)
            }
            8 -> "checklist button at $at".also { editor.insertChecklist() }
            9 -> "undo".also { editor.onTextContextMenuItem(android.R.id.undo) }
            else -> "redo".also { editor.onTextContextMenuItem(android.R.id.redo) }
        }
    }

    private fun paste(editor: SimplenoteEditText, content: String) {
        editor.context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(null, content))
        editor.onTextContextMenuItem(android.R.id.paste)
    }

    /** Only then does a box that comes or goes change the height of its line. */
    private fun openedNoteWithIconsTallerThanItsLines(
        lines: Int = 30
    ): Pair<NestedScrollView, SimplenoteEditText> {
        val (scroll, editor) = openedNote(checklistNote(lines))
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, SHORTER_THAN_AN_ICON_SP)
        settle(scroll)
        return scroll to editor
    }

    /** Compares the editor's layout, kept up to date change by change, with one built from the same text at once. */
    private fun assertSameAsFresh(editor: SimplenoteEditText, what: String) {
        val live = editor.layout
        assertEquals(what, lines(freshLayout(editor, SpannableStringBuilder(editor.text), live.width)), lines(live))
    }

    private fun freshLayout(editor: SimplenoteEditText, text: CharSequence, width: Int): Layout =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            DynamicLayout.Builder
                .obtain(text, editor.paint, width)
                .setLineSpacing(editor.lineSpacingExtra, editor.lineSpacingMultiplier)
                .setIncludePad(editor.includeFontPadding)
                .setBreakStrategy(editor.breakStrategy)
                .setHyphenationFrequency(editor.hyphenationFrequency)
                .setUseLineSpacingFromFallbacks(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            DynamicLayout(
                text,
                editor.paint,
                width,
                Layout.Alignment.ALIGN_NORMAL,
                editor.lineSpacingMultiplier,
                editor.lineSpacingExtra,
                editor.includeFontPadding
            )
        }

    /**
     * Where each line starts and how far it rises. Before Android 9 a partial reflow drops the line spacing of its last
     * line, whatever is done with the icons, so line tops are only compared from there on.
     */
    private fun lines(layout: Layout) = (0 until layout.lineCount).map {
        val top = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) layout.getLineTop(it) else 0
        listOf(layout.getLineStart(it), layout.getLineAscent(it), top)
    }

    private fun activityScrollView(): NestedScrollView {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        return NestedScrollView(activity)
    }

    private fun attach(scroll: NestedScrollView, editor: SimplenoteEditText) {
        scroll.addView(editor)
        (scroll.context as Activity).setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        settle(scroll)
    }

    /** The note editor's own layout, attached and laid out before it has a note, as on screen. */
    private fun noteEditor(): Pair<NestedScrollView, SimplenoteEditText> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val scroll = activity.layoutInflater.inflate(R.layout.fragment_note_editor, null) as NestedScrollView
        scroll.findViewById<View>(R.id.placeholder).visibility = View.GONE
        val editor = scroll.findViewById<SimplenoteEditText>(R.id.note_content)
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        settle(scroll)
        return scroll to editor
    }

    private fun openedNote(content: String = checklistNote()): Pair<NestedScrollView, SimplenoteEditText> {
        val (scroll, editor) = noteEditor()
        open(scroll, editor, content)
        editor.requestFocus()
        editor.setSelection(0)
        settle(scroll)
        return scroll to editor
    }

    private fun open(scroll: NestedScrollView, editor: SimplenoteEditText, content: String) {
        editor.setText(content)
        editor.processChecklistsOutsideUndoHistory()
        settle(scroll)
    }

    private fun checklistNote(lines: Int = 90) =
        (1..lines).joinToString("\n") { if (it % 2 == 0) "- [ ] item $it" else "plain $it" }

    private fun longNote() = StringBuilder("Long note for the release checks\n\n").apply {
        var i = 0
        while (length < LONG_NOTE_CHARS) {
            when (i % 5) {
                0 -> append("Paragraph $i with ordinary prose about plans, errands and ideas worth keeping.\n")
                1 -> append("- Bullet point $i for the list\n")
                2 -> append("- [ ] Checklist item $i\n")
                3 -> append("See https://example.com/notes/$i for details.\n")
                else -> append("\n")
            }
            i++
        }
    }.toString()

    /** Continues and converts checklists outside undo and redo, as the note editor does. */
    private fun typeAsTheFragmentDoes(editor: SimplenoteEditText) {
        val typing = ChecklistTyping(editor)
        editor.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) =
                typing.onTextChanged(this, start, count)

            override fun afterTextChanged(editable: Editable) {
                typing.afterTextChanged(editable)
                setTitleSpan(editable)
            }
        })
    }

    /** As NoteEditorFragment does after every change, which reflows the first paragraph twice. */
    private fun setTitleSpan(editable: Editable) {
        editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).forEach { editable.removeSpan(it) }
        val end = TextUtils.indexOf(editable, '\n').let { if (it < 0) editable.length else it }
        if (end > 0) editable.setSpan(RelativeSizeSpan(TITLE_SIZE), 0, end, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
    }

    /**
     * Draws frames as the screen does, which Robolectric does not do by itself: TextView follows the cursor just before
     * one is drawn, listeners hear of a scroll as it is drawn, and a smooth scroll moves as frames compute it.
     */
    private fun settle(scroll: NestedScrollView) = repeat(FRAMES) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        scroll.viewTreeObserver.dispatchOnPreDraw()
        if (scroll.scrollY != drawnScrollY) {
            drawnScrollY = scroll.scrollY
            val listeners = ViewTreeObserver::class.java.getDeclaredMethod("dispatchOnScrollChanged")
            listeners.apply { isAccessible = true }.invoke(scroll.viewTreeObserver)
        }
        scroll.computeScroll()
    }

    private fun assertCursorInView(scroll: NestedScrollView, editor: SimplenoteEditText) {
        var textTop = editor.totalPaddingTop
        var view: View = editor
        while (view !== scroll) {
            textTop += view.top
            view = view.parent as View
        }
        val line = editor.layout.getLineForOffset(editor.selectionEnd)
        val top = textTop + editor.layout.getLineTop(line) - scroll.scrollY
        val bottom = textTop + editor.layout.getLineBottom(line) - scroll.scrollY
        assertTrue("Cursor line at $top..$bottom of ${scroll.height}", top >= 0 && bottom <= scroll.height)
    }

    private fun icons(editor: SimplenoteEditText) =
        editor.text.getSpans(0, editor.length(), CenteredImageSpan::class.java)
            .sortedBy { editor.text.getSpanStart(it) }

    private fun checkboxes(editor: SimplenoteEditText) =
        editor.text.getSpans(0, editor.length(), CheckableSpan::class.java).size

    private fun numberOfBlocks(editor: SimplenoteEditText) =
        blocks(editor.layout as DynamicLayout, "getNumberOfBlocks") as Int

    private fun CharSequence.indexOf(part: String) = TextUtils.indexOf(this, part)

    private class CountingEditor(context: Context) : SimplenoteEditText(context) {
        var layoutPasses = 0
            private set
        var iconUpdates = 0
            private set

        override fun updateChecklistIconWindow() {
            iconUpdates++
            super.updateChecklistIconWindow()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            layoutPasses++
            super.onLayout(changed, left, top, right, bottom)
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 300
        const val FRAMES = 10
        const val SEEDS = 4
        const val EDITS = 60
        const val EDIT_KINDS = 11
        const val LINE_SPACING = 8f
        const val TITLE_SIZE = 1.3f
        const val LONG_NOTE_CHARS = 50_000
        const val SHORTER_THAN_AN_ICON_SP = 10f
        const val FEW_LINES = 20
    }
}

data class Reflow(val where: Int, val before: Int, val after: Int)

/** Notes each part of a layout that is built again. */
@Implements(DynamicLayout::class)
class ReflowCounter {
    @RealObject
    private lateinit var layout: DynamicLayout

    @Implementation
    protected fun reflow(text: CharSequence, where: Int, before: Int, after: Int) {
        reflows.add(Reflow(where, before, after))
        reflector(Original::class.java, layout).reflow(text, where, before, after)
    }

    @ForType(DynamicLayout::class)
    interface Original {
        @Direct
        fun reflow(text: CharSequence, where: Int, before: Int, after: Int)
    }

    companion object {
        val reflows = mutableListOf<Reflow>()
    }
}
