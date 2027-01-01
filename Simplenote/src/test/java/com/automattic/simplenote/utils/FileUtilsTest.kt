package com.automattic.simplenote.utils

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

class FileUtilsTest {
    private lateinit var contentResolver: ContentResolver
    private lateinit var context: Context
    private lateinit var uri: Uri

    @Before
    fun setUp() {
        contentResolver = mock()
        context = mock()
        uri = mock()
        whenever(context.contentResolver).thenReturn(contentResolver)
    }

    @Test
    fun readFilePreservesLinesAndClosesTheStream() {
        val inputStream = TrackingInputStream("first\nsecond".toByteArray())
        whenever(contentResolver.openInputStream(uri)).thenReturn(inputStream)

        assertEquals("first\nsecond\n", FileUtils.readFile(context, uri))
        assertEquals(1, inputStream.closeCount)
    }

    @Test
    fun readFileClosesTheStreamWhenReadingFails() {
        val readFailure = IOException("read failed")
        val inputStream = TrackingInputStream(readFailure = readFailure)
        whenever(contentResolver.openInputStream(uri)).thenReturn(inputStream)

        val thrown = assertThrows(IOException::class.java) {
            FileUtils.readFile(context, uri)
        }

        assertSame(readFailure, thrown)
        assertEquals(1, inputStream.closeCount)
    }

