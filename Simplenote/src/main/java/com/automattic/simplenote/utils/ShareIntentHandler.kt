package com.automattic.simplenote.utils

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import com.automattic.simplenote.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

data class SharePayload(
    val content: String,
    val isVoiceShare: Boolean,
)

sealed class ShareParseResult {
    object NotAShare : ShareParseResult()
    data class Success(val payload: SharePayload) : ShareParseResult()
    object Empty : ShareParseResult()
    object FileTooLarge : ShareParseResult()
    object Unreadable : ShareParseResult()
    object UnsupportedBinary : ShareParseResult()
}

@Singleton
class ShareIntentHandler internal constructor(
    private val contentResolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher,
    private val maxStreamBytes: Int = MAX_STREAM_BYTES,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(context.contentResolver, ioDispatcher, MAX_STREAM_BYTES)

    fun isShareIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_SEND || isVoiceShareAction(action)
    }

    fun isVoiceShare(intent: Intent?): Boolean = isVoiceShareAction(intent?.action)

    /**
     * Resolves share intents that do not require stream I/O synchronously.
     * Returns null when [Intent.EXTRA_STREAM] must be read asynchronously via [parse].
     */
    fun parseSyncIfPossible(intent: Intent?): ShareParseResult? {
        if (!isShareIntent(intent)) {
            return ShareParseResult.NotAShare
        }
        val safeIntent = intent ?: return ShareParseResult.NotAShare
        val isVoiceShare = isVoiceShare(safeIntent)
        val subject = safeIntent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()
        val text = safeIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

        if (!text.isNullOrBlank()) {
            return ShareParseResult.Success(
                SharePayload(
                    content = combineSubjectAndBody(subject, text, isVoiceShare),
                    isVoiceShare = isVoiceShare,
                )
            )
        }

        val streamUri = getStreamUri(safeIntent)
        if (streamUri != null) {
            return null
        }

        return ShareParseResult.Empty
    }

    suspend fun parse(intent: Intent?): ShareParseResult {
        parseSyncIfPossible(intent)?.let { return it }
        val safeIntent = intent ?: return ShareParseResult.NotAShare
        val streamUri = getStreamUri(safeIntent) ?: return ShareParseResult.Empty
        val isVoiceShare = isVoiceShare(safeIntent)
        val subject = safeIntent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()

        return withContext(ioDispatcher) {
            readStreamPayload(streamUri, subject, isVoiceShare)
        }
    }

    private fun readStreamPayload(
        uri: Uri,
        subject: String?,
        isVoiceShare: Boolean,
    ): ShareParseResult {
        val bytes = try {
            val stream = contentResolver.openInputStream(uri) ?: return ShareParseResult.Unreadable
            stream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
                var totalRead = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) {
                        break
                    }
                    totalRead += read
                    if (totalRead > maxStreamBytes) {
                        return ShareParseResult.FileTooLarge
                    }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
        } catch (_: SecurityException) {
            return ShareParseResult.Unreadable
        } catch (_: IOException) {
            return ShareParseResult.Unreadable
        } catch (_: IllegalArgumentException) {
            return ShareParseResult.Unreadable
        }

        if (bytes.isEmpty()) {
            return ShareParseResult.Empty
        }

        if (containsBinaryControlBytes(bytes)) {
            return ShareParseResult.UnsupportedBinary
        }

        val decoded = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return ShareParseResult.UnsupportedBinary
        }.removePrefix(UTF8_BOM)

        if (decoded.isBlank()) {
            return ShareParseResult.Empty
        }

        return ShareParseResult.Success(
            SharePayload(
                content = combineSubjectAndBody(subject, decoded, isVoiceShare),
                isVoiceShare = isVoiceShare,
            )
        )
    }

    private fun containsBinaryControlBytes(bytes: ByteArray): Boolean {
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value == 0x00 || (value in 0x01..0x08) || (value in 0x0E..0x1F)) {
                return true
            }
        }
        return false
    }

    private fun combineSubjectAndBody(subject: String?, body: String, isVoiceShare: Boolean): String =
        if (!subject.isNullOrEmpty() && !isVoiceShare) {
            "$subject\n\n$body"
        } else {
            body
        }

    private fun getStreamUri(intent: Intent): Uri? =
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)

    private fun isVoiceShareAction(action: String?): Boolean =
        action == ACTION_VOICE_SEND_GM || action == ACTION_VOICE_SEND_SEARCH

    companion object {
        const val ACTION_VOICE_SEND_GM = "com.google.android.gm.action.AUTO_SEND"
        const val ACTION_VOICE_SEND_SEARCH = "com.google.android.voicesearch.action.AUTO_SEND"
        const val MAX_STREAM_BYTES = 1024 * 1024 // 1 MB
        private const val STREAM_BUFFER_SIZE = 8 * 1024
        private const val UTF8_BOM = "\uFEFF"
    }
}
