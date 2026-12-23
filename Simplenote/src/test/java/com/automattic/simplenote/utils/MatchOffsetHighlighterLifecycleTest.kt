package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * Pins the instance lifecycle of [MatchOffsetHighlighter]: construction, start/stop driving the
 * background run, run() posting spans through the match listener, removeMatches() clearing only
 * the highlighter's own spans, and the byte-to-character mapping in getCharacterLocation().
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MatchOffsetHighlighterLifecycleTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(MarkerSpan()) }
    private lateinit var editText: SimplenoteEditText

    @Before
    fun setUp() {
        // The highlighter posts through the text view's handler, which is only non-null while
        // the view is attached to a window.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        editText = SimplenoteEditText(context)
        activity.setContentView(editText)
        clearMatchedSpans()
    }

    @After
    fun tearDown() {
        clearMatchedSpans()
    }

    @Test
    fun startRunsHighlightingOnAWorkerThreadAndPostsSpansToTheTextView() {
        editText.setText("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("1 0 6 5", 1)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, spansOn(editText.editableText).size)
        val span = spansOn(editText.editableText).single()
        assertEquals(6, editText.editableText.getSpanStart(span))
        assertEquals(11, editText.editableText.getSpanEnd(span))
    }

    @Test
    fun theWorkerThreadDoesNotReadTheLiveText() {
        val backgroundReads = Collections.synchronizedList(mutableListOf<String>())
        editText.setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence): Editable = object : SpannableStringBuilder(source) {
                override fun toString(): String {
                    if (Looper.myLooper() != Looper.getMainLooper()) {
                        backgroundReads.add(Thread.currentThread().name)
                    }
                    return super.toString()
                }
            }
        })
        editText.setText("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("1 0 6 5", 1)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<String>(), backgroundReads.toList())
        assertEquals(1, spansOn(editText.editableText).size)
    }

    @Test
    fun startWithEmptyMatchesDoesNotStartAThread() {
        editText.setText("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("", 1)
        highlighter.highlightMatches(null, 1)

        assertNull(workerThread(highlighter))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, spansOn(editText.editableText).size)
    }

    @Test
    fun stopDiscardsPostedHighlighting() {
        editText.setText("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("1 0 6 5", 1)
        highlighter.stop()
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, spansOn(editText.editableText).size)
    }

    @Test
    fun runWithoutATextViewDoesNothing() {
        val text = SpannableString("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, null)
        setState(highlighter, text, "1 0 6 5", 1)

        highlighter.run()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, spansOn(text).size)
    }

    @Test
    fun runPostsSpansThroughTheMatchListener() {
        val text = SpannableString("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)
        setState(highlighter, text, "1 0 6 5", 1)

        highlighter.run()
        shadowOf(Looper.getMainLooper()).idle()

        val spans = spansOn(text)
        assertEquals(1, spans.size)
        assertEquals(6, text.getSpanStart(spans[0]))
        assertEquals(11, text.getSpanEnd(spans[0]))
    }

    @Test
    fun highlightMatchesSkipsEntriesFromOtherColumns() {
        editText.setText("Lorem ipsum dolor sit amet")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("2 0 6 5", 1)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, spansOn(editText.editableText).size)
    }

    @Test
    fun highlightMatchesHandlesAstralCharacterOffsets() {
        editText.setText("😀 tail")
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("1 0 5 4", 1)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        val spans = spansOn(editText.editableText)
        assertEquals(1, spans.size)
        assertEquals(3, editText.editableText.getSpanStart(spans[0]))
        assertEquals(7, editText.editableText.getSpanEnd(spans[0]))
    }

    @Test
    fun removeMatchesClearsOnlyTheHighlighterSpans() {
        editText.setText("Lorem ipsum dolor sit amet")
        val unrelated = Any()
        editText.editableText.setSpan(unrelated, 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        highlighter.highlightMatches("1 0 6 5", 1)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, spansOn(editText.editableText).size)

        highlighter.removeMatches()

        assertEquals(0, spansOn(editText.editableText).size)
        assertEquals(0, editText.editableText.getSpanStart(unrelated))
        assertEquals(5, editText.editableText.getSpanEnd(unrelated))
    }

    @Test
    fun getCharacterLocationMapsAsciiByteOffsets() {
        val content = SpannableString("Lorem ipsum dolor")
        assertEquals(6, MatchOffsetHighlighter.getCharacterLocation(content, "Lorem ipsum dolor", 6))
    }

    @Test
    fun getCharacterLocationMapsMultibyteByteOffsets() {
        val content = SpannableString("café tail")
        assertEquals(5, MatchOffsetHighlighter.getCharacterLocation(content, "café tail", 6))
    }

    @Test
    fun getCharacterLocationMapsAstralCharacterByteOffsets() {
        val content = SpannableString("😀 tail")
        assertEquals(3, MatchOffsetHighlighter.getCharacterLocation(content, "😀 tail", 5))
    }

    @Test
    fun getCharacterLocationSubtractsCollapsedChecklistBytes() {
        val content = SpannableString("é\n\u00a0 café")
        assertEquals(4, MatchOffsetHighlighter.getCharacterLocation(content, "é\n- [ ] café", 9))
    }

    @Test
    fun getCharacterLocationReturnsZeroForInvalidInput() {
        val content = SpannableString("hello")
        assertEquals(0, MatchOffsetHighlighter.getCharacterLocation(null, "hello", 0))
        assertEquals(0, MatchOffsetHighlighter.getCharacterLocation(content, null, 0))
        assertEquals(0, MatchOffsetHighlighter.getCharacterLocation(content, "hello", -1))
        assertEquals(0, MatchOffsetHighlighter.getCharacterLocation(content, "hello", 100))
    }

    private fun spansOn(spannable: Spannable): List<MarkerSpan> =
        spannable.getSpans(0, spannable.length, MarkerSpan::class.java).toList()

    private class MarkerSpan

    private fun setState(highlighter: MatchOffsetHighlighter, spannable: SpannableString, matches: String, index: Int) {
        setField(highlighter, "mSpannable", spannable)
        setField(highlighter, "mSpannableCopy", SpannableString(spannable.toString()))
        setField(highlighter, "mMatches", matches)
        setField(highlighter, "mPlainText", spannable.toString())
        setField(highlighter, "mIndex", index)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun workerThread(highlighter: MatchOffsetHighlighter): Thread? {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mThread")
        field.isAccessible = true
        return field.get(highlighter) as Thread?
    }

    private fun awaitWorkerThread(highlighter: MatchOffsetHighlighter) {
        workerThread(highlighter)?.join(5000)
    }

    private fun clearMatchedSpans() {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mMatchedSpans")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(null) as MutableList<Any>).clear()
    }
}