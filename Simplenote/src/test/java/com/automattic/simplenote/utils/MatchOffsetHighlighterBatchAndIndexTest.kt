package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MatchOffsetHighlighterBatchAndIndexTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(MarkerSpan()) }
    private lateinit var editText: SimplenoteEditText

    private class MarkerSpan

    private class CountingHandler(looper: Looper) : Handler(looper) {
        val postedCount = AtomicInteger(0)

        override fun sendMessageAtTime(msg: Message, uptimeMillis: Long): Boolean {
            postedCount.incrementAndGet()
            return super.sendMessageAtTime(msg, uptimeMillis)
        }
    }

    @Before
    fun setUp() {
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
    fun highlightMatchesMatchesMixedAsciiMultibyteEmojiAndMultipleCollapsedChecklists() {
        val plainText = buildString {
            append("Start café\n")
            append("- [ ] first résumé 😀 café\n")
            append("  - [x] second 日本語 café\n")
            append("-\t[X] third मुक्त café\n")
            append("-     [ ] fourth 🚀🌟 café")
        }
        val displayText = buildString {
            append("Start café\n")
            append("${ChecklistUtils.CHAR_NO_BREAK_SPACE} first résumé 😀 café\n")
            append("  ${ChecklistUtils.CHAR_NO_BREAK_SPACE} second 日本語 café\n")
            append("${ChecklistUtils.CHAR_NO_BREAK_SPACE} third मुक्त café\n")
            append("${ChecklistUtils.CHAR_NO_BREAK_SPACE} fourth 🚀🌟 café")
        }

        val target = "café"
        val targetBytes = target.toByteArray(StandardCharsets.UTF_8).size
        val matchEntries = mutableListOf<String>()
        var searchFrom = 0
        while (true) {
            val idx = plainText.indexOf(target, searchFrom)
            if (idx < 0) break
            val byteStart = plainText.substring(0, idx).toByteArray(StandardCharsets.UTF_8).size
            matchEntries.add("1 0 $byteStart $targetBytes")
            searchFrom = idx + target.length
        }
        assertEquals(5, matchEntries.size)

        val spannable = SpannableString(displayText)
        val received = mutableListOf<Pair<Int, Int>>()
        MatchOffsetHighlighter.highlightMatches(
            spannable,
            matchEntries.joinToString(" "),
            plainText,
            1,
            spanFactory
        ) { _, _, start, end ->
            received.add(start to end)
        }

        assertEquals(5, received.size)
        for ((start, end) in received) {
            assertEquals(target, displayText.substring(start, end))
        }
    }

    @Test
    fun highlightMatchesHandlesUnsortedAndOverlappingOffsetsInCallbackOrder() {
        val plainText = "é\n- [ ] alpha beta\n- [x] 😀 alpha beta"
        val box = ChecklistUtils.CHAR_NO_BREAK_SPACE
        val displayText = "é\n$box alpha beta\n$box 😀 alpha beta"

        fun bytePos(substr: String, startIndex: Int = 0): Int {
            val idx = plainText.indexOf(substr, startIndex)
            return plainText.substring(0, idx).toByteArray(StandardCharsets.UTF_8).size
        }

        val firstAlpha = bytePos("alpha")
        val firstAlphaBeta = firstAlpha
        val secondAlpha = bytePos("alpha", plainText.indexOf("alpha") + 1)
        val firstBeta = bytePos("beta")

        // Deliberately unsorted + overlapping: secondAlpha, firstBeta,
        // firstAlphaBeta (overlaps firstAlpha & firstBeta), firstAlpha
        val matches = listOf(
            "1 0 $secondAlpha 5",
            "1 0 $firstBeta 4",
            "1 0 $firstAlphaBeta 10",
            "1 0 $firstAlpha 5"
        ).joinToString(" ")

        val spannable = SpannableString(displayText)
        val received = mutableListOf<String>()
        MatchOffsetHighlighter.highlightMatches(spannable, matches, plainText, 1, spanFactory) { _, _, start, end ->
            received.add(displayText.substring(start, end))
        }

        assertEquals(listOf("alpha", "beta", "alpha beta", "alpha"), received)
    }

    @Test
    fun highlightMatchesSkipsOutOfBoundsAndOtherColumnsAndStopsOnMalformedGroup() {
        val text = SpannableString("hello café world")
        val plain = text.toString()
        val totalBytes = plain.toByteArray(StandardCharsets.UTF_8).size
        val matches = listOf(
            "0 0 0 5", // wrong column
            "1 0 -1 5", // negative start
            "1 0 ${totalBytes + 1} 5", // start past end
            "1 0 6 5", // valid "café"
            "1 0 bad 5", // malformed -> stops processing
            "1 0 12 5" // must not be processed after malformed group
        ).joinToString(" ")

        val received = mutableListOf<Pair<Int, Int>>()
        MatchOffsetHighlighter.highlightMatches(text, matches, plain, 1, spanFactory) { _, _, start, end ->
            received.add(start to end)
        }

        assertEquals(listOf(6 to 10), received)
        assertEquals("café", plain.substring(received[0].first, received[0].second))
    }

    @Test
    fun instanceHighlighterPostsBatchedRunnablesForLargeNote() {
        val matchCount = 1_000
        val keyword = "café"
        val keywordBytes = keyword.toByteArray(StandardCharsets.UTF_8).size
        val plainBuilder = StringBuilder(110_000)
        val displayBuilder = StringBuilder(110_000)
        val matchesBuilder = StringBuilder(matchCount * 16)
        val expectedRanges = ArrayList<Pair<Int, Int>>(matchCount)

        var currentByteOffset = 0
        for (i in 0 until matchCount) {
            val isChecklist = (i % 5 == 0)
            val prefixPlain = if (isChecklist) "- [ ] " else ""
            val prefixDisplay = if (isChecklist) "${ChecklistUtils.CHAR_NO_BREAK_SPACE} " else ""
            val middle = "résumé 😀 日本語 "

            plainBuilder.append(prefixPlain).append(middle)
            displayBuilder.append(prefixDisplay).append(middle)
            currentByteOffset += (prefixPlain + middle).toByteArray(StandardCharsets.UTF_8).size

            if (matchesBuilder.isNotEmpty()) matchesBuilder.append(' ')
            matchesBuilder.append("1 0 ").append(currentByteOffset).append(' ').append(keywordBytes)

            val expectedStart = displayBuilder.length
            val expectedEnd = expectedStart + keyword.length
            expectedRanges.add(expectedStart to expectedEnd)

            val tail = "$keyword lorem ipsum dolor sit amet consectetur adipiscing elit\n"
            plainBuilder.append(tail)
            displayBuilder.append(tail)
            currentByteOffset += tail.toByteArray(StandardCharsets.UTF_8).size
        }

        val plainText = plainBuilder.toString()
        val displayText = displayBuilder.toString()
        val spannable = SpannableStringBuilder(displayText)

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, editTextSpy)
        highlighter.highlightMatches(matchesBuilder.toString(), 1, plainText)
        awaitWorkerThread(highlighter)

        val expectedBatches = (matchCount + MatchOffsetHighlighter.SPAN_BATCH_SIZE - 1) /
            MatchOffsetHighlighter.SPAN_BATCH_SIZE
        assertTrue(
            "Expected at most $expectedBatches posted runnables, got ${countingHandler.postedCount.get()}",
            countingHandler.postedCount.get() in 1..expectedBatches
        )

        shadowOf(Looper.getMainLooper()).idle()

        val spans = spannable.getSpans(0, spannable.length, MarkerSpan::class.java)
            .sortedBy { spannable.getSpanStart(it) }
        assertEquals(matchCount, spans.size)
        for (i in 0 until matchCount) {
            assertEquals(expectedRanges[i].first, spannable.getSpanStart(spans[i]))
            assertEquals(expectedRanges[i].second, spannable.getSpanEnd(spans[i]))
        }
    }

    @Test
    fun stopCancelsMidBatchAndDiscardsRemainingBatches() {
        val matchCount = MatchOffsetHighlighter.SPAN_BATCH_SIZE * 2 + 10
        val line = "match "
        val plainText = line.repeat(matchCount)
        val spannable = SpannableStringBuilder(plainText)
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val createdCount = AtomicInteger(0)
        lateinit var highlighter: MatchOffsetHighlighter
        val cancellingFactory = MatchOffsetHighlighter.SpanFactory {
            val n = createdCount.incrementAndGet()
            if (n == 5) {
                highlighter.stop()
            }
            arrayOf(MarkerSpan())
        }

        highlighter = MatchOffsetHighlighter(cancellingFactory, editTextSpy)
        highlighter.highlightMatches(matches, 1, plainText)
        awaitWorkerThread(highlighter)

        // Multiple batches were queued before the main looper drained.
        assertEquals(3, countingHandler.postedCount.get())

        shadowOf(Looper.getMainLooper()).idle()

        // The 5th span triggered stop(); remaining spans in batch 1 and all of batches 2 & 3 were skipped.
        val appliedSpans = spannable.getSpans(0, spannable.length, MarkerSpan::class.java)
        assertEquals(5, appliedSpans.size)
    }

    @Test
    fun newHighlightMatchesCallDiscardsStaleQueuedBatchesFromPreviousRun() {
        val text = "alpha beta gamma"
        val spannable = SpannableStringBuilder(text)

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, editTextSpy)
        // First run queues a batch for "alpha" (0..5), but main looper has not drained yet.
        highlighter.highlightMatches("1 0 0 5", 1, text)
        awaitWorkerThread(highlighter)

        // Second run supersedes the first with "gamma" (11..16).
        highlighter.highlightMatches("1 0 11 5", 1, text)
        awaitWorkerThread(highlighter)

        shadowOf(Looper.getMainLooper()).idle()

        val spans = spannable.getSpans(0, spannable.length, MarkerSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals(11, spannable.getSpanStart(spans[0]))
        assertEquals(16, spannable.getSpanEnd(spans[0]))
    }

    @Test
    fun highlightMatchesReachesAViewThatIsNotAttachedYet() {
        editText.setText("match me")
        val detached = spy(editText) { on { handler } doReturn null }
        val highlighter = MatchOffsetHighlighter(spanFactory, detached)

        highlighter.highlightMatches("1 0 0 5", 1, "match me")
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        val spannable = detached.editableText
        assertEquals(1, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)
    }

    @Test
    fun removeMatchesRemovesSpansBackwardsInBatchesOfSpanBatchSize() {
        val matchCount = MatchOffsetHighlighter.SPAN_BATCH_SIZE * 2 + 10
        val line = "match "
        val plainText = line.repeat(matchCount)
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }

        val removedOrder = mutableListOf<Any>()
        val spannable = object : SpannableStringBuilder(plainText) {
            override fun removeSpan(what: Any?) {
                if (what is MarkerSpan) {
                    removedOrder.add(what)
                }
                super.removeSpan(what)
            }
        }
        val unrelated = Any()
        spannable.setSpan(unrelated, 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val createdOrder = mutableListOf<MarkerSpan>()
        val trackingFactory = MatchOffsetHighlighter.SpanFactory {
            MarkerSpan().also { createdOrder.add(it) }.let { arrayOf(it) }
        }

        val highlighter = MatchOffsetHighlighter(trackingFactory, editTextSpy)
        highlighter.highlightMatches(matches, 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(matchCount, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)

        countingHandler.postedCount.set(0)
        highlighter.removeMatches()

        // First batch runs synchronously from the end of the text backwards.
        val remainingAfterFirstBatch = spannable.getSpans(0, spannable.length, MarkerSpan::class.java)
        assertEquals(matchCount - MatchOffsetHighlighter.SPAN_BATCH_SIZE, remainingAfterFirstBatch.size)
        assertEquals(MatchOffsetHighlighter.SPAN_BATCH_SIZE, removedOrder.size)
        assertEquals(
            createdOrder.takeLast(MatchOffsetHighlighter.SPAN_BATCH_SIZE).reversed(),
            removedOrder
        )
        assertEquals(1, countingHandler.postedCount.get())

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)
        assertEquals(createdOrder.reversed(), removedOrder)
        assertEquals(2, countingHandler.postedCount.get())
        assertEquals(0, spannable.getSpanStart(unrelated))
        assertEquals(5, spannable.getSpanEnd(unrelated))
    }

    @Test
    fun repeatedRemoveMatchesCallsDoNotPostDuplicateRunnables() {
        val matchCount = MatchOffsetHighlighter.SPAN_BATCH_SIZE * 3
        val line = "match "
        val plainText = line.repeat(matchCount)
        val spannable = SpannableStringBuilder(plainText)
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, editTextSpy)
        highlighter.highlightMatches(matches, 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        countingHandler.postedCount.set(0)
        highlighter.removeMatches()
        highlighter.removeMatches()
        highlighter.removeMatches()

        assertEquals(1, countingHandler.postedCount.get())
        assertEquals(
            matchCount - MatchOffsetHighlighter.SPAN_BATCH_SIZE,
            spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size
        )

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)
        assertEquals(2, countingHandler.postedCount.get())
    }

    @Test
    fun removeMatchesDrainsRemainingBatchesWhenViewIsDetachedAndPreservesNewHighlightRun() {
        val matchCount = MatchOffsetHighlighter.SPAN_BATCH_SIZE * 2
        val line = "match "
        val plainText = line.repeat(matchCount)
        val firstSpannable = SpannableStringBuilder(plainText)
        val secondSpannable = SpannableStringBuilder("match ")
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }

        val detached = spy(editText)
        doReturn(null).`when`(detached).handler
        doReturn(firstSpannable).`when`(detached).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, detached)
        highlighter.highlightMatches(matches, 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(matchCount, firstSpannable.getSpans(0, firstSpannable.length, MarkerSpan::class.java).size)

        highlighter.removeMatches()
        assertEquals(
            matchCount - MatchOffsetHighlighter.SPAN_BATCH_SIZE,
            firstSpannable.getSpans(0, firstSpannable.length, MarkerSpan::class.java).size
        )

        // Start a new highlight run on a different Spannable while the prior removal is still queued.
        doReturn(secondSpannable).`when`(detached).editableText
        highlighter.highlightMatches("1 0 0 5", 1, "match ")
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, firstSpannable.getSpans(0, firstSpannable.length, MarkerSpan::class.java).size)
        assertEquals(1, secondSpannable.getSpans(0, secondSpannable.length, MarkerSpan::class.java).size)
    }

    @Test
    fun removeMatchesWithNoSpansDoesNotPostRunnable() {
        val spannable = SpannableStringBuilder("hello world")
        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(spannable).`when`(editTextSpy).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, editTextSpy)
        highlighter.removeMatches()

        assertEquals(0, countingHandler.postedCount.get())
    }

    @Test
    fun removeMatchesCancelsPendingCallbackWhenNewSpansAreQueued() {
        val matchCount = MatchOffsetHighlighter.SPAN_BATCH_SIZE * 2
        val line = "match "
        val plainText = line.repeat(matchCount)
        val firstSpannable = SpannableStringBuilder(plainText)
        val secondSpannable = SpannableStringBuilder(plainText)
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }

        val countingHandler = CountingHandler(Looper.getMainLooper())
        val editTextSpy = spy(editText)
        doReturn(countingHandler).`when`(editTextSpy).handler
        doReturn(firstSpannable).`when`(editTextSpy).editableText

        val highlighter = MatchOffsetHighlighter(spanFactory, editTextSpy)
        highlighter.highlightMatches(matches, 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        // First removal removes 128 spans synchronously and queues 128 remaining spans.
        highlighter.removeMatches()
        assertEquals(
            matchCount - MatchOffsetHighlighter.SPAN_BATCH_SIZE,
            firstSpannable.getSpans(0, firstSpannable.length, MarkerSpan::class.java).size
        )

        // Add new spans on a second Spannable before the first removal drains, then remove again.
        doReturn(secondSpannable).`when`(editTextSpy).editableText
        setField(highlighter, "mSpannable", secondSpannable)
        val secondSpans = List(MatchOffsetHighlighter.SPAN_BATCH_SIZE + 5) { i ->
            val span = MarkerSpan()
            secondSpannable.setSpan(span, i * line.length, i * line.length + 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span
        }
        matchedSpans().addAll(secondSpans)

        countingHandler.postedCount.set(0)
        highlighter.removeMatches()

        // Old callback was cancelled and only a single next-batch runnable is posted.
        assertEquals(1, countingHandler.postedCount.get())
        assertEquals(5, secondSpannable.getSpans(0, secondSpannable.length, MarkerSpan::class.java).size)

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, firstSpannable.getSpans(0, firstSpannable.length, MarkerSpan::class.java).size)
        assertEquals(0, secondSpannable.getSpans(0, secondSpannable.length, MarkerSpan::class.java).size)
        assertEquals(2, countingHandler.postedCount.get())
    }

    @Test
    fun removeMatchesReducesFirstCallLatencyComparedToSynchronousForwardRemoval() {
        val matchCount = 1_000
        val spansPerMatch = 2
        val totalSpans = matchCount * spansPerMatch
        val line = "match "
        val plainText = line.repeat(matchCount)
        val matches = (0 until matchCount).joinToString(" ") { i ->
            "1 0 ${i * line.length} 5"
        }
        val twoSpanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(MarkerSpan(), MarkerSpan()) }

        fun measureForwardSyncRemovalNanos(): Long {
            val spannable = SpannableStringBuilder(plainText)
            val spans = ArrayList<MarkerSpan>(totalSpans)
            for (i in 0 until matchCount) {
                val start = i * line.length
                val end = start + 5
                repeat(spansPerMatch) {
                    val span = MarkerSpan()
                    spannable.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spans.add(span)
                }
            }
            val startNanos = System.nanoTime()
            for (span in spans) {
                spannable.removeSpan(span)
            }
            return System.nanoTime() - startNanos
        }

        fun measureBatchedFirstCallNanos(): Long {
            clearMatchedSpans()
            val spannable = SpannableStringBuilder(plainText)
            val editTextSpy = spy(editText)
            doReturn(spannable).`when`(editTextSpy).editableText

            val highlighter = MatchOffsetHighlighter(twoSpanFactory, editTextSpy)
            highlighter.highlightMatches(matches, 1, plainText)
            awaitWorkerThread(highlighter)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(totalSpans, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)

            val startNanos = System.nanoTime()
            highlighter.removeMatches()
            val elapsed = System.nanoTime() - startNanos

            assertEquals(
                totalSpans - MatchOffsetHighlighter.SPAN_BATCH_SIZE,
                spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, spannable.getSpans(0, spannable.length, MarkerSpan::class.java).size)
            return elapsed
        }

        // Warm up JIT before comparing medians.
        measureForwardSyncRemovalNanos()
        measureBatchedFirstCallNanos()

        val beforeSamples = LongArray(3) { measureForwardSyncRemovalNanos() }.sorted()
        val afterSamples = LongArray(3) { measureBatchedFirstCallNanos() }.sorted()
        val beforeMedian = beforeSamples[1]
        val afterMedian = afterSamples[1]

        assertTrue(
            "Expected batched first-call removal ($afterMedian ns) to be faster than " +
                "synchronous forward removal ($beforeMedian ns)",
            afterMedian < beforeMedian
        )
    }

    private fun awaitWorkerThread(highlighter: MatchOffsetHighlighter) {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mThread")
        field.isAccessible = true
        (field.get(highlighter) as Thread?)?.join(5000)
    }

    private fun clearMatchedSpans() {
        matchedSpans().clear()
    }

    private fun matchedSpans(): MutableList<Any> {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mMatchedSpans")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(null) as MutableList<Any>
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }
}
