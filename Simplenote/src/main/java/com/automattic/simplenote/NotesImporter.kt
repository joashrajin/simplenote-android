package com.automattic.simplenote

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import com.automattic.simplenote.Importer.FailureReason
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.AppLog

/** Runs a notes import and maps its outcome to the message the settings screen shows. */
object NotesImporter {

    /** Returns the message to show, or null when there is no context to read [uri] with. */
    @StringRes
    @JvmStatic
    fun importNotes(
        context: Context?,
        uri: Uri,
        notesRepository: NotesRepository,
        tagsRepository: TagsRepository,
    ): Int? {
        AppLog.add(AppLog.Type.IMPORT, "Importing notes from $uri.")

        if (context == null) {
            AppLog.add(AppLog.Type.IMPORT, "Could not import notes since activity is null")
            return null
        }

        return try {
            Importer.fromUri(context, uri, notesRepository, tagsRepository)
            AppLog.add(AppLog.Type.IMPORT, "Notes imported correctly!")
            R.string.import_message_success
        } catch (e: Importer.ImportException) {
            AppLog.add(AppLog.Type.IMPORT, logMessageFor(e.reason) + e.message)
            messageFor(e.reason)
        }
    }

    @StringRes
    @JvmStatic
    fun messageFor(reason: FailureReason): Int = when (reason) {
        FailureReason.FileError -> R.string.import_error_file
        FailureReason.ParseError -> R.string.import_error_parse
        FailureReason.UnknownExportType -> R.string.import_unknown
    }

    private fun logMessageFor(reason: FailureReason): String = when (reason) {
        FailureReason.FileError -> "File error while importing note. Exception: "
        FailureReason.ParseError -> "Parse error while importing note. Exception: "
        FailureReason.UnknownExportType -> "Unknown error while importing note. Exception: "
    }
}