    @Test
    fun readFilePreservesReadFailureWhenCloseAlsoFails() {
        val readFailure = IOException("read failed")
        val closeFailure = IOException("close failed")
        val inputStream = TrackingInputStream(readFailure = readFailure, closeFailure = closeFailure)
        whenever(contentResolver.openInputStream(uri)).thenReturn(inputStream)

        val thrown = assertThrows(IOException::class.java) {
            FileUtils.readFile(context, uri)
        }

        assertSame(readFailure, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertSame(closeFailure, thrown.suppressed.single())
        assertEquals(1, inputStream.closeCount)
    }

    @Test
    fun readFileReportsNullProviderStreamAsFileNotFound() {
        whenever(contentResolver.openInputStream(uri)).thenReturn(null)

        assertThrows(FileNotFoundException::class.java) {
            FileUtils.readFile(context, uri)
        }
    }

    @Test
    fun openReaderReturnsBufferedReaderAndClosesUnderlyingStream() {
        val inputStream = TrackingInputStream("hello\nworld".toByteArray())
        whenever(contentResolver.openInputStream(uri)).thenReturn(inputStream)

        val content = FileUtils.openReader(context, uri).use { it.readText() }

        assertEquals("hello\nworld", content)
        assertEquals(1, inputStream.closeCount)
    }

    @Test
    fun openReaderReportsNullProviderStreamAsFileNotFound() {
        whenever(contentResolver.openInputStream(uri)).thenReturn(null)

        assertThrows(FileNotFoundException::class.java) {
            FileUtils.openReader(context, uri)
        }
    }

    @Test
    fun getFileExtensionDelegatesResolverTypeToMimeTypeMap() {
        val mimeTypeMap = mock<MimeTypeMap>()
        whenever(contentResolver.getType(uri)).thenReturn("text/markdown")

        Mockito.mockStatic(MimeTypeMap::class.java).use { mimeTypeMapStatic ->
            mimeTypeMapStatic.`when`<MimeTypeMap> { MimeTypeMap.getSingleton() }.thenReturn(mimeTypeMap)
            whenever(mimeTypeMap.getExtensionFromMimeType("text/markdown")).thenReturn("md")

            assertEquals("md", FileUtils.getFileExtension(context, uri))
        }
    }

    @Test
    fun getFileExtensionPropagatesNullResolverTypeAsNull() {
        val mimeTypeMap = mock<MimeTypeMap>()
        whenever(contentResolver.getType(uri)).thenReturn(null)

        Mockito.mockStatic(MimeTypeMap::class.java).use { mimeTypeMapStatic ->
            mimeTypeMapStatic.`when`<MimeTypeMap> { MimeTypeMap.getSingleton() }.thenReturn(mimeTypeMap)

            assertNull(FileUtils.getFileExtension(context, uri))
        }
    }

    @Test
    fun getFileExtensionPrefersDisplayNameOverMimeTypeAndNormalizesUppercase() {
        val cursor = mockDisplayNameCursor("My Notes.MARKDOWN")
        whenever(
            contentResolver.query(
                eq(uri),
                eq(arrayOf(OpenableColumns.DISPLAY_NAME)),
                anyOrNull(),
                anyOrNull(),
                anyOrNull(),
            )
        ).thenReturn(cursor)
        whenever(contentResolver.getType(uri)).thenReturn("text/plain")
        val mimeTypeMap = mock<MimeTypeMap>()

        Mockito.mockStatic(MimeTypeMap::class.java).use { mimeTypeMapStatic ->
            mimeTypeMapStatic.`when`<MimeTypeMap> { MimeTypeMap.getSingleton() }.thenReturn(mimeTypeMap)
            whenever(mimeTypeMap.getExtensionFromMimeType("text/plain")).thenReturn("txt")

            assertEquals("markdown", FileUtils.getFileExtension(context, uri))
        }
        verify(cursor).close()
    }

    @Test
    fun getFileExtensionFallsBackToUriPathWhenDisplayNameHasNoExtension() {
        val cursor = mockDisplayNameCursor("backup")
        whenever(
            contentResolver.query(
                eq(uri),
                eq(arrayOf(OpenableColumns.DISPLAY_NAME)),
                anyOrNull(),
                anyOrNull(),
                anyOrNull(),
            )
        ).thenReturn(cursor)
        whenever(uri.lastPathSegment).thenReturn("primary:Documents/Export.JSON")

        assertEquals("json", FileUtils.getFileExtension(context, uri))
        verify(cursor).close()
    }

    @Test
    fun getFileExtensionFallsBackToMimeTypeWhenDisplayNameAndUriPathLackExtension() {
        val cursor = mockDisplayNameCursor("notes")
        whenever(
            contentResolver.query(
                eq(uri),
                eq(arrayOf(OpenableColumns.DISPLAY_NAME)),
                anyOrNull(),
                anyOrNull(),
                anyOrNull(),
            )
        ).thenReturn(cursor)
        whenever(uri.lastPathSegment).thenReturn("document-123")
        whenever(contentResolver.getType(uri)).thenReturn("text/plain")
        val mimeTypeMap = mock<MimeTypeMap>()

        Mockito.mockStatic(MimeTypeMap::class.java).use { mimeTypeMapStatic ->
            mimeTypeMapStatic.`when`<MimeTypeMap> { MimeTypeMap.getSingleton() }.thenReturn(mimeTypeMap)
            whenever(mimeTypeMap.getExtensionFromMimeType("text/plain")).thenReturn("TXT")

            assertEquals("txt", FileUtils.getFileExtension(context, uri))
        }
        verify(cursor).close()
    }

    @Test
    fun getFileExtensionIgnoresDotfilesAndFallsBackToUriPath() {
        whenever(
            contentResolver.query(
                eq(uri),
                any(),
                anyOrNull(),
                anyOrNull(),
                anyOrNull(),
            )
        ).thenThrow(SecurityException("denied"))
        whenever(uri.lastPathSegment).thenReturn("folder/note.MD")

        assertEquals("md", FileUtils.getFileExtension(context, uri))
    }

    private fun mockDisplayNameCursor(displayName: String): Cursor = mock {
        whenever(it.moveToFirst()).thenReturn(true)
        whenever(it.getColumnIndex(OpenableColumns.DISPLAY_NAME)).thenReturn(0)
        whenever(it.isNull(0)).thenReturn(false)
        whenever(it.getString(0)).thenReturn(displayName)
    }

    private class TrackingInputStream(
        private val bytes: ByteArray = byteArrayOf(),
        private val readFailure: IOException? = null,
        private val closeFailure: IOException? = null,
    ) : InputStream() {
        var closeCount = 0
            private set
        private var index = 0

        override fun read(): Int {
            readFailure?.let { throw it }
            return if (index < bytes.size) bytes[index++].toInt() and 0xff else -1
        }

        override fun close() {
            closeCount++
            closeFailure?.let { throw it }
        }
    }
}
