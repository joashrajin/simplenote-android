package com.automattic.simplenote.utils

import android.annotation.SuppressLint
import android.content.Context
import android.text.NoCopySpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan

@SuppressLint("ResourceType")
class TextHighlighter(
    context: Context,
    foregroundResId: Int,
    backgroundResId: Int
) : MatchOffsetHighlighter.SpanFactory, SearchSnippetFormatter.SpanFactory {
    internal val foregroundColor: Int
    internal val backgroundColor: Int

    init {
        val colors = context.obtainStyledAttributes(intArrayOf(foregroundResId, backgroundResId))
        var failure: Throwable? = null
        try {
            foregroundColor = colors.getColor(0, 0xFFFF0000.toInt())
            backgroundColor = colors.getColor(1, 0xFF00FFFF.toInt())
        } catch (exception: Throwable) {
            failure = exception
            throw exception
        } finally {
            try {
                colors.recycle()
            } catch (recycleFailure: Throwable) {
                if (failure != null) {
                    failure.addSuppressed(recycleFailure)
                } else {
                    throw recycleFailure
                }
            }
        }
    }

    // These mark matches in an editor, so text copied from it mustn't take them along.
    override fun buildSpans(): Array<Any> = arrayOf(
        UncopiedForegroundColorSpan(foregroundColor),
        UncopiedBackgroundColorSpan(backgroundColor)
    )

    override fun buildSpans(content: String?): Array<Any> = arrayOf(
        ForegroundColorSpan(foregroundColor),
        BackgroundColorSpan(backgroundColor)
    )
}

private class UncopiedForegroundColorSpan(color: Int) : ForegroundColorSpan(color), NoCopySpan

private class UncopiedBackgroundColorSpan(color: Int) : BackgroundColorSpan(color), NoCopySpan
