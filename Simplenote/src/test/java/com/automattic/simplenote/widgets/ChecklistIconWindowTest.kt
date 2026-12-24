package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.Layout
import android.text.ParcelableSpan
import android.text.SpanWatcher
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.ScaleXSpan
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ChecklistUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the icon window policy: a checklist keeps its [CenteredImageSpan] only while its placeholder is at or before
 * the limit, and image spans that belong to no checklist are never touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChecklistIconWindowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val window = ChecklistIconWindow(context)
    private val requestedStates = mutableListOf<Boolean>()

    @Test
    fun iconsExistOnlyUpToTheLimit() {
        val editable = checklists(false, true, false)
        val limit = startsOf(editable, CheckableSpan::class.java)[1]

        assertEquals(2, window.apply(editable, limit) { icon(it) })

        assertEquals(listOf(startsOf(editable, CheckableSpan::class.java)[0], limit), iconStarts(editable))
    }

    @Test
    fun movingTheLimitDownAddsIconsAndMovingItUpRemovesThem() {
        val editable = checklists(false, true, false, true)
        val checkboxes = startsOf(editable, CheckableSpan::class.java)

        window.apply(editable, checkboxes[1]) { icon(it) }
        assertEquals(checkboxes.take(2), iconStarts(editable))

        window.apply(editable, checkboxes[3]) { icon(it) }
        assertEquals(checkboxes, iconStarts(editable))

        window.apply(editable, checkboxes[0]) { icon(it) }
        assertEquals(checkboxes.take(1), iconStarts(editable))
    }

    @Test
    fun onlyCheckboxImageSpansAreTouched() {
        val editable = checklists(false, true)
        val checkbox = startsOf(editable, CheckableSpan::class.java)[0]
        val strayStart = editable.length + 1
        editable.append("\nstray")
        val stray = CenteredImageSpan(context, LabelledDrawable("stray"))
        editable.setSpan(stray, strayStart, strayStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        window.apply(editable, checkbox) { icon(it) }

        assertEquals(listOf(checkbox, strayStart), iconStarts(editable))
        assertSame(stray, editable.getSpans(strayStart, strayStart + 1, CenteredImageSpan::class.java).single())

        window.apply(editable, editable.length) { icon(it) }

        assertEquals(
            listOf(checkbox, startsOf(editable, CheckableSpan::class.java)[1], strayStart),
            iconStarts(editable)
        )
    }

    @Test
    fun iconFollowsTheCheckedState() {
        val editable = checklists(false, true)

        window.apply(editable, editable.length) { icon(it) }

        assertEquals(listOf(false, true), requestedStates)
        assertEquals(listOf("unchecked", "checked"), iconLabels(editable))
    }

    @Test
    fun applyReturnsZeroWhenNothingChanges() {
        val editable = checklists(false, true)
        window.apply(editable, editable.length) { icon(it) }
        requestedStates.clear()

        assertEquals(0, window.apply(editable, editable.length) { icon(it) })
        assertTrue(requestedStates.isEmpty())
        assertEquals(0, window.apply(SpannableStringBuilder(), 0) { icon(it) })
    }

    @Test
    fun limitOffsetWithoutALayoutIsTheWholeText() {
        assertEquals(42, window.limitOffset(null, 10, 20, 42))
        assertEquals(0, window.limitOffset(null, 10, 20, 0))
    }

    @Test
    fun limitOffsetIsTheEndOfTheLineContainingTheTargetOffset() {
        val text = "aa\nbb\ncc"
        val layout = layoutOf(text)

        assertEquals(6, window.limitOffset(layout, layout.getLineTop(1), 0, text.length))
        assertEquals(3, window.limitOffset(layout, -100, 100, text.length))
        assertEquals(text.length, window.limitOffset(layout, layout.height + 1_000, 0, text.length))
    }

    @Test
    fun limitOffsetReachesOnlyAQuarterOfTheViewportPastTheVisibleArea() {
        val text = "aa\nbb\ncc\ndd\neeff"
        val layout = layoutOf(text)
        val lineHeight = layout.getLineTop(1)

        // The visible bottom is the top of line 1 and the viewport is four lines tall, so a quarter of a viewport past
        // it still lands on line 2, whose end offset is 9. A full-viewport window would reach past the last line and
        // hand back the whole text, so this pins the window down to a quarter of the viewport.
        assertEquals(9, window.limitOffset(layout, lineHeight, 4 * lineHeight, text.length))
        assertEquals(text.length, window.limitOffset(layout, lineHeight, 16 * lineHeight, text.length))
    }

    /** Reflowing a paragraph that is most of the note costs more than recording every block of the note again. */
    @Test
    fun aParagraphIsStretchedOnlyWhileItIsASmallPartOfTheNote() {
        val long = "word ".repeat(20).trim()

        assertEquals(emptyList<Int>(), stretchedBelow(long, after = ""))
        assertTrue(stretchedBelow(long, after = "\nmore".repeat(60)).single() < long.length)
    }

    /** The stretch is only there to reflow, so a throw from whoever hears of it must not leave it in the note. */
    @Test
    fun theStretchIsTakenAwayWhenItsReflowThrows() {
        val editable = SpannableStringBuilder("item\nsecond line\nthird line")
        val failing = object : SpanWatcher {
            override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                if (isStretch(what)) error("reflow failed")
            }

            override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

            override fun onSpanChanged(text: Spannable, what: Any, ostart: Int, oend: Int, nstart: Int, nend: Int) =
                Unit
        }
        editable.setSpan(failing, 0, editable.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)

        assertThrows(IllegalStateException::class.java) {
            window.changeLineCountForAMoment(editable, layoutOf(editable.toString()))
        }

        assertEquals(0, editable.getSpans(0, editable.length, CharacterStyle::class.java).count(::isStretch))
    }

    @Test
    fun applyPerformsAtMostTwoGetSpansCallsOnLargeChecklistNote() {
        val delegate = checklists(*BooleanArray(500) { it % 2 == 0 })
        val editable = CountingEditable(delegate)
        val checkboxes = startsOf(delegate, CheckableSpan::class.java)
        val initialLimit = checkboxes[450]

        val added = window.apply(editable, initialLimit) { icon(it) }
        assertEquals(451, added)
        assertEquals(checkboxes.take(451), iconStarts(delegate))

        // Zero-change pass scrolled near the bottom.
        editable.resetGetSpansCount()
        assertEquals(0, window.apply(editable, initialLimit) { icon(it) })
        assertTrue("Expected at most 2 getSpans calls, got ${editable.getSpansCount}", editable.getSpansCount <= 2)

        // Incremental shift down (adds icons).
        editable.resetGetSpansCount()
        assertEquals(20, window.apply(editable, checkboxes[470]) { icon(it) })
        assertTrue("Expected at most 2 getSpans calls, got ${editable.getSpansCount}", editable.getSpansCount <= 2)
        assertEquals(checkboxes.take(471), iconStarts(delegate))

        // Incremental shift up (removes icons).
        editable.resetGetSpansCount()
        assertEquals(30, window.apply(editable, checkboxes[440]) { icon(it) })
        assertTrue("Expected at most 2 getSpans calls, got ${editable.getSpansCount}", editable.getSpansCount <= 2)
        assertEquals(checkboxes.take(441), iconStarts(delegate))
    }

    @Test
    fun applyReturnsEarlyWithSingleGetSpansCallWhenNoCheckboxesExist() {
        val editable = CountingEditable(SpannableStringBuilder("plain note\nwith no checklists"))
        editable.resetGetSpansCount()

        assertEquals(0, window.apply(editable, editable.length) { icon(it) })
        assertEquals(1, editable.getSpansCount)
    }

    @Test
    fun nonUnitAndZeroLengthSpansFollowSpannableOverlapRules() {
        val editable = SpannableStringBuilder("abcdef\nghijkl\nmnopqr")
        // Multi-character CheckableSpan [1, 4] covered by a multi-character CenteredImageSpan [2, 5].
        editable.setSpan(CheckableSpan(), 1, 4, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(
            CenteredImageSpan(context, LabelledDrawable("multi")),
            2,
            5,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        // Multi-character CheckableSpan [7, 10] with only an adjacent image span [10, 11] (must NOT count as overlap).
        editable.setSpan(CheckableSpan(), 7, 10, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(
            CenteredImageSpan(context, LabelledDrawable("adjacent")),
            10,
            11,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        // Zero-length CheckableSpan [15, 15] touching a unit-length image span [14, 15] (DOES overlap in Android).
        editable.setSpan(CheckableSpan(), 15, 15, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(
            CenteredImageSpan(context, LabelledDrawable("touching")),
            14,
            15,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val changed = window.apply(editable, editable.length) { icon(it) }

        assertEquals(1, changed)
        val addedAtMulti = editable.getSpans(7, 10, CenteredImageSpan::class.java)
        assertEquals(1, addedAtMulti.size)
        assertEquals(7, editable.getSpanStart(addedAtMulti[0]))
        assertEquals(10, editable.getSpanEnd(addedAtMulti[0]))
    }

    @Test
    fun benchmarkApplyOnLargeChecklistNote() {
        val editable = checklists(*BooleanArray(500) { it % 2 == 0 })
        val checkboxes = startsOf(editable, CheckableSpan::class.java)
        val nearBottomLimit = checkboxes[480]
        val iconDrawable = LabelledDrawable("bench")

        // Prime icons up to near the bottom.
        window.apply(editable, nearBottomLimit) { iconDrawable }

        // Warmup
        repeat(20) {
            window.apply(editable, nearBottomLimit) { iconDrawable }
        }

        val iterations = 200
        val noChangeStartNs = System.nanoTime()
        var noChangeTotal = 0
        repeat(iterations) {
            noChangeTotal += window.apply(editable, nearBottomLimit) { iconDrawable }
        }
        val noChangeElapsedMs = (System.nanoTime() - noChangeStartNs) / 1_000_000.0
        assertEquals(0, noChangeTotal)

        // Incremental window shifts oscillating by 5 checkboxes across 200 iterations.
        val shiftStartNs = System.nanoTime()
        var shiftChanges = 0
        repeat(iterations) { i ->
            val targetLimit = if (i % 2 == 0) checkboxes[485] else checkboxes[480]
            shiftChanges += window.apply(editable, targetLimit) { iconDrawable }
        }
        val shiftElapsedMs = (System.nanoTime() - shiftStartNs) / 1_000_000.0
        assertEquals(iterations * 5, shiftChanges)

        println(
            "ChecklistIconWindow.apply benchmark (500 checkboxes, $iterations iters): " +
                "noChange=${"%.2f".format(noChangeElapsedMs)}ms " +
                "(${"%.3f".format(noChangeElapsedMs / iterations)}ms/iter), " +
                "incrementalShift=${"%.2f".format(shiftElapsedMs)}ms " +
                "(${"%.3f".format(shiftElapsedMs / iterations)}ms/iter)"
        )
    }

    /**
     * Where the window stretches for a checklist with no letter or digit of its own, in a note of [above], that
     * checklist and [after].
     */
    private fun stretchedBelow(above: String, after: String): List<Int> {
        val editable = SpannableStringBuilder("$above\n")
        val box = editable.length
        editable.append(ChecklistUtils.CHAR_NO_BREAK_SPACE)
        editable.setSpan(CheckableSpan(), box, box + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.append(" ...$after")
        window.apply(editable, box) { icon(it) }

        val stretched = mutableListOf<Int>()
        val watcher = object : SpanWatcher {
            override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
                if (isStretch(what)) {
                    assertFalse("TextView tells a keyboard that follows the text of this one", what is ParcelableSpan)
                    stretched += start
                }
            }

            override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

            override fun onSpanChanged(text: Spannable, what: Any, ostart: Int, oend: Int, nstart: Int, nend: Int) =
                Unit
        }
        editable.setSpan(watcher, 0, editable.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        window.changeLineCountForAMoment(editable, layoutOf(editable.toString()))
        return stretched
    }

    private fun isStretch(what: Any) = (what as? CharacterStyle)?.underlying is ScaleXSpan

    private fun checklists(vararg states: Boolean): SpannableStringBuilder {
        val builder = SpannableStringBuilder()
        states.forEachIndexed { index, checked ->
            if (index > 0) {
                builder.append('\n')
            }
            val start = builder.length
            builder.append(ChecklistUtils.CHAR_NO_BREAK_SPACE)
            builder.setSpan(
                CheckableSpan().apply { isChecked = checked },
                start,
                start + 1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            builder.append(" item $index")
        }
        return builder
    }

    private fun icon(checked: Boolean): Drawable {
        requestedStates += checked
        return LabelledDrawable(if (checked) "checked" else "unchecked")
    }

    private fun iconStarts(editable: SpannableStringBuilder): List<Int> =
        startsOf(editable, CenteredImageSpan::class.java)

    private fun iconLabels(editable: SpannableStringBuilder): List<String> = iconStarts(editable).map { start ->
        val image = editable.getSpans(start, start + 1, CenteredImageSpan::class.java).single()
        (image.drawable as LabelledDrawable).label
    }

    private fun <T> startsOf(editable: SpannableStringBuilder, type: Class<T>): List<Int> =
        editable.getSpans(0, editable.length, type).map { editable.getSpanStart(it) }.sorted()

    private fun layoutOf(text: String): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, TextPaint(), 1_000)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .build()

    private class CountingEditable(private val delegate: SpannableStringBuilder) : Editable by delegate {
        var getSpansCount = 0
            private set

        fun resetGetSpansCount() {
            getSpansCount = 0
        }

        override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>?): Array<T> {
            getSpansCount++
            return delegate.getSpans(start, end, type)
        }
    }

    private class LabelledDrawable(val label: String) : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
