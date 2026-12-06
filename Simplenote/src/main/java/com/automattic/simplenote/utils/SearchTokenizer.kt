package com.automattic.simplenote.utils

class SearchTokenizer(private val mRawQuery: String?) {

    companion object {
        const val EMPTY = ""
        const val LITERAL = '/'
        const val SPACE = ' '
        const val DOUBLE_QUOTE = '"'
        const val SINGLE_QUOTE = '\''
        const val GLOB = '*'
        const val COLON = ':'
        const val ESCAPE = '\\'
        const val HYPHEN = '-'
    }

    private fun parseQuery(): String {
        if (mRawQuery.isNullOrEmpty()) {
            return EMPTY
        }

        val query = StringBuilder(mRawQuery.length)

        // iterate through each character
        val length = mRawQuery.length

        // if we have an open " or not
        var inStrictTerm = false

        // if we've detected a search term
        var inTerm = false

        // if we're doing a literal query
        var isLiteral = false

        // if the current char is a single or double quote
        var isQuoteChar: Boolean

        // if the previous char was an escape char
        var isEscaped = false

        var hasHyphen = false

        // the current character
        var current = '\u0000'
        var last: Char
        var quoteChar = '\u0000'

        for (position in 0 until length) {
            last = current
            current = mRawQuery[position]

            // if the last character was an \ and we weren't already escaped
            isEscaped = last == ESCAPE && !isEscaped
            // if it's a ' or " and it isn't be escaped
            isQuoteChar = !isEscaped && (current == SINGLE_QUOTE || current == DOUBLE_QUOTE)

            // if query starts with / we're just going to give the complete query
            if (position == 0 && current == LITERAL && length > 1) {
                isLiteral = true
                continue
            }

            // we're inside a quoted section and have found another quote, append and loop
            if (inStrictTerm && current == quoteChar) {
                query.append(current)
                inStrictTerm = false
                inTerm = false
                continue
            }

            // we're in a strict term and it's not a ", so append and continue
            if (inStrictTerm) {
                query.append(current)
                continue
            }

            // we've found a matching end quote
            if (isQuoteChar) {
                quoteChar = current
                // we were already in a term so end it with a glob
                if (inTerm && !isLiteral) query.append(charArrayOf(GLOB, SPACE))
                // start the strict term
                query.append(current)
                inStrictTerm = true
                inTerm = true
                continue
            }

            if (current == COLON && inTerm) {
                inTerm = false
                query.append(current)
                continue
            }

            if (current == HYPHEN && last != SPACE && position != 0) {
                // If we have a hyphen character between two terms, with no space between them
                if (!hasHyphen) {
                    val space = SPACE.toString()
                    val lastCharacter = last.toString()
                    val tokenStartIndex = query.lastIndexOf(space, query.indexOf(lastCharacter))
                    query.insert(Math.max(0, tokenStartIndex + 1), DOUBLE_QUOTE)
                    hasHyphen = true
                }
                query.append(current)
                continue
            }

            if (current == SPACE) {
                if (inTerm && !isLiteral) query.append(GLOB)
                if (hasHyphen) query.append(DOUBLE_QUOTE)
                query.append(current)
                inTerm = false
                hasHyphen = false
                continue
            }

            inTerm = true
            query.append(current)
        }

        // close the strict term
        if (inStrictTerm) query.append(quoteChar)
        if (inTerm && !inStrictTerm && !isLiteral) query.append(GLOB)
        if (hasHyphen) query.append(DOUBLE_QUOTE)

        return query.toString()
    }

    override fun toString(): String {
        return parseQuery()
    }
}
