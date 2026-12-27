package com.automattic.simplenote

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.FileUtils
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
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
            "json" -> importJsonFile(content)
            "md", "markdown" -> importMarkdown(content)
            "txt" -> importPlaintext(content)
            else -> throw ImportException(FailureReason.UnknownExportType)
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

    private fun importJsonFile(content: String): Int {
        try {
            return importJsonExport(JSONObject(content))
        } catch (e: Exception) {
            when (e) {
                is JSONException, is ParseException -> throw ImportException(FailureReason.ParseError)
                else -> throw e
            }
        }
    }

    private fun importJsonExport(export: JSONObject): Int {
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
        requireStored(notesList)

        return notesList.size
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
                val content = FileUtils.readFile(context, uri)
                val importer = Importer(notesRepository, tagsRepository)
                val importedCount = try {
                    importer.dispatchFileImport(fileType, content)
                } catch (e: ImportException) {
                    // Only the name calls it JSON: a text file that is no export still imports as the text it is.
                    if (e.reason != FailureReason.ParseError ||
                        FileUtils.getProviderExtension(context, uri) != "txt"
                    ) {
                        throw e
                    }
                    fileType = "txt"
                    importer.dispatchFileImport(fileType, content)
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
