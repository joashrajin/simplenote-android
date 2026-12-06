package com.automattic.simplenote.utils

import android.text.Spannable
import android.text.Spanned
import android.text.TextUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import java.io.UnsupportedEncodingException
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

        private const val CHARSET = "UTF-8"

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

            // TODO: keep track of offsets and last index so we don't have to recalculate the entire byte length for every match which is pretty memory intensive
            while (scanner.hasNext()) {
                if (Thread.interrupted()) return

                val column = scanner.nextInt()
                scanner.nextInt() // token
                var start = scanner.nextInt()
                val length = scanner.nextInt()
                var end = start + length

                if (column != columnIndex) {
                    continue
                }

                if (plainTextContent.length < start) {
                    continue
                }

                // Adjust for amount of checklist items before the match
                val textUpToMatch = plainTextContent.substring(0, start)
                val pattern = Pattern.compile(ChecklistUtils.CHECKLIST_REGEX_LINES, Pattern.MULTILINE)
                val matcher = pattern.matcher(textUpToMatch)
                var matchCount = 0
                while (matcher.find()) {
                    matchCount++
                }
                if (matchCount > 0) {
                    start -= matchCount * ChecklistUtils.CHECKLIST_OFFSET
                    end -= matchCount * ChecklistUtils.CHECKLIST_OFFSET
                }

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
            if (TextUtils.isEmpty(matches)) {
                return 0
            }

            val values = matches!!.split("\\s+".toRegex(), limit = 4).toTypedArray()
            if (values.size > MATCH_INDEX_START) {
                try {
                    val location = values[MATCH_INDEX_START].toInt()

                    return location + (if (content != null) getByteOffset(content, 0, location) else 0)
                } catch (exception: NumberFormatException) {
                    return 0
                }
            }

            return 0
        }

        // Returns the byte offset of the source string up to the matching search result.
        // Note: We need to convert the source string to a byte[] because SQLite provides
        // indices and lengths in bytes. See: https://www.sqlite.org/fts3.html#offsets
        @JvmStatic
        fun getByteOffset(text: Spannable, start: Int, end: Int): Int {
            var startPos = start
            val source = text.toString()
            val sourceBytes = source.toByteArray()

            val substring: String
            val length = sourceBytes.size

            // starting index cannot be negative
            if (startPos < 0) {
                startPos = 0
            }

            if (startPos > length - 1) {
                // if start is past the end of string
                return 0
            } else if (end > length - 1) {
                // end is past the end of the string, so cap at string's end
                substring = String(sourceBytes.copyOfRange(startPos, length - 1))
            } else {
                // start and end are both valid indices
                substring = String(sourceBytes.copyOfRange(startPos, end))
            }

            try {
                return substring.length - substring.toByteArray(charset(CHARSET)).size
            } catch (e: UnsupportedEncodingException) {
                return 0
            }
        }
    }

    private var mThread: Thread? = null
    private var mMatches: String? = null
    private var mIndex: Int = 0
    private var mSpannable: Spannable? = null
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
        val plainText = mPlainText ?: return
        highlightMatches(spannable, mMatches, plainText, mIndex, mFactory, mListener)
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
        synchronized(this) {
            stop()
            mSpannable = mTextView?.editableText
            mMatches = matches
            mIndex = columnIndex
            mPlainText = mTextView?.plainTextContent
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
