package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.TypedArray
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.AdditionalMatchers.aryEq
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TextHighlighterTest {
    private lateinit var context: Context
    private lateinit var colors: TypedArray

    @Before
    fun setUp() {
        context = mock()
        colors = mock()
        whenever(context.obtainStyledAttributes(aryEq(ATTRIBUTES))).thenReturn(colors)
        whenever(colors.getColor(0, DEFAULT_FOREGROUND)).thenReturn(FOREGROUND_COLOR)
    }

    @Test
    fun constructorRecyclesAttributesWhenColorResolutionFails() {
        val failure = UnsupportedOperationException("not a color")
        whenever(colors.getColor(1, DEFAULT_BACKGROUND)).thenThrow(failure)

        val thrown = assertThrows(UnsupportedOperationException::class.java) { newHighlighter() }

        assertSame(failure, thrown)
        verify(colors).recycle()
    }

    @Test
    fun constructorPreservesColorFailureWhenRecycleAlsoFails() {
        val colorFailure = UnsupportedOperationException("not a color")
        val recycleFailure = IllegalStateException("recycle failed")
        whenever(colors.getColor(1, DEFAULT_BACKGROUND)).thenThrow(colorFailure)
        doThrow(recycleFailure).whenever(colors).recycle()

        val thrown = assertThrows(UnsupportedOperationException::class.java) { newHighlighter() }

        assertSame(colorFailure, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertSame(recycleFailure, thrown.suppressed.single())
        verify(colors).recycle()
    }

    @Test
    fun constructorPropagatesRecycleFailureAfterSuccessfulReads() {
        val recycleFailure = IllegalStateException("recycle failed")
        whenever(colors.getColor(1, DEFAULT_BACKGROUND)).thenReturn(BACKGROUND_COLOR)
        doThrow(recycleFailure).whenever(colors).recycle()

        val thrown = assertThrows(IllegalStateException::class.java) { newHighlighter() }

        assertSame(recycleFailure, thrown)
        verify(colors).recycle()
    }

    @Test
    fun constructorStoresResolvedColorsAndBuildsExpectedSpanTypes() {
        whenever(colors.getColor(1, DEFAULT_BACKGROUND)).thenReturn(BACKGROUND_COLOR)

        val highlighter = newHighlighter()
        val spans = highlighter.buildSpans()

        assertEquals(FOREGROUND_COLOR, highlighter.mForegroundColor)
        assertEquals(BACKGROUND_COLOR, highlighter.mBackgroundColor)
        assertEquals(2, spans.size)
        assertTrue(spans[0] is ForegroundColorSpan)
        assertTrue(spans[1] is BackgroundColorSpan)
        verify(colors).recycle()
    }

    private fun newHighlighter() = TextHighlighter(context, FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)

    private companion object {
        const val FOREGROUND_ATTRIBUTE = 1
        const val BACKGROUND_ATTRIBUTE = 2
        const val FOREGROUND_COLOR = 0xFF123456.toInt()
        const val BACKGROUND_COLOR = 0xFF654321.toInt()
        const val DEFAULT_FOREGROUND = 0xFFFF0000.toInt()
        const val DEFAULT_BACKGROUND = 0xFF00FFFF.toInt()
        val ATTRIBUTES = intArrayOf(FOREGROUND_ATTRIBUTE, BACKGROUND_ATTRIBUTE)
    }
}
