package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The editor only keeps a [CenteredImageSpan] checkbox for the checklists around the visible area, so the icons of a
 * scrolled note move with the viewport while the saved markdown never changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextChecklistIconWindowTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun checklistsFarBelowTheViewportHaveNoIcon() {
        val (scroll, editor) = editorInScrollView()
        editor.processChecklists()
        idleIconWindow()

        assertTrue("Expected a note taller than the viewport", editor.height > 4 * scroll.height)
        val text = requireNotNull(editor.text)
        assertTrue(iconStarts(text).contains(firstChecklistStart(text)))
        assertFalse(iconStarts(text).contains(lastChecklistStart(text)))
    }

    @Test
    fun scrollingToTheBottomGivesEveryChecklistAnIconBack() {
        val (scroll, editor) = editorInScrollView()
        editor.processChecklists()
        idleIconWindow()

        scroll.scrollTo(0, editor.height - scroll.height)
        editor.updateChecklistIconWindow()

        val text = requireNotNull(editor.text)
        assertEquals(checklistStarts(text), iconStarts(text).sorted())
    }

    @Test
    fun movingTheIconWindowDoesNotChangeTheSavedMarkdown() {
        val (scroll, editor) = editorInScrollView()
        editor.processChecklists()
        idleIconWindow()
        val atTop = editor.plainTextContent

        scroll.scrollTo(0, editor.height - scroll.height)
        editor.updateChecklistIconWindow()

        assertEquals(atTop, editor.plainTextContent)
    }

    @Test
    fun togglingAChecklistOutsideTheWindowStillUpdatesStateAndNotifies() {
        val (scroll, editor) = editorInScrollView()
        editor.processChecklists()
        idleIconWindow()
        scroll.scrollTo(0, 0)
        editor.updateChecklistIconWindow()

        val text = requireNotNull(editor.text)
        val checkable = requireNotNull(text.getSpans(0, text.length, CheckableSpan::class.java).maxByOrNull {
            text.getSpanStart(it)
        })
        assertFalse(iconStarts(text).contains(text.getSpanStart(checkable)))

        var toggledCount = 0
        editor.setOnCheckboxToggledListener { toggledCount++ }
        checkable.onClick(editor)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, toggledCount)
        assertTrue(checkable.isChecked)
        assertTrue(editor.plainTextContent.contains("- [x] item ${CHECKLIST_COUNT - 1}"))
    }

    private fun editorInScrollView(): Pair<NestedScrollView, SimplenoteEditText> {
        val scroll = NestedScrollView(context)
        val editor = SimplenoteEditText(context)
        editor.setText(noteContent())
        scroll.addView(editor)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, WIDTH, HEIGHT)
        return scroll to editor
    }

    private fun idleIconWindow() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun noteContent(): String =
        (0 until CHECKLIST_COUNT).joinToString("\n") { "- [ ] item $it" }

    private fun iconStarts(text: Editable): List<Int> =
        text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }

    private fun checklistStarts(text: Editable): List<Int> =
        text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()

    private fun firstChecklistStart(text: Editable): Int = checklistStarts(text).first()

    private fun lastChecklistStart(text: Editable): Int = checklistStarts(text).last()

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 200
        const val CHECKLIST_COUNT = 100
    }
}