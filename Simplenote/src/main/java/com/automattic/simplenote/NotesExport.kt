package com.automattic.simplenote

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.Note
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** The notes export file, written the same way from Settings and from the note list. */
object NotesExport {
    @JvmStatic
    fun createDocumentIntent(context: Context): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json")
        .putExtra(Intent.EXTRA_TITLE, context.getString(R.string.export_file))

    /**
     * Writes [notes] to [uri], or only the notes that have not synced when [isUnsyncedNotes] is true. Runs off Main;
     * returns the number of exported notes on success, or null if writing fails.
     */
    @JvmStatic
    fun write(resolver: ContentResolver, uri: Uri, isUnsyncedNotes: Boolean, notes: List<Note>): Int? {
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
                activeNotes.length() + trashedNotes.length()
            }
        } catch (e: Exception) {
            null
        }
    }

    // "wt" truncates a larger existing file; some providers reject it, and "w" is still better than failing.
    @VisibleForTesting
    @JvmStatic
    @Throws(FileNotFoundException::class)
    internal fun openForOverwrite(resolver: ContentResolver, uri: Uri): ParcelFileDescriptor? =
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
