package com.automattic.simplenote.utils

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.graphics.Typeface
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ShareIntentHandlerTest {
    private val contentResolver: ContentResolver = mock()

    private fun createHandler(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        maxBytes: Int = ShareIntentHandler.MAX_STREAM_BYTES,
    ): ShareIntentHandler = ShareIntentHandler(contentResolver, dispatcher, maxBytes)

    @Test
    fun nonShareIntentsReturnNotAShare() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))

        assertEquals(ShareParseResult.NotAShare, handler.parse(null))
        assertEquals(ShareParseResult.NotAShare, handler.parse(Intent(Intent.ACTION_MAIN)))
        assertEquals(
            ShareParseResult.NotAShare,
            handler.parse(Intent("com.automattic.simplenote.NEW_NOTE"))
        )
    }

    @Test
    fun styledSpannableTextAndSubjectAreExtracted() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))
        val styledSubject = SpannableString("Article Title").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val styledBody = SpannableString("Highlighted quote").apply {
            setSpan(StyleSpan(Typeface.ITALIC), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val intent = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_SUBJECT, styledSubject)
            .putExtra(Intent.EXTRA_TEXT, styledBody)

        val result = handler.parse(intent)

        assertEquals(
            ShareParseResult.Success(SharePayload("Article Title\n\nHighlighted quote", isVoiceShare = false)),
            result
        )
    }

    @Test
    fun bothVoiceShareActionsOmitSubjectAndSetVoiceFlag() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))

        for (action in listOf(
            ShareIntentHandler.ACTION_VOICE_SEND_GM,
            ShareIntentHandler.ACTION_VOICE_SEND_SEARCH,
        )) {
            val intent = Intent(action)
                .putExtra(Intent.EXTRA_SUBJECT, "Note to self")
                .putExtra(Intent.EXTRA_TEXT, "Buy milk")

            assertTrue(action, handler.isVoiceShare(intent))
            assertEquals(
                action,
                ShareParseResult.Success(SharePayload("Buy milk", isVoiceShare = true)),
                handler.parse(intent)
            )
        }
    }

    @Test
    fun extraStreamUtf8FilesAreDecodedOnIoDispatcher() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val handler = createHandler(ioDispatcher)
        val uri = Uri.parse("content://com.example.files/notes.md")
        val markdown = "\uFEFF# Heading\n\nCol1,Col2\nHello 🌍"
        whenever(contentResolver.openInputStream(uri))
            .thenReturn(ByteArrayInputStream(markdown.toByteArray(StandardCharsets.UTF_8)))

        val intent = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_SUBJECT, "Imported")
            .putExtra(Intent.EXTRA_STREAM, uri)

        assertNull(handler.parseSyncIfPossible(intent))
        val result = handler.parse(intent)

        assertEquals(
            ShareParseResult.Success(
                SharePayload("Imported\n\n# Heading\n\nCol1,Col2\nHello 🌍", isVoiceShare = false)
            ),
            result
        )
    }

    @Test
    fun extraStreamUsedWhenExtraTextIsBlank() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))
        val uri = Uri.parse("content://com.example.files/data.csv")
        whenever(contentResolver.openInputStream(uri))
            .thenReturn(ByteArrayInputStream("a,b\n1,2".toByteArray(StandardCharsets.UTF_8)))

        val intent = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "   ")
            .putExtra(Intent.EXTRA_STREAM, uri)

        assertEquals(
            ShareParseResult.Success(SharePayload("a,b\n1,2", isVoiceShare = false)),
            handler.parse(intent)
        )
    }

    @Test
    fun extraStreamOverSizeLimitReturnsFileTooLarge() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler), maxBytes = 16)
        val uri = Uri.parse("content://com.example.files/large.txt")
        whenever(contentResolver.openInputStream(uri))
            .thenReturn(ByteArrayInputStream("0123456789abcdefX".toByteArray(StandardCharsets.UTF_8)))

        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri)

        assertEquals(ShareParseResult.FileTooLarge, handler.parse(intent))
    }

    @Test
    fun extraStreamWithBinaryBytesOrInvalidUtf8ReturnsUnsupportedBinary() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))

        val nulUri = Uri.parse("content://com.example.files/image.png")
        whenever(contentResolver.openInputStream(nulUri))
            .thenReturn(ByteArrayInputStream(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x0A)))
        assertEquals(
            ShareParseResult.UnsupportedBinary,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, nulUri))
        )

        val badUtf8Uri = Uri.parse("content://com.example.files/bad.bin")
        whenever(contentResolver.openInputStream(badUtf8Uri))
            .thenReturn(ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28)))
        assertEquals(
            ShareParseResult.UnsupportedBinary,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, badUtf8Uri))
        )
    }

    @Test
    fun unreadableExtraStreamReturnsUnreadable() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))

        val nullUri = Uri.parse("content://com.example.files/missing.txt")
        whenever(contentResolver.openInputStream(nullUri)).thenReturn(null)
        assertEquals(
            ShareParseResult.Unreadable,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, nullUri))
        )

        val deniedUri = Uri.parse("content://com.example.files/denied.txt")
        whenever(contentResolver.openInputStream(deniedUri)).thenThrow(SecurityException("denied"))
        assertEquals(
            ShareParseResult.Unreadable,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, deniedUri))
        )

        val missingUri = Uri.parse("content://com.example.files/not-found.txt")
        whenever(contentResolver.openInputStream(missingUri)).thenThrow(FileNotFoundException("not found"))
        assertEquals(
            ShareParseResult.Unreadable,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, missingUri))
        )

        val ioUri = Uri.parse("content://com.example.files/broken.txt")
        whenever(contentResolver.openInputStream(ioUri)).thenReturn(object : InputStream() {
            override fun read(): Int = throw IOException("io error")
        })
        assertEquals(
            ShareParseResult.Unreadable,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, ioUri))
        )
    }

    @Test
    fun emptySharePayloadsReturnEmpty() = runTest {
        val handler = createHandler(StandardTestDispatcher(testScheduler))

        assertEquals(ShareParseResult.Empty, handler.parse(Intent(Intent.ACTION_SEND)))
        assertEquals(
            ShareParseResult.Empty,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "  \n "))
        )

        val emptyUri = Uri.parse("content://com.example.files/empty.txt")
        whenever(contentResolver.openInputStream(emptyUri)).thenReturn(ByteArrayInputStream(ByteArray(0)))
        assertEquals(
            ShareParseResult.Empty,
            handler.parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, emptyUri))
        )
        assertFalse(handler.isVoiceShare(Intent(Intent.ACTION_SEND)))
    }
}
