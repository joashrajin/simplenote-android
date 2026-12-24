package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.UnderlineSpan
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the watchers that stand for the layout's and TextView's hear of the editor's text. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class IconQuietTextTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val watcher = Watcher()
    private val viewWatcher = ViewWatcher()
    private val icon = CenteredImageSpan(app, ColorDrawable())

    @Test
    fun anIconThatOnlyMovesIsNotReported() {
        val text = textWithAnIcon()

        text.insert(0, "ab")
        text.delete(0, 1)

        assertEquals(emptyList<Any>(), watcher.moved)
        assertEquals(emptyList<Any>(), viewWatcher.moved)
        assertEquals(3, text.getSpanStart(icon))
    }

    /** As on a platform that renamed one of the two, where the editor goes back to a window of icons. */
    @Test
    fun withOnlyOneWatcherRecognisedBothHearOfEveryMove() {
        for ((layoutName, viewName) in listOf(LAYOUT to "Renamed", "Renamed" to VIEW)) {
            watcher.moved.clear()
            viewWatcher.moved.clear()
            val text = textWithAnIcon(factory = IconQuietText.Factory(layoutName, viewName))

            text.insert(0, "ab")

            assertFalse(text.isQuiet)
            assertEquals(listOf<Any>(icon), watcher.moved)
            assertEquals(listOf<Any>(icon), viewWatcher.moved)
        }
    }

    @Test
    fun anIconThatIsAddedOrRemovedIsReported() {
        val text = textWithAnIcon()

        text.removeSpan(icon)
        text.setSpan(icon, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.delete(0, 1)

        assertEquals(listOf<Any>(icon, icon), watcher.removed.filter { it === icon })
        assertEquals(listOf<Any>(icon, icon), watcher.added.filter { it === icon })
        assertEquals(watcher.removed, viewWatcher.removed)
        assertEquals(watcher.added, viewWatcher.added)
    }

    @Test
    fun otherSpansThatMoveAreReported() {
        val text = textWithAnIcon()
        val underline = UnderlineSpan()
        text.setSpan(underline, 4, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        text.insert(0, "ab")

        assertEquals(listOf<Any>(underline), watcher.moved)
    }

    @Test
    fun anIconThatGrowsWithTheTextIsReported() {
        val text = textWithAnIcon(end = 4)

        text.insert(3, "ab")

        assertEquals(listOf<Any>(icon), watcher.moved)
    }

    @Test
    fun anIconPutSomewhereElseInTheMiddleOfAChangeIsReported() {
        val text = textWithAnIcon()
        text.setSpan(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    (s as Spannable).setSpan(icon, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                override fun afterTextChanged(s: Editable) = Unit
            },
            0,
            text.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )

        text.append("x")

        assertEquals(listOf<Any>(icon), watcher.moved)
    }

    @Test
    fun theWatcherIsFoundAndRemovedAsItself() {
        val text = textWithAnIcon()

        assertTrue(text.isQuiet)
        assertArrayEquals(arrayOf(watcher), text.getSpans(0, text.length, Watcher::class.java))
        assertEquals(0, text.getSpanStart(watcher))
        assertEquals(text.length, text.getSpanEnd(watcher))
        assertEquals(Spanned.SPAN_INCLUSIVE_INCLUSIVE, text.getSpanFlags(watcher))

        text.removeSpan(watcher)

        assertFalse(text.isQuiet)
        assertEquals(-1, text.getSpanStart(watcher))
    }

    @Test
    fun aForgottenLayoutHearsNothingMore() {
        val text = textWithAnIcon()

        text.forgetLayouts()
        text.insert(0, "ab")

        assertEquals(0, watcher.changes)
        assertFalse(text.isQuiet)
    }

    @Test
    fun copiedTextDoesNotTakeTheWatcherAlong() {
        val copy = IconQuietText(textWithAnIcon(), LAYOUT, VIEW)

        assertFalse(copy.isQuiet)
        assertNull(copy.getSpans(0, copy.length, Watcher::class.java).firstOrNull())
    }

    private fun textWithAnIcon(
        end: Int = 3,
        factory: IconQuietText.Factory = IconQuietText.Factory(LAYOUT, VIEW)
    ): IconQuietText {
        val text = factory.newEditable("a box here") as IconQuietText
        text.setSpan(watcher, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        text.setSpan(viewWatcher, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        text.setSpan(icon, 2, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    private abstract class Recorder : TextWatcher, SpanWatcher {
        val moved = mutableListOf<Any>()
        val added = mutableListOf<Any>()
        val removed = mutableListOf<Any>()
        var changes = 0

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            changes++
        }

        override fun afterTextChanged(s: Editable) = Unit

        override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
            if (what !is TextWatcher) added.add(what)
        }

        override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
            if (what !is TextWatcher) removed.add(what)
        }

        override fun onSpanChanged(text: Spannable, what: Any, ostart: Int, oend: Int, nstart: Int, nend: Int) {
            if (what !is TextWatcher) moved.add(what)
        }
    }

    private class Watcher : Recorder()

    private class ViewWatcher : Recorder()

    private companion object {
        val LAYOUT: String = Watcher::class.java.name
        val VIEW: String = ViewWatcher::class.java.name
    }
}
