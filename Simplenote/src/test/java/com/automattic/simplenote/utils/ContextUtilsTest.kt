package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.IOException
import java.io.InputStream

class ContextUtilsTest {
    @Test
    fun readCssFilePreservesContentAndClosesTheAssetOnce() {
        val stream = TrackingInputStream("first\nsecond")

        val css = ContextUtils.readCssFile(contextWith(stream), CSS_FILE)

        assertEquals("first\nsecond\n", css)
        assertEquals(1, stream.closeCount)
    }

    @Test
    fun readCssFileClosesTheAssetOnceWhenReadingFails() {
        val stream = TrackingInputStream(readFailure = IOException("read failed"))

        val css = ContextUtils.readCssFile(contextWith(stream), CSS_FILE)

        assertNull(css)
        assertEquals(1, stream.closeCount)
    }

    @Test
    fun readCssFileKeepsSuccessfulContentWhenTheSingleCloseFails() {
        val stream = TrackingInputStream("body", closeFailure = IOException("close failed"))

        val css = ContextUtils.readCssFile(contextWith(stream), CSS_FILE)

        assertEquals("body\n", css)
        assertEquals(1, stream.closeCount)
    }

    private fun contextWith(stream: InputStream): Context {
        val assets: AssetManager = mock()
        val resources: Resources = mock()
        val context: Context = mock()
        whenever(assets.open(CSS_FILE)).thenReturn(stream)
        whenever(resources.assets).thenReturn(assets)
        whenever(context.resources).thenReturn(resources)
        return context
    }

    private class TrackingInputStream(
        content: String = "",
        private val readFailure: IOException? = null,
        private val closeFailure: IOException? = null,
    ) : InputStream() {
        private val bytes = content.toByteArray(Charsets.US_ASCII)
        private var position = 0
        var closeCount = 0
            private set

        override fun read(): Int {
            readFailure?.let { throw it }
            return if (position < bytes.size) bytes[position++].toInt() and 0xff else -1
        }

        override fun close() {
            closeCount++
            closeFailure?.let { throw it }
        }
    }

    private companion object {
        const val CSS_FILE = "style.css"
    }
}
