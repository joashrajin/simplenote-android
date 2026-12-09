package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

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
        val readFailure = IOException("read failed")
        val stream = TrackingInputStream("", readFailure = readFailure)

        val css = ContextUtils.readCssFile(contextWith(stream), CSS_FILE)

        assertNull(css)
        assertEquals(1, stream.closeCount)
    }

    @Test
    fun readCssFileKeepsSuccessfulContentWhenTheSingleCloseFails() {
        val closeFailure = IOException("close failed")
        val stream = TrackingInputStream("body", closeFailure = closeFailure)

        val css = ContextUtils.readCssFile(contextWith(stream), CSS_FILE)

        assertEquals("body\n", css)
        assertEquals(1, stream.closeCount)
    }

    private fun contextWith(stream: InputStream): Context {
        val context = mock(Context::class.java)
        val resources = mock(Resources::class.java)
        val assets = mock(AssetManager::class.java)
        `when`(context.resources).thenReturn(resources)
        `when`(resources.assets).thenReturn(assets)
        `when`(assets.open(CSS_FILE)).thenReturn(stream)
        return context
    }

    private class TrackingInputStream(
        content: String,
        private val readFailure: IOException? = null,
        private val closeFailure: IOException? = null
    ) : InputStream() {
        private val bytes = content.toByteArray(StandardCharsets.US_ASCII)
        private var position = 0
        var closeCount = 0
            private set

        override fun read(): Int {
            readFailure?.let { throw it }
            if (position >= bytes.size) {
                return -1
            }
            return bytes[position++].toInt() and 0xff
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
