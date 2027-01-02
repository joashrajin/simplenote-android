package com.automattic.simplenote

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.JsonWriter
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesExportSource
import com.automattic.simplenote.repositories.NotesRepository
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** The notes export file, written the same way from Settings and from the note list. */
object NotesExport {
    private const val TEMP_PREFIX = "notes-export-"

    @JvmStatic
    fun createDocumentIntent(context: Context): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json")
        .putExtra(Intent.EXTRA_TITLE, context.getString(R.string.export_file))

    /**
     * Writes the notes of [repository] to [uri], reading one at a time, or only those that have not synced when
     * [isUnsyncedNotes] is true. The export is built in a file in [cacheDir] first, so that [uri] is only opened
     * once every note has been read. Runs off Main; returns write success.
     */
    suspend fun write(
        resolver: ContentResolver,
        uri: Uri,
        isUnsyncedNotes: Boolean,
        repository: NotesRepository,
        cacheDir: File,
    ): Int? {
        var built: File? = null
        return try {
            val source = repository.openNotesForExport()
            if (source == null) {
                write(resolver, uri, isUnsyncedNotes, repository.allNotesForExport())
            } else {
                val file = File.createTempFile(TEMP_PREFIX, null, cacheDir).also { built = it }
                val count = build(file, source, isUnsyncedNotes)
                openForOverwrite(resolver, uri)?.use { parcelFileDescriptor ->
                    file.inputStream().use { it.copyTo(FileOutputStream(parcelFileDescriptor.fileDescriptor)) }
                    count
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            built?.delete()
        }
    }

    /** Deletes what a process killed during an export or an import left in [cacheDir], which holds note text. */
    fun deleteLeftovers(cacheDir: File) {
        cacheDir.listFiles { file ->
            file.name.startsWith(TEMP_PREFIX) || file.name.startsWith(Importer.TEMP_PREFIX)
        }?.forEach { it.delete() }
    }

    // The same format as the other write, one note at a time.
    private suspend fun build(file: File, source: NotesExportSource, isUnsyncedNotes: Boolean): Int {
        var count = 0
        JsonWriter(file.bufferedWriter()).use { writer ->
            val trashed = ArrayList<String>()
            writer.setIndent("  ")
            writer.beginObject()

            writer.name("activeNotes").beginArray()
            for (key in source.keys) {
                val note = source.note(key) ?: continue
                if (isUnsyncedNotes && !note.isNew && !note.isModified) continue
                if (note.isDeleted) {
                    trashed.add(key)
                } else {
                    writeNote(writer, note)
                    count++
                }
            }
            writer.endArray()

            writer.name("trashedNotes").beginArray()
            // Also those restored since, which would otherwise be in neither list.
            for (key in trashed) {
                source.note(key)?.let {
                    writeNote(writer, it)
                    count++
                }
            }
            writer.endArray()

            writer.endObject()
        }
        return count
    }

    private fun writeNote(writer: JsonWriter, note: Note) {
        writer.beginObject()
        writer.name("id").value(note.simperiumKey)
        writer.name("content").value(note.content)
        writer.name("creationDate").value(note.creationDateString)
        writer.name("lastModified").value(note.modificationDateString)

        if (note.isPinned) writer.name("pinned").value(true)
        if (note.isMarkdownEnabled) writer.name("markdown").value(true)

        val tags = note.tags
        if (tags.isNotEmpty()) {
            writer.name("tags").beginArray()
            tags.sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { writer.value(it) }
            writer.endArray()
        }

        if (note.publishedUrl.isNotEmpty()) writer.name("publicURL").value(note.publishedUrl)

        writer.endObject()
    }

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
