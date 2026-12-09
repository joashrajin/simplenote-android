package com.automattic.simplenote.utils

import android.content.Context
import android.text.Spannable
import android.text.SpannableStringBuilder

class SearchSnippetFormatter(
    private val context: Context?,
    private val factory: SpanFactory,
    private val snippet: String?,
    private val checklistResId: Int
) {
    private fun parseSnippet(): Spannable {
        var builder = SpannableStringBuilder()
        val rawSnippet = snippet ?: return builder

        val normalized = rawSnippet.replace("\n", " ")
        var inMatch = false
        var position = 0

        do {
            if (inMatch) {
                val close = normalized.indexOf(CLOSE_MATCH, position)
                if (close == -1) {
                    builder.append(OPEN_MATCH).append(normalized.substring(position))
                    break
                }
                val highlighted = normalized.substring(position, close)
                val start = builder.length
                builder.append(highlighted)
                val end = builder.length
                for (span in factory.buildSpans(highlighted)) {
                    builder.setSpan(span, start, end, 0x0)
                }
                inMatch = false
                position = close + CLOSE_MATCH_LENGTH
            } else {
                val open = normalized.indexOf(OPEN_MATCH, position)
                if (open == -1) {
                    builder.append(normalized.substring(position))
                    break
                }
                builder.append(normalized.substring(position, open))
                inMatch = true
                position = open + OPEN_MATCH_LENGTH
            }
        } while (position > -1)

        if (context != null) {
            builder = ChecklistUtils.addChecklistSpansForRegexAndColor(
                context,
                builder,
                ChecklistUtils.CHECKLIST_REGEX,
                checklistResId,
                true
            ) as SpannableStringBuilder
        }

        return builder
    }

    fun toSpannableString(): Spannable = parseSnippet()

    fun interface SpanFactory {
        fun buildSpans(content: String?): Array<Any>
    }

    companion object {
        @Suppress("unused")
        const val OPEN_BRACKET = '<'
        const val OPEN_MATCH = "<match>"
        const val CLOSE_MATCH = "</match>"

        @JvmField
        val OPEN_MATCH_LENGTH = OPEN_MATCH.length

        @JvmField
        val CLOSE_MATCH_LENGTH = CLOSE_MATCH.length

        @JvmStatic
        fun formatString(
            context: Context?,
            snippet: String?,
            factory: SpanFactory,
            checkListResId: Int
        ): Spannable = SearchSnippetFormatter(context, factory, snippet, checkListResId).toSpannableString()
    }
}
