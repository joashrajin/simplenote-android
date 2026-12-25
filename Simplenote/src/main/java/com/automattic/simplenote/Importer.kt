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
import java.io.BufferedReader
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.text.ParseException

class Importer(
    private val notesRepository: NotesRepository,
    private val tagsRepository: TagsRepository,
) {
    @VisibleForTesting
    @Throws(ImportException::class)
    internal fun dispatchFileImport(fileType: String?, content: String) {
        when (fileType) {
            "json" -> importJsonFile(content)
            "md" -> importMarkdown(content)
            "txt" -> importPlaintext(content)
            else -> throw ImportException(FailureReason.UnknownExportType)
        }
    }

    /**
     * Streams a JSON export in two passes over [openStream]: Pass 1 validates root keys, array types,
     * note fields, and timestamps in O(1) memory before Pass 2 constructs notes, saves tags, and calls
     * [NotesRepository.saveImportedNote].
     */
    @VisibleForTesting
    @Throws(ImportException::class, IOException::class)
    internal fun importJsonStream(openStream: () -> InputStream) {
        try {
            // Pass 1: validate the entire JSON document before any repository write.
            openStream().use { inputStream ->
                JsonReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))).use { reader ->
                    validateJsonExport(reader)
                }
            }

            // Pass 2: stream notes one by one, saving tags and each note immediately.
            openStream().use { inputStream ->
                JsonReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))).use { reader ->
                    importJsonExportStream(reader)
                }
            }
        } catch (e: MalformedJsonException) {
            throw ImportException(FailureReason.ParseError)
        } catch (e: EOFException) {
            throw ImportException(FailureReason.ParseError)
        } catch (e: IllegalStateException) {
            throw ImportException(FailureReason.ParseError)
        } catch (e: JSONException) {
            throw ImportException(FailureReason.ParseError)
        } catch (e: ParseException) {
            throw ImportException(FailureReason.ParseError)
        }
    }

    private fun validateJsonExport(reader: JsonReader) {
        var hasActiveNotes = false
        var hasTrashedNotes = false

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "activeNotes" -> {
                    hasActiveNotes = true
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw JSONException("activeNotes is present but is not an array")
                    }
                    validateNotesArray(reader)
                }
                "trashedNotes" -> {
                    hasTrashedNotes = true
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw JSONException("trashedNotes is present but is not an array")
                    }
                    validateNotesArray(reader)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw MalformedJsonException("Unexpected trailing tokens after root object")
        }

        if (!hasActiveNotes && !hasTrashedNotes) {
            throw JSONException("Neither activeNotes nor trashedNotes is present")
        }
    }

    private fun validateNotesArray(reader: JsonReader) {
        reader.beginArray()
        while (reader.hasNext()) {
            validateNoteObject(reader)
        }
        reader.endArray()
    }

    private fun validateNoteObject(reader: JsonReader) {
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "creationDate", "lastModified" -> {
                    if (reader.peek() != JsonToken.STRING) {
                        throw JSONException("Timestamp must be a string")
                    }
                    DateTimeUtils.parseUtcIsoDateMillis(reader.nextString())
                }
                "tags" -> {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw JSONException("tags is present but is not an array")
                    }
                    reader.beginArray()
                    while (reader.hasNext()) {
                        reader.skipValue()
                    }
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun importJsonExportStream(reader: JsonReader) {
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "activeNotes" -> importNotesArray(reader, isDeleted = false)
                "trashedNotes" -> importNotesArray(reader, isDeleted = true)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun importNotesArray(reader: JsonReader, isDeleted: Boolean) {
        reader.beginArray()
        while (reader.hasNext()) {
            val noteJson = readNoteJsonObject(reader)
            val note = notesRepository.noteForImport(noteJson)
            if (isDeleted) {
                note.isDeleted = true
            }
            addNote(note)
        }
        reader.endArray()
    }

    private fun readNoteJsonObject(reader: JsonReader): JSONObject {
        val noteJson = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            when (val name = reader.nextName()) {
                "content" -> when (reader.peek()) {
                    JsonToken.STRING, JsonToken.NUMBER -> noteJson.put(name, reader.nextString())
                    JsonToken.BOOLEAN -> noteJson.put(name, reader.nextBoolean().toString())
                    JsonToken.NULL -> reader.nextNull()
                    else -> reader.skipValue()
                }
                "creationDate", "lastModified" -> {
                    noteJson.put(name, reader.nextString())
                }
                "pinned", "markdown" -> when (reader.peek()) {
                    JsonToken.BOOLEAN -> noteJson.put(name, reader.nextBoolean())
                    JsonToken.STRING -> noteJson.put(name, reader.nextString().equals("true", ignoreCase = true))
                    else -> reader.skipValue()
                }
                "tags" -> {
                    val tags = JSONArray()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        when (reader.peek()) {
                            JsonToken.STRING, JsonToken.NUMBER -> tags.put(reader.nextString())
                            JsonToken.BOOLEAN -> tags.put(reader.nextBoolean().toString())
                            JsonToken.NULL -> reader.nextNull()
                            else -> reader.skipValue()
                        }
                    }
                    reader.endArray()
                    noteJson.put(name, tags)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return noteJson
    }

    private fun importPlaintext(content: String) {
        addNote(notesRepository.noteForImport(content))
    }

    private fun importMarkdown(content: String) {
        val note = notesRepository.noteForImport(content)
        note.enableMarkdown()
        addNote(note)
    }

    private fun addNote(note: Note) {
        for (tagName in note.tags) {
            if (!tagsRepository.saveTag(tagName)) {
                note.removeTag(tagName)
            }
        }

        notesRepository.saveImportedNote(note)
    }

    private fun importJsonFile(content: String) {
        try {
            importJsonExport(JSONObject(content))
        } catch (e: Exception) {
            when (e) {
                is JSONException, is ParseException -> throw ImportException(FailureReason.ParseError)
                else -> throw e
            }
        }
    }

    private fun importJsonExport(export: JSONObject) {
        val hasActiveNotes = export.has("activeNotes")
        val hasTrashedNotes = export.has("trashedNotes")

        if (!hasActiveNotes && !hasTrashedNotes) {
            throw JSONException("Neither activeNotes nor trashedNotes is present")
        }

        val activeNotes = export.optJSONArray("activeNotes")
        if (hasActiveNotes && activeNotes == null) {
            throw JSONException("activeNotes is present but is not an array")
        }

        val trashedNotes = export.optJSONArray("trashedNotes")
        if (hasTrashedNotes && trashedNotes == null) {
            throw JSONException("trashedNotes is present but is not an array")
        }

        val notesList = ArrayList<Note>()

        if (activeNotes != null) {
            for (i in 0 until activeNotes.length()) {
                val note = notesRepository.noteForImport(activeNotes.getJSONObject(i))
                notesList.add(note)
            }
        }

        if (trashedNotes != null) {
            for (j in 0 until trashedNotes.length()) {
                val note = notesRepository.noteForImport(trashedNotes.getJSONObject(j))
                note.isDeleted = true

                notesList.add(note)
            }
        }

        for (note in notesList) {
            addNote(note)
        }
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
        ) {
            try {
                val fileType = FileUtils.getFileExtension(context, uri)
                val importer = Importer(notesRepository, tagsRepository)
                when (fileType) {
                    "json" -> importer.importJsonStream {
                        context.contentResolver.openInputStream(uri)
                            ?: throw FileNotFoundException("Unable to open input stream")
                    }
                    "md", "txt" -> importer.dispatchFileImport(
                        fileType,
                        FileUtils.readFile(context, uri),
                    )
                    else -> throw ImportException(FailureReason.UnknownExportType)
                }

                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.SETTINGS_IMPORT_NOTES,
                    AnalyticsTracker.CATEGORY_NOTE,
                    "import_notes_type_$fileType"
                )
            } catch (_: IOException) {
                throw ImportException(FailureReason.FileError)
            }
        }
    }
}
