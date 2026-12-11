package com.automattic.simplenote

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.automattic.simplenote.models.Note
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.FileOutputStream

/**
 * Builds the Simplenote JSON export and writes it to the document the user picked. It holds no fragment state, so
 * the settings screen can call it whichever UI hosts it.
 */
object NotesExporter {

    /** [unsyncedOnly] keeps only the notes that are new or modified locally, for the logout warning's export. */
    @JvmStatic
    fun toJson(notes: List<Note>, unsyncedOnly: Boolean): String {
        val activeNotes = JSONArray()
        val trashedNotes = JSONArray()

        for (note in notes) {
            if (unsyncedOnly && !note.isNew && !note.isModified) {
                continue
            }

            if (note.isDeleted) {
                trashedNotes.put(noteJson(note))
            } else {
                activeNotes.put(noteJson(note))
            }
        }

        val account = JSONObject()
        account.put("activeNotes", activeNotes)
        account.put("trashedNotes", trashedNotes)
        return account.toString(2).replace("\\/", "/")
    }

    /** Never throws: any failure, including a provider that cannot open [uri], returns false. */
    @JvmStatic
    fun write(resolver: ContentResolver, uri: Uri, notes: List<Note>, unsyncedOnly: Boolean): Boolean =
        try {
            val json = toJson(notes, unsyncedOnly)
            openForOverwrite(resolver, uri)?.use { parcelFileDescriptor ->
                FileOutputStream(parcelFileDescriptor.fileDescriptor).write(json.toByteArray())
                true
            } ?: false
        } catch (_: Exception) {
            false
        }

    // "wt" truncates a larger existing file; some providers reject it, and "w" is still better than failing.
    @JvmStatic
    @Throws(FileNotFoundException::class)
    fun openForOverwrite(resolver: ContentResolver, uri: Uri): ParcelFileDescriptor? =
        try {
            resolver.openFileDescriptor(uri, "wt")
        } catch (_: FileNotFoundException) {
            resolver.openFileDescriptor(uri, "w")
        } catch (_: IllegalArgumentException) {
            resolver.openFileDescriptor(uri, "w")
        } catch (_: UnsupportedOperationException) {
            resolver.openFileDescriptor(uri, "w")
        }

    private fun noteJson(note: Note): JSONObject {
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

        return noteJson
    }
}
