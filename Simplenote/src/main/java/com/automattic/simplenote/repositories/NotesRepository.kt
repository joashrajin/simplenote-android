package com.automattic.simplenote.repositories

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import kotlinx.coroutines.flow.Flow
import org.json.JSONException
import org.json.JSONObject
import java.text.ParseException
import java.util.Calendar

/**
 * Read surface over the notes bucket. Each method reproduces an existing query shape:
 * [search] the note list queries behind SearchQueryBuilder, [getNote] the bucket lookups that
 * treat a missing object as absence (with the LoadNoteTask fallback scan of the object store
 * before concluding absence), [trashedNoteCount] NotesActivity.updateTrashMenuItem,
 * [interlinkSuggestions] the NoteEditorFragment link autocomplete, [referencesTo]
 * the InfoBottomSheetDialog inbound-link scan, and [hasUnsyncedNotes] plus
 * [allNotesForExport] the PreferencesFragment logout and export scans.
 *
 * The write surface reproduces the legacy mutation sequences: [createNote] the shared-content
 * and welcome-note paths (the NoteListFragment FAB path sets more fields before its single
 * save and needs an extended surface at wiring time), [setTrashed] NotesActivity.trashNote/onUndo
 * and TrashNotesTask,
 * [setPinned] NoteUtils.setNotePin, [emptyTrash] EmptyTrashTask, [permanentlyDelete] the
 * NoteUtils.showDialogDeletePermanently single-note delete, [setPreviewEnabled] and
 * [setPublished] the editor toggles, [getRevisions] the history sheet request, and
 * [noteChanges] the bucket listeners NotesActivity registers.
 *
 * The import surface ([noteForImport], [saveImportedNote]) stays split and non-suspending so the
 * Importer can reproduce its legacy sequence on the caller's thread: every note of a JSON export
 * built before the first save, the tag fixups (whose removeTag carries its own save) in between,
 * then exactly one closing save per note.
 */
interface NotesRepository {
    suspend fun search(request: NoteSearchRequest): NoteQueryResult

    /** [request] to read in parts, or null when [search] is to read it whole. */
    suspend fun openTextSearch(request: NoteSearchRequest): TextSearch? = null

    /** The note as last saved, even if the bucket hasn't stored that save yet. */
    suspend fun getNote(key: String): Note?

    /** The note as the bucket has it, without saves it hasn't stored yet. */
    suspend fun getStoredNote(key: String): Note? = getNote(key)

    /** Whether the note is there, also one too long for [getNote] to read. */
    suspend fun isStored(key: String): Boolean = getNote(key) != null

    /** As [getNote], but a note the bucket cannot look up is null right away, without reading every note for it. */
    suspend fun lookUpNote(key: String): Note? = getNote(key)

    suspend fun trashedNoteCount(): Int
    suspend fun interlinkSuggestions(
        titleFilter: String,
        sort: SortOrder,
        excludeNoteKey: String? = null,
    ): NoteQueryResult
    suspend fun referencesTo(key: String): List<NoteReference>
    suspend fun hasUnsyncedNotes(): Boolean

    /** Whether a write is still under way, which may not have saved its notes yet. */
    fun hasUnfinishedWrites(): Boolean = false

    suspend fun allNotesForExport(): List<Note>

    /** The notes for an export, read one at a time, or null when only [allNotesForExport] can give them. */
    suspend fun openNotesForExport(): NotesExportSource? = null

    // A non-null key can throw BucketObjectNameInvalid; the caller owns key validity.
    suspend fun createNote(content: String = "", key: String? = null): Note
    suspend fun saveNote(note: Note)

    /** An unsaved note built exactly as Note.fromContent built the txt/md imports. */
    fun noteForImport(content: String): Note

    /** An unsaved note built exactly as Note.fromExportedJson built the JSON imports. */
    @Throws(JSONException::class, ParseException::class)
    fun noteForImport(exportedJson: JSONObject): Note

    fun saveImportedNote(note: Note)

    /** Waits for the saves of [notes] to be tried, and returns whether there was no room for one. */
    fun failedToStore(notes: List<Note>): Boolean = false

    // The four flag writes return the objects they saved. A read straight after one can still return the stored
    // copy from before it, because Bucket.sync writes in the background.

    /** The notes under [keys], at the requested state; a missing key is left out. */
    suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note>
    suspend fun emptyTrash()

    /** The notes under [keys], at the requested state; a missing key is left out. */
    suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note>

    /** Only a note in the trash is deleted. */
    suspend fun permanentlyDelete(key: String)

    /** The saved note, or null for a missing key. */
    suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note?

    /** The saved note, or null for a missing key. */
    suspend fun setPublished(key: String, published: Boolean): Note?
    suspend fun getRevisions(key: String, max: Int): RevisionsResult
    fun noteChanges(): Flow<NoteChange>
}

/** As [NotesRepository.permanentlyDelete], and returns the note if that keeps it, being no longer in the trash. */
suspend fun NotesRepository.permanentlyDeleteUnlessRestored(key: String): Note? {
    val restored = getNote(key)?.takeUnless { it.isDeleted }
    permanentlyDelete(key)
    return restored
}

sealed class NoteChange {
    data class Saved(val key: String) : NoteChange()
    data class Deleted(val key: String) : NoteChange()
    data class NetworkChanged(val type: Bucket.ChangeType, val key: String?) : NoteChange()
}

sealed class RevisionsResult {
    data class Success(val revisions: List<Note>) : RevisionsResult()
    object Failure : RevisionsResult()
}

sealed class NoteQueryResult {
    // The cursor is live and filled on the IO dispatcher; ownership transfers to the caller,
    // who must close it.
    data class Notes(val cursor: Bucket.ObjectCursor<Note>, val searchSnapshot: String?) : NoteQueryResult()
    object InvalidQuery : NoteQueryResult()
}

data class NoteReference(
    val key: String,
    val title: String,
    val date: Calendar,
    val count: Int,
)

interface NotesExportSource {
    /** Every note there is when the source is opened. */
    val keys: Collection<String>

    /** The newest copy of the note, or null once it is deleted. Fails after a logout, which takes the others too. */
    suspend fun note(key: String): Note?
}
