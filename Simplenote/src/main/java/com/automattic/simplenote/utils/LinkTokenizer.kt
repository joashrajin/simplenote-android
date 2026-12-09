package com.automattic.simplenote.utils

import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.widget.MultiAutoCompleteTextView

class LinkTokenizer : MultiAutoCompleteTextView.Tokenizer {
    override fun findTokenEnd(text: CharSequence, cursor: Int): Int {
        var i = cursor
        val length = text.length

        while (i < length) {
            if (text[i] == CHARACTER_BRACKET_CLOSE) {
                return i
            }
            i++
        }

        return length
    }

    override fun findTokenStart(text: CharSequence, cursor: Int): Int {
        var i = cursor

        while (i > 0 && text[i - 1] != CHARACTER_BRACKET_OPEN) {
            i--
        }

        if (i < 1 || text[i - 1] != CHARACTER_BRACKET_OPEN) {
            return cursor
        }

        return i
    }

    override fun terminateToken(text: CharSequence?): CharSequence {
        val sourceText = text.toString()
        val escapedText = SpannableStringBuilder(sourceText)
        if (text is Spanned) {
            TextUtils.copySpansFrom(text, 0, text.length, Any::class.java, escapedText, 0)
        }
        for (i in sourceText.length - 1 downTo 0) {
            val character = sourceText[i]
            if (character == CHARACTER_BACKSLASH ||
                character == CHARACTER_BRACKET_OPEN ||
                character == CHARACTER_BRACKET_CLOSE
            ) {
                escapedText.insert(i, CHARACTER_BACKSLASH.toString())
            }
        }
        val terminatedText = "$escapedText$CHARACTER_BRACKET_CLOSE"

        return if (text is Spanned) {
            SpannableString(terminatedText).also { spannableString ->
                TextUtils.copySpansFrom(
                    escapedText,
                    0,
                    escapedText.length,
                    Any::class.java,
                    spannableString,
                    0
                )
            }
        } else {
            terminatedText
        }
    }

    private companion object {
        const val CHARACTER_BACKSLASH = '\\'
        const val CHARACTER_BRACKET_CLOSE = ']'
        const val CHARACTER_BRACKET_OPEN = '['
    }
}
