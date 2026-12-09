package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.TypedArray
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.AdditionalMatchers.aryEq
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class ThemeUtilsTest {
    @Test
    fun themeTextColorKeepsTheNullContextFallback() {
        assertEquals(0, ThemeUtils.getThemeTextColorId(null))
    }

    @Test
    fun themeTextColorRecyclesAttributesWhenLookupFails() {
        val context = mock(Context::class.java)
        val attributes = mock(TypedArray::class.java)
        val failure = UnsupportedOperationException("not a resource")
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(R.attr.colorOnSurface))))
            .thenReturn(attributes)
        `when`(attributes.getResourceId(0, android.R.color.black)).thenThrow(failure)

        val thrown = assertThrows(UnsupportedOperationException::class.java) {
            ThemeUtils.getThemeTextColorId(context)
        }

        assertSame(failure, thrown)
        verify(attributes).recycle()
    }

    @Test
    fun colorResourceRecyclesAttributesWhenLookupFails() {
        val context = mock(Context::class.java)
        val attributes = mock(TypedArray::class.java)
        val failure = UnsupportedOperationException("not a resource")
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(COLOR_ATTRIBUTE)))).thenReturn(attributes)
        `when`(attributes.getResourceId(0, android.R.color.black)).thenThrow(failure)

        val thrown = assertThrows(UnsupportedOperationException::class.java) {
            ThemeUtils.getColorResourceFromAttribute(context, COLOR_ATTRIBUTE)
        }

        assertSame(failure, thrown)
        verify(attributes).recycle()
    }

    @Test
    fun colorResourcePreservesLookupFailureWhenRecycleAlsoFails() {
        val context = mock(Context::class.java)
        val attributes = mock(TypedArray::class.java)
        val lookupFailure = UnsupportedOperationException("not a resource")
        val recycleFailure = IllegalStateException("recycle failed")
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(COLOR_ATTRIBUTE)))).thenReturn(attributes)
        `when`(attributes.getResourceId(0, android.R.color.black)).thenThrow(lookupFailure)
        doThrow(recycleFailure).`when`(attributes).recycle()

        val thrown = assertThrows(UnsupportedOperationException::class.java) {
            ThemeUtils.getColorResourceFromAttribute(context, COLOR_ATTRIBUTE)
        }

        assertSame(lookupFailure, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertSame(recycleFailure, thrown.suppressed[0])
        verify(attributes).recycle()
    }

    @Test
    fun colorResourcePropagatesRecycleFailureAfterSuccessfulLookup() {
        val context = mock(Context::class.java)
        val attributes = mock(TypedArray::class.java)
        val recycleFailure = IllegalStateException("recycle failed")
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(COLOR_ATTRIBUTE)))).thenReturn(attributes)
        `when`(attributes.getResourceId(0, android.R.color.black)).thenReturn(COLOR_RESOURCE)
        doThrow(recycleFailure).`when`(attributes).recycle()

        val thrown = assertThrows(IllegalStateException::class.java) {
            ThemeUtils.getColorResourceFromAttribute(context, COLOR_ATTRIBUTE)
        }

        assertSame(recycleFailure, thrown)
        verify(attributes).recycle()
    }

    @Test
    fun colorResourceReturnsResolvedResourceAndRecyclesAttributes() {
        val context = mock(Context::class.java)
        val attributes = mock(TypedArray::class.java)
        `when`(context.obtainStyledAttributes(aryEq(intArrayOf(COLOR_ATTRIBUTE)))).thenReturn(attributes)
        `when`(attributes.getResourceId(0, android.R.color.black)).thenReturn(COLOR_RESOURCE)

        val colorResource = ThemeUtils.getColorResourceFromAttribute(context, COLOR_ATTRIBUTE)

        assertEquals(COLOR_RESOURCE, colorResource)
        verify(attributes).recycle()
    }

    private companion object {
        const val COLOR_ATTRIBUTE = 1
        const val COLOR_RESOURCE = 2
    }
}
