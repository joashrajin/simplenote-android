package com.automattic.simplenote

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.FileUtils
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.Reader
import java.io.StringReader
import java.text.ParseException
import java.util.Locale

class Importer(
    private val notesRepository: NotesRepository,
    private val tagsRepository: TagsRepository,
) {
    @VisibleForTesting
    @Throws(ImportException::class)
    internal fun dispatchFileImport(fileType: String?, content: String): Int =
        when (fileType?.lowercase(Locale.ROOT)) {
            "json" -> importJsonStream { StringReader(content) }
            "md", "markdown" -> importMarkdown(content)
            "txt" -> importPlaintext(content)
            else -> throw ImportException(FailureReason.UnknownExportType)
        }

    @VisibleForTesting
    @Throws(ImportException::class)
    internal fun importJsonStream(openReader: () -> Reader): Int {
        try {
            JsonReader(openReader()).use { reader ->
                validateJsonExport(reader)
            }
            return JsonReader(openReader()).use { reader ->
                saveJsonExport(reader)
            }
        } catch (e: Exception) {
            when (e) {
                is JSONException,
                is ParseException,
                is IllegalStateException,
                is MalformedJsonException,
                is EOFException -> throw ImportException(FailureReason.ParseError)
                is IOException -> throw ImportException(FailureReason.FileError)
                else -> throw e
            }
        }
    }

    private fun importPlaintext(content: String): Int {
        val note = notesRepository.noteForImport(content)
        addNote(note)
        requireStored(listOf(note))
        return 1
    }

    private fun importMarkdown(content: String): Int {
        val note = notesRepository.noteForImport(content)
        note.enableMarkdown()
        addNote(note)
        requireStored(listOf(note))
        return 1
    }

    // Saying they are imported while they are only in memory would lose them for whoever deletes the file.
    private fun requireStored(notes: List<Note>) {
        if (notesRepository.failedToStore(notes)) throw ImportException(FailureReason.FileError)
    }

    private fun addNote(note: Note) {
        for (tagName in note.tags) {
            if (!tagsRepository.saveTag(tagName)) {
                note.removeTag(tagName)
            }
        }

        notesRepository.saveImportedNote(note)
    }

    private fun validateJsonExport(reader: JsonReader) {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw JSONException("Export root must be a JSON object")
        }

        var hasActiveNotes = false
        var hasTrashedNotes = false

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "activeNotes" -> {
                    hasActiveNotes = true
                    validateNotesArray(reader, "activeNotes")
                }
                "trashedNotes" -> {
                    hasTrashedNotes = true
                    validateNotesArray(reader, "trashedNotes")
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw MalformedJsonException("Unexpected trailing JSON content")
        }

        if (!hasActiveNotes && !hasTrashedNotes) {
            throw JSONException("Neither activeNotes nor trashedNotes is present")
        }
    }

    private fun validateNotesArray(reader: JsonReader, fieldName: String) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw JSONException("$fieldName is present but is not an array")
        }

        reader.beginArray()
        while (reader.hasNext()) {
            validateNote(reader)
        }
        reader.endArray()
    }

    private fun validateNote(reader: JsonReader) {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw JSONException("Note entry must be a JSON object")
        }

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "creationDate" -> validateDate(reader, "creationDate")
                "lastModified" -> validateDate(reader, "lastModified")
                "tags" -> {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw JSONException("tags must be a JSON array")
                    }
                    reader.skipValue()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun validateDate(reader: JsonReader, fieldName: String) {
        if (reader.peek() != JsonToken.STRING) {
            throw JSONException("$fieldName must be a string")
        }
        DateTimeUtils.getDateCalendar(reader.nextString())
    }

    private fun saveJsonExport(reader: JsonReader): Int {
        var importedCount = 0

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "activeNotes" -> importedCount += saveNotesArray(reader, isTrashed = false)
                "trashedNotes" -> importedCount += saveNotesArray(reader, isTrashed = true)
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        return importedCount
    }

    private fun saveNotesArray(reader: JsonReader, isTrashed: Boolean): Int {
        var count = 0

        reader.beginArray()
        while (reader.hasNext()) {
            val noteJson = readJsonObject(reader)
            val note = notesRepository.noteForImport(noteJson)
            if (isTrashed) {
                note.isDeleted = true
            }
            addNote(note)
            requireStored(listOf(note))
            count++
        }
        reader.endArray()

        return count
    }

    private fun readJsonObject(reader: JsonReader): JSONObject {
        val obj = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            obj.put(name, readJsonValue(reader))
        }
        reader.endObject()
        return obj
    }

    private fun readJsonArray(reader: JsonReader): JSONArray {
        val array = JSONArray()
        reader.beginArray()
        while (reader.hasNext()) {
            array.put(readJsonValue(reader))
        }
        reader.endArray()
        return array
    }

    private fun readJsonValue(reader: JsonReader): Any = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> readJsonObject(reader)
        JsonToken.BEGIN_ARRAY -> readJsonArray(reader)
        JsonToken.STRING -> reader.nextString()
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NULL -> {
            reader.nextNull()
            JSONObject.NULL
        }
        JsonToken.NUMBER -> {
            val raw = reader.nextString()
            raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw
        }
        else -> throw JSONException("Unexpected JSON token: ${reader.peek()}")
    }

    enum class FailureReason {
        FileError,
        UnknownExportType,
        ParseError
    }

    class ImportException(val reason: FailureReason) : Exception()

    companion object {
        @JvmStatic
        @Throws(ImportException::class)
        fun fromUri(
            context: Context,
            uri: Uri,
            notesRepository: NotesRepository,
            tagsRepository: TagsRepository,
        ): Int {
            try {
                var fileType = FileUtils.getFileExtension(context, uri)?.lowercase(Locale.ROOT)
                val importer = Importer(notesRepository, tagsRepository)
                val importedCount = when (fileType) {
                    "json" -> try {
                        importer.importJsonStream { FileUtils.openReader(context, uri) }
                    } catch (e: ImportException) {
                        // Only the name calls it JSON: a text file that is no export still imports as the text it is.
                        if (e.reason != FailureReason.ParseError ||
                            FileUtils.getProviderExtension(context, uri) != "txt"
                        ) {
                            throw e
                        }
                        fileType = "txt"
                        importer.dispatchFileImport(fileType, FileUtils.readFile(context, uri))
                    }
                    "md", "markdown", "txt" ->
                        importer.dispatchFileImport(fileType, FileUtils.readFile(context, uri))
                    else -> throw ImportException(FailureReason.UnknownExportType)
                }

                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.SETTINGS_IMPORT_NOTES,
                    AnalyticsTracker.CATEGORY_NOTE,
                    "import_notes_type_$fileType"
                )
                return importedCount
            } catch (_: IOException) {
                throw ImportException(FailureReason.FileError)
            }
        }
    }
}
