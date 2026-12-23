package com.automattic.simplenote.utils

import android.content.Context
import com.simperium.client.User
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Text shared while logged out. It becomes the note with the key [noteKey] after the login. */
data class PendingShare(val noteKey: String, val text: String)

/**
 * Keeps text shared while logged out until the login, because the login screen's logout empties the note store. Each
 * share is a file of its own, which survives the app being killed and is left out of backups. The file is named after
 * the note it will become, so a share whose note is already there isn't saved a second time.
 */
@Singleton
class PendingShareStore internal constructor(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val expirationMillis: Long = EXPIRATION_MILLIS,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, DIRECTORY_NAME))

    private val lock = Any()
    private var hasExpired = false

    /** Returns false if the text could not be written. */
    fun add(text: String): Boolean = synchronized(lock) {
        val noteKey = UUID.randomUUID().toString().replace("-", "")
        val file = File(directory, noteKey)
        val unfinished = File(directory, noteKey + UNFINISHED_SUFFIX)

        try {
            directory.mkdirs()
            val json = JSONObject().put(KEY_TEXT, text).put(KEY_CREATED_AT_MILLIS, clock())
            FileOutputStream(unfinished).use { output ->
                output.write(json.toString().toByteArray(StandardCharsets.UTF_8))
                output.fd.sync()
            }
            unfinished.renameTo(file)
        } catch (exception: IOException) {
            AppLog.add(AppLog.Type.SYNC, "Failed to keep a share until login: ${exception.message}")
            false
        }
    }

    /** The shares that are still waiting, oldest first. Deletes the expired and the unreadable ones. */
    fun all(): List<PendingShare> = synchronized(lock) {
        directory.listFiles().orEmpty()
            .mapNotNull(::readOrDelete)
            .sortedBy { (createdAtMillis, _) -> createdAtMillis }
            .map { (_, share) -> share }
    }

    /** Whether a share was deleted for its age since the last call. */
    fun takeExpired(): Boolean = synchronized(lock) { hasExpired.also { hasExpired = false } }

    fun remove(noteKey: String) {
        synchronized(lock) { File(directory, noteKey).delete() }
    }

    fun clear() {
        synchronized(lock) { directory.deleteRecursively() }
    }

    private fun readOrDelete(file: File): Pair<Long, PendingShare>? {
        try {
            val json = JSONObject(file.readText(StandardCharsets.UTF_8))
            val createdAtMillis = json.getLong(KEY_CREATED_AT_MILLIS)
            // The clock can be set back while a share waits, which puts the share in the future.
            val isExpired = clock() - createdAtMillis !in -expirationMillis..expirationMillis
            val isUnfinished = file.name.endsWith(UNFINISHED_SUFFIX)
            if (!isExpired && !isUnfinished) {
                return createdAtMillis to PendingShare(file.name, json.getString(KEY_TEXT))
            }
            if (!isUnfinished) {
                hasExpired = true
            }
        } catch (_: JSONException) {
            // Deleted below.
        } catch (exception: IOException) {
            AppLog.add(AppLog.Type.SYNC, "Failed to read a waiting share: ${exception.message}")
            return null
        }

        file.delete()
        return null
    }

    companion object {
        /** Long enough for an emailed login link or a new account. After that, the next login may be someone else's. */
        const val EXPIRATION_MILLIS = 24 * 60 * 60 * 1000L
        private const val DIRECTORY_NAME = "pending_shares"
        private const val UNFINISHED_SUFFIX = ".tmp"
        private const val KEY_TEXT = "text"
        private const val KEY_CREATED_AT_MILLIS = "created_at_millis"
    }
}

/** Whether a login is stored, accepted by the server or not. A failed login can leave an empty token behind. */
fun User.hasStoredLogin(): Boolean = !accessToken.isNullOrEmpty()
