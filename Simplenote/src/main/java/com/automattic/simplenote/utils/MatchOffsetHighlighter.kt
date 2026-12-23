package com.automattic.simplenote.utils

import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Scanner
import java.util.regex.Pattern

class MatchOffsetHighlighter(
    private val mFactory: SpanFactory,
    private val mTextView: SimplenoteEditText?
) : Runnable {

    companion object {
        const val MATCH_INDEX_COUNT = 4
        const val MATCH_INDEX_START = 2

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
            if (TextUtils.isEmpty(matches)) return

            val scanner = Scanner(matches!!)
            val plainTextBytes = plainTextContent.toByteArray(StandardCharsets.UTF_8)

            // TODO: keep track of offsets and last index so we don't have to recalculate the entire byte length for every match which is pretty memory intensive
            val match = IntArray(MATCH_INDEX_COUNT)
            while (scanner.hasNext()) {
                if (Thread.interrupted()) return

                // Offsets come in groups of four numbers. A partial or malformed group ends them: reading on would
                // throw on the background thread the highlighter runs on.
                for (index in match.indices) {
                    if (!scanner.hasNextInt()) return
                    match[index] = scanner.nextInt()
                }
                val column = match[0]
                var start = match[MATCH_INDEX_START]
                val length = match[3]
                var end = start + length

                if (column != columnIndex) {
                    continue
                }

                if (start < 0 || plainTextBytes.size < start) {
                    continue
                }

                val checklistOffset = getChecklistByteOffset(plainTextContent, plainTextBytes, start)
                start -= checklistOffset
                end -= checklistOffset

                val spanStart = start + getByteOffset(content, 0, start)
                val spanEnd = spanStart + length + getByteOffset(content, start, end)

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

        private fun getFirstMatchByteLocation(matches: String?): Int {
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
            if (indexedTextContent == null || content == null) {
                return 0
            }

            val indexedTextBytes = indexedTextContent.toByteArray(StandardCharsets.UTF_8)
            if (byteLocation < 0 || byteLocation > indexedTextBytes.size) {
                return 0
            }

            val displayByteLocation = byteLocation -
                getChecklistByteOffset(indexedTextContent, indexedTextBytes, byteLocation)
            if (displayByteLocation < 0) {
                return 0
            }

            val characterLocation = displayByteLocation + getByteOffset(content, 0, displayByteLocation)
            return if (characterLocation <= content.length) characterLocation else 0
        }

        private fun getChecklistByteOffset(
            plainTextContent: String,
            plainTextBytes: ByteArray,
            byteLocation: Int
        ): Int {
            val characterLocation = String(plainTextBytes, 0, byteLocation, StandardCharsets.UTF_8).length
            val textUpToMatch = plainTextContent.substring(0, characterLocation)
            val matcher = CHECKLIST_PATTERN.matcher(textUpToMatch)
            var checklistOffset = 0
            while (matcher.find()) {
                val checklist = matcher.group(2)
                if (checklist != null) {
                    checklistOffset += checklist.toByteArray(StandardCharsets.UTF_8).size -
                        CHECKLIST_REPLACEMENT_BYTE_LENGTH
                }
            }
            return checklistOffset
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
    }

    private var mThread: Thread? = null
    private var mMatches: String? = null
    private var mIndex: Int = 0
    private var mSpannable: Spannable? = null

    // The text the matches are looked up in. The live text can change while the thread reads it.
    private var mSpannableCopy: Spannable? = null
    private var mPlainText: String? = null
    private var mStopped = false

    private val mListener = OnMatchListener { factory, text, start, end ->
        val textView = mTextView ?: return@OnMatchListener

        val handler = textView.handler ?: return@OnMatchListener

        handler.post {
            if (mStopped) return@post
            sListener.onMatch(factory, text, start, end)
        }
    }

    override fun run() {
        val spannable = mSpannable ?: return
        val copy = mSpannableCopy ?: return
        val plainText = mPlainText ?: return
        highlightMatches(copy, mMatches, plainText, mIndex, mFactory) { factory, _, start, end ->
            mListener.onMatch(factory, spannable, start, end)
        }
    }

    fun start() {
        // if there are no matches, we don't have to do anything
        if (TextUtils.isEmpty(mMatches)) return

        mThread = Thread(this)
        mStopped = false
        mThread?.start()
    }

    fun stop() {
        mStopped = true
        mThread?.interrupt()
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
        val spannable = mSpannable
        if (spannable != null) {
            for (span in mMatchedSpans) {
                spannable.removeSpan(span)
            }
            mMatchedSpans.clear()
        }
    }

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
}
