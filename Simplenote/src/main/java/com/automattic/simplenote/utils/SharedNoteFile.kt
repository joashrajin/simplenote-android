package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** A note too large for an Intent, as a file that the app it is shared with reads. */
object SharedNoteFile {
    /** An Intent to share can carry its text twice, and all that is on its way has about a megabyte. */
    const val MAX_INTENT_TEXT_LENGTH = 100_000

    private const val DIRECTORY = "shared_notes"
    private const val NAME = "note.txt"

    /** Writes [text] in place of what was shared before, and returns where an app allowed to can read it. */
    fun write(context: Context, text: String): Uri {
        val directory = directory(context)
        directory.mkdirs()
        val file = File(directory, NAME)
        file.writeText(text)
        return FileProvider.getUriForFile(context, "${context.packageName}.sharednotes", file)
    }

    fun clear(context: Context) {
        directory(context).deleteRecursively()
    }

    private fun directory(context: Context) = File(context.cacheDir, DIRECTORY)
}
