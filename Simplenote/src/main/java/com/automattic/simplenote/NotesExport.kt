package com.automattic.simplenote

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.JsonWriter
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import kotlinx.coroutines.CancellationException
import java.io.BufferedWriter
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/** The notes export file, written the same way from Settings and from the note list. */
object NotesExport {
    @JvmStatic
    fun createDocumentIntent(context: Context): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json")
        .putExtra(Intent.EXTRA_TITLE, context.getString(R.string.export_file))

    /**
     * Streams notes from [repository] directly to [uri] in two filtered passes (`activeNotes` then `trashedNotes`),
     * writing only unsynced notes when [isUnsyncedNotes] is true. Runs off Main; returns write success.
     */
    suspend fun write(
        resolver: ContentResolver,
        uri: Uri,
        isUnsyncedNotes: Boolean,
        repository: NotesRepository,
    ): Boolean {
        val source = repository.openNotesForExport()
            ?: return write(resolver, uri, isUnsyncedNotes, repository.allNotesForExport())

        return try {
            openForOverwrite(resolver, uri)?.use { parcelFileDescriptor ->
                JsonWriter(
                    BufferedWriter(
                        OutputStreamWriter(
                            FileOutputStream(parcelFileDescriptor.fileDescriptor),
                            Charsets.UTF_8,
                        )
                    )
                ).use { writer ->
                    writer.setIndent("  ")
                    writer.beginObject()
                    writer.name("activeNotes")
                    writer.beginArray()
                    source.forEachNote(isUnsyncedNotes, false) { note ->
                        writeNote(writer, note)
                    }
                    writer.endArray()
                    writer.name("trashedNotes")
                    writer.beginArray()
                    source.forEachNote(isUnsyncedNotes, true) { note ->
                        writeNote(writer, note)
                    }
                    writer.endArray()
                    writer.endObject()
                    writer.flush()
                }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Writes [notes] to [uri], or only the notes that have not synced when [isUnsyncedNotes] is true. Runs off Main;
     * returns write success.
     */
    @JvmStatic
    fun write(resolver: ContentResolver, uri: Uri, isUnsyncedNotes: Boolean, notes: List<Note>): Boolean {
        return try {
            openForOverwrite(resolver, uri)?.use { parcelFileDescriptor ->
                JsonWriter(
                    BufferedWriter(
                        OutputStreamWriter(
                            FileOutputStream(parcelFileDescriptor.fileDescriptor),
                            Charsets.UTF_8,
                        )
                    )
                ).use { writer ->
                    writer.setIndent("  ")
                    writer.beginObject()
                    writer.name("activeNotes")
                    writer.beginArray()
                    for (note in notes) {
                        if (!note.isDeleted && (!isUnsyncedNotes || note.isNew || note.isModified)) {
                            writeNote(writer, note)
                        }
                    }
                    writer.endArray()
                    writer.name("trashedNotes")
                    writer.beginArray()
                    for (note in notes) {
                        if (note.isDeleted && (!isUnsyncedNotes || note.isNew || note.isModified)) {
                            writeNote(writer, note)
                        }
                    }
                    writer.endArray()
                    writer.endObject()
                    writer.flush()
                }
                true
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun writeNote(writer: JsonWriter, note: Note) {
        writer.beginObject()
        writer.name("id").value(note.simperiumKey)
        writer.name("content").value(note.content)
        writer.name("creationDate").value(note.creationDateString)
        writer.name("lastModified").value(note.modificationDateString)

        if (note.isPinned) {
            writer.name("pinned").value(true)
        }

        if (note.isMarkdownEnabled) {
            writer.name("markdown").value(true)
        }

        val tags = note.tags
        if (tags.isNotEmpty()) {
            writer.name("tags")
            writer.beginArray()
            for (tag in tags.sortedWith(String.CASE_INSENSITIVE_ORDER)) {
                writer.value(tag)
            }
            writer.endArray()
        }

        val publishedUrl = note.publishedUrl
        if (publishedUrl.isNotEmpty()) {
            writer.name("publicURL").value(publishedUrl)
        }

        writer.endObject()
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
