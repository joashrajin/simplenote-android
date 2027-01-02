package com.automattic.simplenote.utils

import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.android.SearchStatements
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.regex.Pattern

class MatchOffsetHighlighter(
    private val mFactory: SpanFactory,
    private val mTextView: SimplenoteEditText?
) : Runnable {

    companion object {
        const val MATCH_INDEX_COUNT = 4
        const val MATCH_INDEX_START = 2
        internal const val SPAN_BATCH_SIZE = 128

        private val CHECKLIST_PATTERN = Pattern.compile(
            ChecklistUtils.CHECKLIST_REGEX_LINES,
            Pattern.MULTILINE
        )
        private val CHECKLIST_REPLACEMENT_BYTE_LENGTH =
            ChecklistUtils.CHAR_NO_BREAK_SPACE.toString().toByteArray(StandardCharsets.UTF_8).size

        @JvmStatic
        protected var sListener: OnMatchListener = DefaultMatcher()

        private val mMatchedSpans: MutableList<Any> = Collections.synchronizedList(ArrayList())

        @JvmStatic
        fun highlightMatches(
            content: Spannable,
            matches: String?,
            plainTextContent: String,
            columnIndex: Int,
            factory: SpanFactory
        ) {
            highlightMatches(content, matches, plainTextContent, columnIndex, factory, DefaultMatcher())
        }

        @JvmStatic
        fun highlightMatches(
            content: Spannable,
            matches: String?,
            plainTextContent: String,
            columnIndex: Int,
            factory: SpanFactory,
            listener: OnMatchListener
        ) {
            highlightMatches(
                content = content,
                matches = matches,
                plainTextContent = plainTextContent,
                columnIndex = columnIndex,
                factory = factory,
                listener = listener,
                onLocationIndexBuilt = null
            )
        }

        internal fun highlightMatches(
            content: Spannable,
            matches: String?,
            plainTextContent: String,
            columnIndex: Int,
            factory: SpanFactory,
            listener: OnMatchListener,
            onLocationIndexBuilt: ((LocationIndex) -> Unit)?
        ) {
            if (TextUtils.isEmpty(matches)) return

            val reader = IntTokenReader(matches!!)
            // A search cuts very long offsets, which can leave the last number of all a shorter one.
            val isCut = matches.length >= SearchStatements.MAX_MATCH_CHARS
            var checklistIndex: ChecklistIndex? = null
            var locationIndex: LocationIndex? = null

            while (reader.hasMoreTokens()) {
                if (Thread.interrupted()) return

                // Offsets come in groups of four numbers. A partial or malformed group ends them: reading on would
                // throw on the background thread the highlighter runs on.
                val column = reader.nextIntOrNull() ?: return
                reader.nextIntOrNull() ?: return
                val start = reader.nextIntOrNull() ?: return
                val length = reader.nextIntOrNull() ?: return
                if (isCut && !reader.hasMoreTokens()) return

                if (column != columnIndex) {
                    continue
                }

                val checklists = locationIndex?.checklistIndex ?: checklistIndex ?: ChecklistIndex.build(
                    plainTextContent
                ).also {
                    checklistIndex = it
                }
                if (start < 0 || checklists.totalBytes < start) {
                    continue
                }

                val index = locationIndex ?: LocationIndex(
                    checklistIndex = checklists,
                    utf8Index = Utf8OffsetIndex.build(content)
                ).also {
                    locationIndex = it
                    onLocationIndexBuilt?.invoke(it)
                }
                val utf8 = index.utf8Index

                val checklistOffset = checklists.byteOffsetAt(start)
                val displayStart = start - checklistOffset
                val displayEnd = displayStart + length

                val spanStart = displayStart + utf8.byteOffset(0, displayStart)
                val spanEnd = spanStart + length + utf8.byteOffset(displayStart, displayEnd)

                if (Thread.interrupted()) return

                listener.onMatch(factory, content, spanStart, spanEnd)
            }
        }

        // Returns the character location of the first match (3rd index, the 'start' value)
        // The data format for a match is 4 space-separated integers that represent the location
        // of the match: "column token start length" ex: "1 0 42 7"
        @JvmStatic
        fun getFirstMatchLocation(content: Spannable?, matches: String?): Int {
            val location = getFirstMatchByteLocation(matches)
            return location + (if (content != null) getByteOffset(content, 0, location) else 0)
        }

        @JvmStatic
        fun getFirstMatchLocation(
            content: Spannable?,
            matches: String?,
            indexedTextContent: String?
        ): Int {
            return getCharacterLocation(content, indexedTextContent, getFirstMatchByteLocation(matches))
        }

        internal fun getFirstMatchByteLocation(matches: String?): Int {
            if (TextUtils.isEmpty(matches)) {
                return 0
            }

            val values = matches!!.split("\\s+".toRegex(), limit = 4)
            if (values.size > MATCH_INDEX_START) {
                try {
                    return values[MATCH_INDEX_START].toInt()
                } catch (exception: NumberFormatException) {
                    return 0
                }
            }

            return 0
        }

        @JvmStatic
        fun getCharacterLocation(content: Spannable?, indexedTextContent: String?, byteLocation: Int): Int {
            if (indexedTextContent == null || content == null || byteLocation < 0) {
                return 0
            }

            return LocationIndex.build(content, indexedTextContent).getCharacterLocation(byteLocation)
        }

        // Returns the byte offset of the source string up to the matching search result.
        // Note: We need to convert the source string to a byte[] because SQLite provides
        // indices and lengths in bytes. See: https://www.sqlite.org/fts3.html#offsets
        @JvmStatic
        fun getByteOffset(text: Spannable, start: Int, end: Int): Int {
            var startPos = start
            var endPos = end
            val source = text.toString()
            val sourceBytes = source.toByteArray(StandardCharsets.UTF_8)

            val length = sourceBytes.size

            // starting index cannot be negative
            if (startPos < 0) {
                startPos = 0
            }

            if (startPos >= length) {
                // if start is past the end of string
                return 0
            }

            endPos = Math.min(endPos, length)
            if (endPos < startPos) {
                return 0
            }

            val substring = String(sourceBytes, startPos, endPos - startPos, StandardCharsets.UTF_8)
            return substring.length - (endPos - startPos)
        }

        private fun utf8ByteLength(source: CharSequence, from: Int, to: Int): Int {
            var bytes = 0
            var i = from
            while (i < to) {
                val c = source[i]
                when {
                    c.code < 0x80 -> {
                        bytes += 1
                        i += 1
                    }
                    c.code < 0x800 -> {
                        bytes += 2
                        i += 1
                    }
                    Character.isHighSurrogate(c) -> {
                        if (i + 1 < to && Character.isLowSurrogate(source[i + 1])) {
                            bytes += 4
                            i += 2
                        } else {
                            bytes += 1
                            i += 1
                        }
                    }
                    Character.isLowSurrogate(c) -> {
                        bytes += 1
                        i += 1
                    }
                    else -> {
                        bytes += 3
                        i += 1
                    }
                }
            }
            return bytes
        }
    }

    private var mThread: Thread? = null
    private var mMatches: String? = null
    private var mIndex: Int = 0
    private var mSpannable: Spannable? = null

    // The text the matches are looked up in. The live text can change while the thread reads it.
    private var mSpannableCopy: Spannable? = null
    private var mPlainText: String? = null
    @Volatile
    private var mStopped = false
    @Volatile
    private var mGeneration = 0
    @Volatile
    private var mHandler: Handler? = mTextView?.handler
    @Volatile
    private var mLocationIndex: LocationIndex? = null

    private class PendingRemoval(val spannable: Spannable, val spans: MutableList<Any>)

    private val pendingRemovals = ArrayList<PendingRemoval>()
    private var pendingRemoval: Runnable? = null
    private var pendingRemovalHandler: Handler? = null

    val locationIndex: LocationIndex?
        get() = mLocationIndex

    override fun run() {
        val spannable = mSpannable ?: return
        val copy = mSpannableCopy ?: return
        val plainText = mPlainText ?: return
        val handler = mHandler ?: return
        val generation = mGeneration

        var batch: IntArray? = null
        var batchCount = 0

        fun flushBatch() {
            val ranges = batch ?: return
            if (batchCount == 0) return
            val count = batchCount
            batch = null
            batchCount = 0
            handler.post {
                if (mStopped || mGeneration != generation) return@post
                var i = 0
                while (i < count) {
                    if (mStopped || mGeneration != generation) return@post
                    sListener.onMatch(mFactory, spannable, ranges[i], ranges[i + 1])
                    i += 2
                }
            }
        }

        highlightMatches(
            content = copy,
            matches = mMatches,
            plainTextContent = plainText,
            columnIndex = mIndex,
            factory = mFactory,
            listener = { _, _, start, end ->
                if (mStopped || mGeneration != generation) return@highlightMatches
                val target = batch ?: IntArray(SPAN_BATCH_SIZE * 2).also { batch = it }
                target[batchCount++] = start
                target[batchCount++] = end
                if (batchCount == target.size) {
                    flushBatch()
                }
            },
            onLocationIndexBuilt = { index ->
                synchronized(this) {
                    if (!mStopped && mGeneration == generation) {
                        mLocationIndex = index
                    }
                }
            }
        )

        if (!mStopped && mGeneration == generation) {
            flushBatch()
        }
    }

    fun start() {
        // if there are no matches, we don't have to do anything
        if (TextUtils.isEmpty(mMatches)) return

        // A view that is not attached yet has no handler, and run() would drop every match.
        mHandler = mTextView?.let { it.handler ?: Handler(Looper.getMainLooper()) }
        mThread = Thread(this)
        mStopped = false
        mThread?.start()
    }

    @Synchronized
    fun stop() {
        mStopped = true
        mGeneration++
        mLocationIndex = null
        mThread?.interrupt()
    }

    @Synchronized
    fun clearLocationIndex() {
        mLocationIndex = null
    }

    fun highlightMatches(matches: String?, columnIndex: Int) {
        highlightMatches(matches, columnIndex, mTextView?.plainTextContent)
    }

    fun highlightMatches(matches: String?, columnIndex: Int, indexedTextContent: String?) {
        synchronized(this) {
            stop()
            val spannable = mTextView?.editableText
            mSpannable = spannable
            mSpannableCopy = spannable?.let { SpannableString(it.toString()) }
            mMatches = matches
            mIndex = columnIndex
            mPlainText = indexedTextContent
            start()
        }
    }

    @Synchronized
    fun removeMatches() {
        stop()
        val spannable = mSpannable ?: return
        val snapshot: ArrayList<Any>
        synchronized(mMatchedSpans) {
            if (mMatchedSpans.isEmpty()) return
            snapshot = ArrayList(mMatchedSpans)
            mMatchedSpans.clear()
        }
        pendingRemovals.add(PendingRemoval(spannable, snapshot))
        pendingRemoval?.let { runnable ->
            (pendingRemovalHandler ?: resolveRemovalHandler()).removeCallbacks(runnable)
        }
        pendingRemoval = null
        pendingRemovalHandler = null
        removeBatch()
    }

    // From the end of the text backwards, so that SpannableStringBuilder has no later spans to renumber.
    @Synchronized
    private fun removeBatch() {
        pendingRemoval = null
        var remaining = SPAN_BATCH_SIZE
        while (remaining > 0 && pendingRemovals.isNotEmpty()) {
            val current = pendingRemovals.last()
            val spans = current.spans
            val count = minOf(remaining, spans.size)
            repeat(count) {
                current.spannable.removeSpan(spans.removeAt(spans.lastIndex))
            }
            remaining -= count
            if (spans.isEmpty()) {
                pendingRemovals.removeAt(pendingRemovals.lastIndex)
            }
        }
        if (pendingRemovals.isNotEmpty()) {
            val handler = pendingRemovalHandler ?: resolveRemovalHandler()
            val next = Runnable { removeBatch() }
            pendingRemoval = next
            pendingRemovalHandler = handler
            handler.post(next)
        } else {
            pendingRemovalHandler = null
        }
    }

    private fun resolveRemovalHandler(): Handler =
        mHandler ?: mTextView?.handler ?: Handler(Looper.getMainLooper())

    fun interface SpanFactory {
        fun buildSpans(): Array<Any>
    }

    fun interface OnMatchListener {
        fun onMatch(factory: SpanFactory, text: Spannable, start: Int, end: Int)
    }

    private class DefaultMatcher : OnMatchListener {
        override fun onMatch(factory: SpanFactory, text: Spannable, start: Int, end: Int) {
            val spans = factory.buildSpans()

            for (span in spans) {
                if (start >= 0 && end >= start && end <= text.length) {
                    text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    mMatchedSpans.add(span)
                }
            }
        }
    }

    class LocationIndex internal constructor(
        internal val checklistIndex: ChecklistIndex,
        internal val utf8Index: Utf8OffsetIndex
    ) {
        fun getCharacterLocation(byteLocation: Int): Int {
            if (byteLocation < 0 || byteLocation > checklistIndex.totalBytes) {
                return 0
            }

            val displayByteLocation = byteLocation - checklistIndex.byteOffsetAt(byteLocation)
            if (displayByteLocation < 0) {
                return 0
            }

            val characterLocation = displayByteLocation + utf8Index.byteOffset(0, displayByteLocation)
            return if (characterLocation <= utf8Index.contentLength) characterLocation else 0
        }

        fun getFirstMatchLocation(matches: String?): Int {
            return getCharacterLocation(getFirstMatchByteLocation(matches))
        }

        internal fun matchesContentLength(length: Int): Boolean = utf8Index.contentLength == length

        companion object {
            @JvmStatic
            fun build(content: Spannable, indexedTextContent: String): LocationIndex {
                return LocationIndex(
                    checklistIndex = ChecklistIndex.build(indexedTextContent),
                    utf8Index = Utf8OffsetIndex.build(content)
                )
            }
        }
    }

    internal class ChecklistIndex(
        val totalBytes: Int,
        private val endBytes: IntArray,
        private val cumulativeDeltas: IntArray
    ) {
        fun byteOffsetAt(byteLocation: Int): Int {
            if (endBytes.isEmpty() || byteLocation < endBytes[0]) return 0
            var low = 0
            var high = endBytes.size - 1
            while (low < high) {
                val mid = (low + high + 1) ushr 1
                if (endBytes[mid] <= byteLocation) {
                    low = mid
                } else {
                    high = mid - 1
                }
            }
            return cumulativeDeltas[low]
        }

        companion object {
            fun build(plainTextContent: String): ChecklistIndex {
                val matcher = CHECKLIST_PATTERN.matcher(plainTextContent)
                var charCursor = 0
                var byteCursor = 0
                var cumulativeDelta = 0
                var count = 0
                var endBytes = IntArray(0)
                var deltas = IntArray(0)

                while (matcher.find()) {
                    val groupStart = matcher.start(2)
                    if (groupStart < 0) continue
                    val groupEnd = matcher.end(2)
                    val matchEnd = matcher.end()

                    byteCursor += utf8ByteLength(plainTextContent, charCursor, groupStart)
                    val checklistBytes = utf8ByteLength(plainTextContent, groupStart, groupEnd)
                    byteCursor += checklistBytes
                    if (matchEnd > groupEnd) {
                        byteCursor += utf8ByteLength(plainTextContent, groupEnd, matchEnd)
                    }
                    charCursor = matchEnd

                    cumulativeDelta += checklistBytes - CHECKLIST_REPLACEMENT_BYTE_LENGTH

                    if (count == endBytes.size) {
                        val newSize = if (count == 0) 16 else count * 2
                        endBytes = endBytes.copyOf(newSize)
                        deltas = deltas.copyOf(newSize)
                    }
                    endBytes[count] = byteCursor
                    deltas[count] = cumulativeDelta
                    count++
                }

                byteCursor += utf8ByteLength(plainTextContent, charCursor, plainTextContent.length)
                return ChecklistIndex(
                    totalBytes = byteCursor,
                    endBytes = if (count == endBytes.size) endBytes else endBytes.copyOf(count),
                    cumulativeDeltas = if (count == deltas.size) deltas else deltas.copyOf(count)
                )
            }
        }
    }

    internal class Utf8OffsetIndex(
        private val byteToChar: IntArray,
        val totalBytes: Int,
        val contentLength: Int
    ) {
        fun byteOffset(start: Int, end: Int): Int {
            val startPos = if (start < 0) 0 else start
            if (startPos >= totalBytes) return 0
            val endPos = minOf(end, totalBytes)
            if (endPos < startPos) return 0
            return (byteToChar[endPos] - byteToChar[startPos]) - (endPos - startPos)
        }

        companion object {
            fun build(content: Spannable): Utf8OffsetIndex {
                val source = content.toString()
                val len = source.length
                val totalBytes = utf8ByteLength(source, 0, len)
                val byteToChar = IntArray(totalBytes + 1)
                var bytePos = 0
                var i = 0
                while (i < len) {
                    val c = source[i]
                    when {
                        c.code < 0x80 -> {
                            bytePos += 1
                            i += 1
                            byteToChar[bytePos] = i
                        }
                        c.code < 0x800 -> {
                            i += 1
                            byteToChar[bytePos + 1] = i
                            byteToChar[bytePos + 2] = i
                            bytePos += 2
                        }
                        Character.isHighSurrogate(c) -> {
                            if (i + 1 < len && Character.isLowSurrogate(source[i + 1])) {
                                byteToChar[bytePos + 1] = i + 1
                                byteToChar[bytePos + 2] = i + 1
                                byteToChar[bytePos + 3] = i + 1
                                i += 2
                                byteToChar[bytePos + 4] = i
                                bytePos += 4
                            } else {
                                bytePos += 1
                                i += 1
                                byteToChar[bytePos] = i
                            }
                        }
                        Character.isLowSurrogate(c) -> {
                            bytePos += 1
                            i += 1
                            byteToChar[bytePos] = i
                        }
                        else -> {
                            i += 1
                            byteToChar[bytePos + 1] = i
                            byteToChar[bytePos + 2] = i
                            byteToChar[bytePos + 3] = i
                            bytePos += 3
                        }
                    }
                }
                return Utf8OffsetIndex(byteToChar, totalBytes, len)
            }
        }
    }

    private class IntTokenReader(private val input: String) {
        private var pos = 0
        private val len = input.length

        fun hasMoreTokens(): Boolean {
            skipWhitespace()
            return pos < len
        }

        fun nextIntOrNull(): Int? {
            skipWhitespace()
            if (pos >= len) return null

            var negative = false
            val first = input[pos]
            if (first == '-' || first == '+') {
                negative = first == '-'
                pos++
                if (pos >= len) return null
            }

            var value = 0L
            var digits = 0
            while (pos < len) {
                val c = input[pos]
                if (Character.isWhitespace(c)) break
                if (c < '0' || c > '9') return null
                value = value * 10L + (c - '0')
                digits++
                if (value > Int.MAX_VALUE.toLong() + 1L) return null
                pos++
            }

            if (digits == 0) return null
            val signed = if (negative) -value else value
            if (signed < Int.MIN_VALUE || signed > Int.MAX_VALUE) return null
            return signed.toInt()
        }

        private fun skipWhitespace() {
            while (pos < len && Character.isWhitespace(input[pos])) {
                pos++
            }
        }
    }
}
