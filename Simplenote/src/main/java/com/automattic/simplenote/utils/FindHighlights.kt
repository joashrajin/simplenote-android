package com.automattic.simplenote.utils

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spanned

/**
 * The colour spans of the find bar. A long note can have thousands of matches, so only those whose look changes are
 * touched, and they are added and removed a batch at a time.
 */
class FindHighlights(private val handler: Handler = Handler(Looper.getMainLooper())) {
    private class Highlight(val editable: Editable, val spans: Array<Any>, val isActive: Boolean)

    private val highlights = ArrayList<Highlight>()

    // No longer wanted but still in the text, in the order of the text.
    private val leaving = ArrayList<Highlight>()
    private var text: Editable? = null
    private var pendingBatch: Runnable? = null
    private var pendingRemoval: Runnable? = null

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
        val (kept, stale) = highlights.partition { highlight ->
            // Spans move with the text, so their position now says which match they still mark.
            val start = editable.getSpanStart(highlight.spans.first())
            val index = matches.binarySearch { it.first.compareTo(start) }
            val isStillWanted = index >= 0 && !isShown[index] && highlight.isActive == (index == activeIndex) &&
                editable.getSpanEnd(highlight.spans.first()) == matches[index].last + 1
            if (isStillWanted) {
                isShown[index] = true
            }
            isStillWanted
        }
        highlights.clear()
        highlights.addAll(kept)
        remove(stale)

        if (activeIndex in matches.indices && !isShown[activeIndex]) {
            add(editable, matches[activeIndex], activeFactory, isActive = true)
        }
        val missing = matches.indices.filter { it != activeIndex && !isShown[it] }.map { matches[it] }
        addBatch(editable, missing, 0, matchFactory)
    }

    fun clear() {
        stopAdding()
        val stale = highlights.toList()
        highlights.clear()
        text = null
        remove(stale)
    }

    private fun remove(stale: List<Highlight>) {
        if (stale.isEmpty()) {
            return
        }
        leaving.addAll(stale)
        leaving.sortBy { it.editable.getSpanStart(it.spans.first()) }
        pendingRemoval?.let(handler::removeCallbacks)
        removeBatch()
    }

    // From the end of the text backwards, so that SpannableStringBuilder has no later spans to renumber.
    private fun removeBatch() {
        pendingRemoval = null
        repeat(minOf(MatchOffsetHighlighter.SPAN_BATCH_SIZE, leaving.size)) {
            val highlight = leaving.removeAt(leaving.lastIndex)
            highlight.spans.forEach(highlight.editable::removeSpan)
        }
        if (leaving.isNotEmpty()) {
            val next = Runnable { removeBatch() }
            pendingRemoval = next
            handler.post(next)
        }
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
        highlights.add(Highlight(editable, spans, isActive))
    }

    private fun stopAdding() {
        pendingBatch?.let(handler::removeCallbacks)
        pendingBatch = null
    }
}
