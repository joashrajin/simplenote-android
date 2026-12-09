package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.content.res.TypedArray
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalMatchers.aryEq
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TextHighlighterBehaviorTest {
    @Test
    fun buildSpansWithContentReturnsFreshColoredSpansOnEachCall() {
        val context = mock(Context::class.java)
        val colors = mock(TypedArray::class.java)
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(1, 2)))).thenReturn(colors)
        `when`(colors.getColor(0, 0xFFFF0000.toInt())).thenReturn(0xFF112233.toInt())
        `when`(colors.getColor(1, 0xFF00FFFF.toInt())).thenReturn(0xFF445566.toInt())

        val highlighter = TextHighlighter(context, 1, 2)
        val firstSpans = highlighter.buildSpans("needle")
        val secondSpans = highlighter.buildSpans("needle")

        assertEquals(2, firstSpans.size)
        assertNotSame(firstSpans[0], secondSpans[0])
        assertNotSame(firstSpans[1], secondSpans[1])
        assertEquals(0xFF112233.toInt(), (firstSpans[0] as ForegroundColorSpan).foregroundColor)
        assertEquals(0xFF445566.toInt(), (firstSpans[1] as BackgroundColorSpan).backgroundColor)
    }
}
