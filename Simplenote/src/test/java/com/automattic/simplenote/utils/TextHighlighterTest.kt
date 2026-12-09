package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.TypedArray
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.AdditionalMatchers.aryEq
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class TextHighlighterTest {
    @Test
    fun constructorRecyclesAttributesWhenColorResolutionFails() {
        val context = mock(Context::class.java)
        val colors = mock(TypedArray::class.java)
        val failure = UnsupportedOperationException("not a color")
        `when`(context.obtainStyledAttributes(aryEq(attributes()))).thenReturn(colors)
        `when`(colors.getColor(0, 0xFFFF0000.toInt())).thenReturn(FOREGROUND_COLOR)
        `when`(colors.getColor(1, 0xFF00FFFF.toInt())).thenThrow(failure)

        val thrown = assertThrows(UnsupportedOperationException::class.java) {
            TextHighlighter(context, FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)
        }

        assertSame(failure, thrown)
        verify(colors).recycle()
    }

    @Test
    fun constructorPreservesColorFailureWhenRecycleAlsoFails() {
        val context = mock(Context::class.java)
        val colors = mock(TypedArray::class.java)
        val colorFailure = UnsupportedOperationException("not a color")
        val recycleFailure = IllegalStateException("recycle failed")
        `when`(context.obtainStyledAttributes(aryEq(attributes()))).thenReturn(colors)
        `when`(colors.getColor(0, 0xFFFF0000.toInt())).thenReturn(FOREGROUND_COLOR)
        `when`(colors.getColor(1, 0xFF00FFFF.toInt())).thenThrow(colorFailure)
        doThrow(recycleFailure).`when`(colors).recycle()

        val thrown = assertThrows(UnsupportedOperationException::class.java) {
            TextHighlighter(context, FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)
        }

        assertSame(colorFailure, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertSame(recycleFailure, thrown.suppressed[0])
        verify(colors).recycle()
    }

    @Test
    fun constructorPropagatesRecycleFailureAfterSuccessfulReads() {
        val context = mock(Context::class.java)
        val colors = mock(TypedArray::class.java)
        val recycleFailure = IllegalStateException("recycle failed")
        `when`(context.obtainStyledAttributes(aryEq(attributes()))).thenReturn(colors)
        `when`(colors.getColor(0, 0xFFFF0000.toInt())).thenReturn(FOREGROUND_COLOR)
        `when`(colors.getColor(1, 0xFF00FFFF.toInt())).thenReturn(BACKGROUND_COLOR)
        doThrow(recycleFailure).`when`(colors).recycle()

        val thrown = assertThrows(IllegalStateException::class.java) {
            TextHighlighter(context, FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)
        }

        assertSame(recycleFailure, thrown)
        verify(colors).recycle()
    }

    @Test
    fun constructorStoresResolvedColorsAndBuildsExpectedSpanTypes() {
        val context = mock(Context::class.java)
        val colors = mock(TypedArray::class.java)
        `when`(context.obtainStyledAttributes(aryEq(attributes()))).thenReturn(colors)
        `when`(colors.getColor(0, 0xFFFF0000.toInt())).thenReturn(FOREGROUND_COLOR)
        `when`(colors.getColor(1, 0xFF00FFFF.toInt())).thenReturn(BACKGROUND_COLOR)

        val highlighter = TextHighlighter(
            context,
            FOREGROUND_ATTRIBUTE,
            BACKGROUND_ATTRIBUTE
        )
        val spans = highlighter.buildSpans()

        assertEquals(FOREGROUND_COLOR, highlighter.foregroundColor)
        assertEquals(BACKGROUND_COLOR, highlighter.backgroundColor)
        assertEquals(2, spans.size)
        assertTrue(spans[0] is ForegroundColorSpan)
        assertTrue(spans[1] is BackgroundColorSpan)
        verify(colors).recycle()
    }

    private companion object {
        const val FOREGROUND_ATTRIBUTE = 1
        const val BACKGROUND_ATTRIBUTE = 2
        const val FOREGROUND_COLOR = 0xFF123456.toInt()
        const val BACKGROUND_COLOR = 0xFF654321.toInt()

        fun attributes(): IntArray = intArrayOf(FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)
    }
}
