package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A note too large for an Intent, as a file that the app it is shared with reads. */
object SharedNoteFile {
    private const val DIRECTORY = "shared_notes"
    private const val NAME = "note.txt"

    // Long enough for the app it went to, which can take its time, e.g. to send the file once it has a network.
    private val KEPT_MILLIS = TimeUnit.DAYS.toMillis(1)

    /**
     * Writes [text] to a file of its own, so that what was shared before stays as it was, and returns where an app
     * allowed to can read it. The file's name is the same for every share.
     */
    fun write(context: Context, text: String): Uri {
        deleteOld(context)
        val directory = File(directory(context), UUID.randomUUID().toString())
        directory.mkdirs()
        val file = File(directory, NAME)
        file.writeText(text)
        return FileProvider.getUriForFile(context, "${context.packageName}.sharednotes", file)
    }

    /** Deletes what was shared over a day ago. */
    fun deleteOld(context: Context) {
        val oldestKept = System.currentTimeMillis() - KEPT_MILLIS
        directory(context).listFiles()?.filter { it.lastModified() < oldestKept }?.forEach { it.deleteRecursively() }
    }

    fun clear(context: Context) {
        directory(context).deleteRecursively()
    }

    private fun directory(context: Context) = File(context.cacheDir, DIRECTORY)
}

/** Hands out the shared notes. It is made with the app's process, which is when old files go. */
class SharedNoteFileProvider : FileProvider() {
    override fun onCreate(): Boolean {
        SharedNoteFile.deleteOld(context!!)
        return super.onCreate()
    }
}
