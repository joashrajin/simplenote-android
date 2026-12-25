package com.automattic.simplenote.utils

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spanned

/**
 * The colour spans of the find bar. A long note can have thousands of matches, so only those whose look changes are
 * touched, and new ones are added a batch at a time.
 */
class FindHighlights(private val handler: Handler = Handler(Looper.getMainLooper())) {
    private class Highlight(val spans: Array<Any>, val isActive: Boolean)

    private val highlights = ArrayList<Highlight>()
    private var text: Editable? = null
    private var pendingBatch: Runnable? = null

    fun show(
        editable: Editable,
        matches: List<IntRange>,
        activeIndex: Int,
        matchFactory: MatchOffsetHighlighter.SpanFactory,
        activeFactory: MatchOffsetHighlighter.SpanFactory
    ) {
        stopAdding()
        if (editable !== text) {
            clear()
            text = editable
        }

        val isShown = BooleanArray(matches.size)
        val iterator = highlights.iterator()
        while (iterator.hasNext()) {
            val highlight = iterator.next()
            // Spans move with the text, so their position now says which match they still mark.
            val start = editable.getSpanStart(highlight.spans.first())
            val index = matches.binarySearch { it.first.compareTo(start) }
            if (index >= 0 && !isShown[index] && highlight.isActive == (index == activeIndex) &&
                editable.getSpanEnd(highlight.spans.first()) == matches[index].last + 1
            ) {
                isShown[index] = true
            } else {
                highlight.spans.forEach(editable::removeSpan)
                iterator.remove()
            }
        }

        if (activeIndex in matches.indices && !isShown[activeIndex]) {
            add(editable, matches[activeIndex], activeFactory, isActive = true)
        }
        val missing = matches.indices.filter { it != activeIndex && !isShown[it] }.map { matches[it] }
        addBatch(editable, missing, 0, matchFactory)
    }

    fun clear() {
        stopAdding()
        text?.let { editable -> highlights.forEach { it.spans.forEach(editable::removeSpan) } }
        highlights.clear()
        text = null
    }

    private fun addBatch(
        editable: Editable,
        matches: List<IntRange>,
        from: Int,
        factory: MatchOffsetHighlighter.SpanFactory
    ) {
        val to = minOf(from + MatchOffsetHighlighter.SPAN_BATCH_SIZE, matches.size)
        for (index in from until to) {
            add(editable, matches[index], factory, isActive = false)
        }
        if (to < matches.size) {
            val next = Runnable { addBatch(editable, matches, to, factory) }
            pendingBatch = next
            handler.post(next)
        }
    }

    private fun add(editable: Editable, match: IntRange, factory: MatchOffsetHighlighter.SpanFactory, isActive: Boolean) {
        val start = match.first.coerceIn(0, editable.length)
        val end = (match.last + 1).coerceIn(0, editable.length)
        if (start >= end) {
            return
        }
        val spans = factory.buildSpans()
        spans.forEach { editable.setSpan(it, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        highlights.add(Highlight(spans, isActive))
    }

    private fun stopAdding() {
        pendingBatch?.let(handler::removeCallbacks)
        pendingBatch = null
    }
}
