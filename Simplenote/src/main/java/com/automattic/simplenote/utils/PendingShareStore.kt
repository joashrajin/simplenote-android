package com.automattic.simplenote.utils

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PendingShareStore internal constructor(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val expirationMillis: Long = EXPIRATION_MILLIS,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        file = File(context.noBackupFilesDir ?: context.filesDir, PENDING_SHARE_FILE_NAME),
        clock = System::currentTimeMillis,
        expirationMillis = EXPIRATION_MILLIS,
    )

    private val lock = Any()

    fun save(payload: SharePayload) {
        synchronized(lock) {
            try {
                file.parentFile?.mkdirs()
                val json = JSONObject().apply {
                    put(KEY_CONTENT, payload.content)
                    put(KEY_IS_VOICE_SHARE, payload.isVoiceShare)
                    put(KEY_CREATED_AT_MILLIS, clock())
                }
                val tempFile = File(file.parentFile, "${file.name}.tmp")
                tempFile.writeText(json.toString(), StandardCharsets.UTF_8)
                if (!tempFile.renameTo(file)) {
                    file.writeText(json.toString(), StandardCharsets.UTF_8)
                    tempFile.delete()
                }
            } catch (exception: IOException) {
                AppLog.add(AppLog.Type.SYNC, "Failed to persist pending share: ${exception.message}")
            } catch (exception: JSONException) {
                AppLog.add(AppLog.Type.SYNC, "Failed to serialize pending share: ${exception.message}")
            }
        }
    }

    fun consume(): SharePayload? {
        synchronized(lock) {
            if (!file.exists()) {
                return null
            }

            val raw = try {
                file.readText(StandardCharsets.UTF_8)
            } catch (_: IOException) {
                null
            } finally {
                deleteFilesLocked()
            } ?: return null

            return try {
                val json = JSONObject(raw)
                val content = json.optString(KEY_CONTENT, "")
                val isVoiceShare = json.optBoolean(KEY_IS_VOICE_SHARE, false)
                val createdAtMillis = json.optLong(KEY_CREATED_AT_MILLIS, -1L)
                val ageMillis = clock() - createdAtMillis

                if (content.isBlank() || createdAtMillis < 0L || ageMillis !in 0..expirationMillis) {
                    null
                } else {
                    SharePayload(content = content, isVoiceShare = isVoiceShare)
                }
            } catch (_: JSONException) {
                null
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            deleteFilesLocked()
        }
    }

    private fun deleteFilesLocked() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    companion object {
        const val EXPIRATION_MILLIS = 15 * 60 * 1000L
        private const val PENDING_SHARE_FILE_NAME = "pending_share.json"
        private const val KEY_CONTENT = "content"
        private const val KEY_IS_VOICE_SHARE = "is_voice_share"
        private const val KEY_CREATED_AT_MILLIS = "created_at_millis"
    }
}
