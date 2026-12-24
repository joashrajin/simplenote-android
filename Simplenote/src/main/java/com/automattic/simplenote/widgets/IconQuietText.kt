package com.automattic.simplenote.widgets

import android.os.Build
import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher

/**
 * The editor's text. A [CenteredImageSpan] that only moves because the text before it changed is not reported to the
 * layout, which would reflow its paragraph twice, for each one after the cursor, on every keystroke. Nor is TextView
 * told, which would record the block it is in again, so that a keystroke draws the whole note. The layout hears of the
 * change itself as always, which moves its lines. AndroidX's SpannableBuilder, which this replaces, does the same to
 * the layout for its emoji.
 */
internal class IconQuietText(
    source: CharSequence,
    private val layoutWatcherName: String,
    private val viewWatcherName: String
) : SpannableStringBuilder(source) {
    // Nullable because the super constructor can reach the overrides before this field is assigned.
    private var watchers: ArrayList<QuietWatcher>? = ArrayList()
    private var replacing = 0

    /** How many times the text has been changed, by which the editor sees that there were several since a frame. */
    var changeCount = 0
        private set

    /**
     * Whether the moves of icons are kept from the layout and from TextView. False unless both of their watchers are
     * here and were recognised, which on a platform that renamed either would not be so. Both then hear every move.
     */
    val isQuiet: Boolean
        get() = watchers?.let { known -> known.any { it.isLayout } && known.any { !it.isLayout } } == true

    /** For a layout the view has let go of, which would otherwise go on following the text until it is collected. */
    fun forgetLayouts() {
        watchers?.filter { it.isLayout }?.forEach {
            super.removeSpan(it)
            watchers?.remove(it)
        }
    }

    override fun replace(start: Int, end: Int, tb: CharSequence, tbstart: Int, tbend: Int): SpannableStringBuilder {
        replacing++
        changeCount++
        try {
            return super.replace(start, end, tb, tbstart, tbend)
        } finally {
            replacing--
        }
    }

    override fun setSpan(what: Any?, start: Int, end: Int, flags: Int) {
        val known = watchers
        val span = if (known != null && isWatcherName(what?.javaClass?.name)) {
            known.firstOrNull { it.wrapped === what } ?: QuietWatcher(what!!).also { known.add(it) }
        } else {
            what
        }
        // A span moved by this call, rather than by the text changing, is reported even in the middle of a change.
        val outer = replacing
        replacing = 0
        try {
            super.setSpan(span, start, end, flags)
        } finally {
            replacing = outer
        }
    }

    override fun removeSpan(what: Any?) {
        val span = wrapperOf(what)
        super.removeSpan(span)
        if (span is QuietWatcher) {
            watchers?.remove(span)
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getSpans(queryStart: Int, queryEnd: Int, kind: Class<T>?): Array<T> {
        if (kind == null || !isWatcherName(kind.name)) {
            return super.getSpans(queryStart, queryEnd, kind)
        }
        val found = super.getSpans(queryStart, queryEnd, QuietWatcher::class.java)
            .filter { kind.isInstance(it.wrapped) }
        val unwrapped = java.lang.reflect.Array.newInstance(kind, found.size) as Array<T>
        found.forEachIndexed { i, watcher -> unwrapped[i] = watcher.wrapped as T }
        return unwrapped
    }

    override fun getSpanStart(what: Any?) = super.getSpanStart(wrapperOf(what))

    override fun getSpanEnd(what: Any?) = super.getSpanEnd(wrapperOf(what))

    override fun getSpanFlags(what: Any?) = super.getSpanFlags(wrapperOf(what))

    private fun wrapperOf(what: Any?): Any? = watchers?.firstOrNull { it.wrapped === what } ?: what

    private fun isWatcherName(name: String?) = name == layoutWatcherName || name == viewWatcherName

    private inner class QuietWatcher(val wrapped: Any) :
        TextWatcher by wrapped as TextWatcher,
        SpanWatcher {
        private val spans = wrapped as SpanWatcher
        val isLayout = wrapped.javaClass.name == layoutWatcherName

        override fun onSpanAdded(text: Spannable?, what: Any?, start: Int, end: Int) =
            spans.onSpanAdded(text, what, start, end)

        override fun onSpanRemoved(text: Spannable?, what: Any?, start: Int, end: Int) =
            spans.onSpanRemoved(text, what, start, end)

        override fun onSpanChanged(text: Spannable?, what: Any?, ostart: Int, oend: Int, nstart: Int, nend: Int) {
            val onlyMoved = replacing > 0 && what is CenteredImageSpan && oend - ostart == nend - nstart
            if (onlyMoved && isQuiet) {
                return
            }
            // As AndroidX does: before Android 9 a start past the end is reported at times, and DynamicLayout throws.
            val isBeforeFix = Build.VERSION.SDK_INT < Build.VERSION_CODES.P
            val from = if (isBeforeFix && ostart > oend) 0 else ostart
            val newFrom = if (isBeforeFix && nstart > nend) 0 else nstart
            spans.onSpanChanged(text, what, from, oend, newFrom, nend)
        }
    }

    class Factory(
        private val layoutWatcherName: String = DYNAMIC_LAYOUT_WATCHER,
        private val viewWatcherName: String = TEXT_VIEW_WATCHER
    ) : Editable.Factory() {
        override fun newEditable(source: CharSequence): Editable =
            IconQuietText(source, layoutWatcherName, viewWatcherName)
    }

    private companion object {
        const val DYNAMIC_LAYOUT_WATCHER = "android.text.DynamicLayout\$ChangeWatcher"
        const val TEXT_VIEW_WATCHER = "android.widget.TextView\$ChangeWatcher"
    }
}
