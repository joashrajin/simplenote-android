package com.automattic.simplenote.utils

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AlertDialog
import com.automattic.simplenote.PreferencesStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.FileOutputStream

object LogoutSafetyUtils {

    @JvmStatic
    fun createExportDocumentIntent(context: Context): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, context.getString(R.string.export_file))

    @JvmStatic
    fun handleExportDocumentResult(
        context: Context,
        result: ActivityResult,
        onDocument: (Uri) -> Unit,
    ) {
        val resultData = result.data
        if (result.resultCode != Activity.RESULT_OK || resultData == null) {
            return
        }

        val uri = resultData.data
        if (uri == null) {
            Toast.makeText(context, context.getString(R.string.export_message_failure), Toast.LENGTH_SHORT).show()
            return
        }

        onDocument(uri)
    }

    @JvmStatic
    fun checkUnsyncedNotesAndLogOut(
        context: Context,
        scope: CoroutineScope,
        repository: NotesRepository,
        inFlight: Job?,
        onExportUnsynced: () -> Unit,
        onLogOut: () -> Unit,
    ): Job = PreferencesStreams.hasUnsyncedNotes(
        scope = scope,
        repository = repository,
        inFlight = inFlight,
    ) { hasUnsyncedNotes ->
        if (!hasUnsyncedNotes) {
            onLogOut()
        } else if (context !is Activity || (!context.isFinishing && !context.isDestroyed)) {
            showUnsyncedNotesDialog(context, onExportUnsynced, onLogOut)
        }
    }

    @JvmStatic
    fun showUnsyncedNotesDialog(
        context: Context,
        onExportUnsynced: () -> Unit,
        onLogOut: () -> Unit,
    ): AlertDialog = destructiveAlertDialogBuilder(context)
        .setTitle(R.string.unsynced_notes)
        .setMessage(R.string.unsynced_notes_message)
        .setPositiveButton(R.string.log_out_anyway) { _, _ -> onLogOut() }
        .setNeutralButton(R.string.export_unsynced_notes) { _, _ -> onExportUnsynced() }
        .setNegativeButton(R.string.cancel, null)
        .show()

    @JvmStatic
    fun exportNotes(
        context: Context,
        scope: CoroutineScope,
        repository: NotesRepository,
        uri: Uri,
        isUnsyncedNotes: Boolean,
    ) {
        val resolver = context.contentResolver
        PreferencesStreams.exportNotes(
            scope,
            repository,
            { notes -> writeExportedNotes(resolver, uri, isUnsyncedNotes, notes) },
            { success ->
                val messageRes = if (success) R.string.export_message_success else R.string.export_message_failure
                Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_SHORT).show()
            },
        )
    }

    @JvmStatic
    fun writeExportedNotes(
        resolver: ContentResolver,
        uri: Uri,
        isUnsyncedNotes: Boolean,
        notes: List<Note>,
    ): Boolean {
        return try {
            val activeNotes = JSONArray()
            val trashedNotes = JSONArray()

            for (note in notes) {
                if (isUnsyncedNotes && !note.isNew && !note.isModified) {
                    continue
                }

                val noteJson = JSONObject()
                noteJson.put("id", note.simperiumKey)
                noteJson.put("content", note.content)
                noteJson.put("creationDate", note.creationDateString)
                noteJson.put("lastModified", note.modificationDateString)

                if (note.isPinned) {
                    noteJson.put("pinned", true)
                }

                if (note.isMarkdownEnabled) {
                    noteJson.put("markdown", true)
                }

                val tags = note.tags
                if (tags.isNotEmpty()) {
                    noteJson.put("tags", JSONArray(tags.sortedWith(String.CASE_INSENSITIVE_ORDER)))
                }

                if (note.publishedUrl.isNotEmpty()) {
                    noteJson.put("publicURL", note.publishedUrl)
                }

                if (note.isDeleted) {
                    trashedNotes.put(noteJson)
                } else {
                    activeNotes.put(noteJson)
                }
            }

            val account = JSONObject()
            account.put("activeNotes", activeNotes)
            account.put("trashedNotes", trashedNotes)

            openForOverwrite(resolver, uri)?.use { parcelFileDescriptor ->
                FileOutputStream(parcelFileDescriptor.fileDescriptor)
                    .write(account.toString(2).replace("\\/", "/").toByteArray())
                true
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    // "wt" truncates a larger existing file; some providers reject it, and "w" is still better than failing.
    @JvmStatic
    @Throws(FileNotFoundException::class)
    fun openForOverwrite(resolver: ContentResolver, uri: Uri): ParcelFileDescriptor? =
        try {
            resolver.openFileDescriptor(uri, "wt")
        } catch (e: FileNotFoundException) {
            resolver.openFileDescriptor(uri, "w")
        } catch (e: IllegalArgumentException) {
            resolver.openFileDescriptor(uri, "w")
        } catch (e: UnsupportedOperationException) {
            resolver.openFileDescriptor(uri, "w")
        }
}
