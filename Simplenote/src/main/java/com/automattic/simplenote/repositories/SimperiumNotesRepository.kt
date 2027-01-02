package com.automattic.simplenote.repositories

import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.Log
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteSaves
import com.automattic.simplenote.models.changeNotes
import com.automattic.simplenote.models.getAllUnstored
import com.automattic.simplenote.models.getStored
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.models.getUnstoredKeys
import com.automattic.simplenote.models.hasDeleted
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.models.nullIfTooLong
import com.automattic.simplenote.models.readAgainWhileRowsChange
import com.automattic.simplenote.models.resetCount
import com.automattic.simplenote.models.unsavedKeys
import com.automattic.simplenote.models.whenAllStored
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.JoinedRows
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.GhostMissingException
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.text.ParseException
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

class SimperiumNotesRepository @Inject constructor(
    private val notesBucket: Bucket<Note>,
    private val searchQueryBuilder: SearchQueryBuilder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val searchDatabase: NoteSearchDatabase = NoteSearchDatabase { null },
) : NotesRepository {
    private val previewWrites = Mutex()
    private val unfinishedWrites = AtomicInteger()

    override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
        var cursor: Bucket.ObjectCursor<Note>? = null
        return try {
            val result = cancellingQuery { signal ->
                val queryCursor = execute(request, signal)
                cursor = queryCursor
                // The cursor fills lazily, so an invalid Query.FullTextMatch term surfaces on the first count.
                queryCursor.count
                NoteQueryResult.Notes(queryCursor, request.rawSearch)
            }
            cursor = null
            result
        } catch (exception: SQLiteException) {
            closeCursorAfterFailure(cursor, exception)
            Log.e(Simplenote.TAG, "Invalid SQL statement", exception)
            currentCoroutineContext().ensureActive()
            NoteQueryResult.InvalidQuery
        } catch (exception: Throwable) {
            closeCursorAfterFailure(cursor, exception)
            throw exception
        }
    }

    private fun execute(request: NoteSearchRequest, signal: CancellationSignal): Bucket.ObjectCursor<Note> =
        execute(searchQueryBuilder.build(notesBucket, request), signal)

    private fun execute(
        query: Query<Note>,
        signal: CancellationSignal,
        excludeNoteKey: String? = null,
    ): Bucket.ObjectCursor<Note> {
        val statements = searchDatabase.statements()
        val keyToExclude = excludeNoteKey?.takeIf { it.isNotEmpty() }
        return if (statements == null) {
            val rawCursor = query.execute()
            if (keyToExclude == null) rawCursor else ExcludingKeyCursor(rawCursor, keyToExclude)
        } else {
            val rawCursor = if (keyToExclude == null) {
                statements.allRows(query, signal)
            } else {
                statements.allRows(query, signal, keyToExclude)
            }
            NoteRows(rawCursor, notesBucket, statements)
        }
    }

    private fun Query<Note>.hasWords() = conditions.any { it.comparisonType == Query.ComparisonType.MATCH }

    override suspend fun openTextSearch(request: NoteSearchRequest): TextSearch? = try {
        // Without text there are no words to read in parts, and a trip to another thread would delay the first list.
        if (request.rawSearch.isNullOrBlank()) null else cancellingQuery { signal ->
            val order = searchQueryBuilder.buildOrder(notesBucket, request)
            val statements = if (order.hasWords()) searchDatabase.statements() else null
            statements?.order(order, signal)?.use { cursor ->
                val docids = LinkedHashMap<String, Long>()
                while (cursor.moveToNext()) {
                    docids.getOrPut(cursor.getString(1)) { cursor.getLong(0) }
                }
                SimperiumTextSearch(statements, searchQueryBuilder.build(notesBucket, request), docids)
            }
        }
    } catch (exception: SQLiteException) {
        // search() reads it then, and says what is wrong with it.
        Log.e(Simplenote.TAG, "Unable to read the search in parts", exception)
        null
    }

    private inner class SimperiumTextSearch(
        private val statements: SearchStatements<Note>,
        private val query: Query<Note>,
        private val docids: Map<String, Long>,
    ) : TextSearch {
        override val keys: List<String> = docids.keys.toList()

        override suspend fun rows(keys: List<String>): Bucket.ObjectCursor<Note> {
            // Held here too, for a caller that is cancelled just as the rows are ready and never gets them.
            var rows: Bucket.ObjectCursor<Note>? = null
            return try {
                cancellingQuery { signal -> readRows(keys, signal).also { rows = it } }
            } catch (exception: Throwable) {
                closeCursorAfterFailure(rows, exception)
                throw exception
            }
        }

        private fun readRows(keys: List<String>, signal: CancellationSignal): Bucket.ObjectCursor<Note> {
            var cursor: Cursor = statements.rowsOfDocids(query, keys.mapNotNull(docids::get), signal)
            try {
                // A save gives a note's text a new docid. Such a note is looked up by its key, which reads much more.
                val missing = keys.toHashSet()
                val keyColumn = cursor.getColumnIndexOrThrow(KEY_COLUMN)
                while (cursor.moveToNext()) {
                    missing.remove(cursor.getString(keyColumn))
                }
                cursor.moveToPosition(-1)
                if (missing.isNotEmpty()) {
                    cursor = JoinedRows(cursor, statements.rowsOfKeys(query, missing.toList(), signal))
                }
                // Read while cancelling can still stop it.
                cursor.count
                return NoteRows(cursor, notesBucket, statements)
            } catch (exception: Throwable) {
                cursor.close()
                throw exception
            }
        }
    }

    // Cancelling stops the statement inside the database, so that the next search doesn't wait for this one.
    private suspend fun <T> cancellingQuery(block: suspend (CancellationSignal) -> T): T = coroutineScope {
        val signal = CancellationSignal()
        val result = async(ioDispatcher) {
            try {
                block(signal)
            } catch (exception: OperationCanceledException) {
                throw CancellationException("The query was cancelled").apply { initCause(exception) }
            }
        }
        try {
            result.await()
        } finally {
            if (!result.isCompleted) {
                signal.cancel()
            }
        }
    }

    override suspend fun getNote(key: String): Note? = withContext(ioDispatcher) {
        getOrSkip(key)
    }

    override suspend fun getStoredNote(key: String): Note? = withContext(ioDispatcher) {
        getStoredOrSkip(key)
    }

    override suspend fun isStored(key: String): Boolean = withContext(ioDispatcher) {
        try {
            notesBucket.getUnstored(key) != null ||
                searchDatabase.statements()?.isStored(key) ?: (getStoredOrSkip(key) != null)
        } catch (_: RuntimeException) {
            // As from a database that is busy or closing, which must not pass for a deleted note.
            true
        }
    }

    override suspend fun lookUpNote(key: String): Note? = withContext(ioDispatcher) {
        notesBucket.getUnstored(key) ?: try {
            nullIfTooLong { notesBucket.get(key) }
        } catch (exception: BucketObjectMissingException) {
            null
        }
    }

    // The LoadNoteTask fallback: a note the bucket cannot get yet may still sit in the object store.
    private fun scanObjectStore(key: String): Note? {
        // A note without a synced copy is read by its key: a walk over every note fails on one too long to read.
        val statements = searchDatabase.statements()
        if (statements == null || notesBucket.containsKey(key)) return walkObjectStore(key)
        return statements.storedNote(key)?.also { it.setWithoutSyncedCopy(notesBucket) }
    }

    private fun walkObjectStore(key: String): Note? = readAgainWhileRowsChange {
        notesBucket.allObjects().use { cursor ->
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                if (note != null && note.simperiumKey == key) {
                    return@use note
                }
            }
            null
        }
    }

    override suspend fun trashedNoteCount(): Int = withContext(ioDispatcher) {
        Note.allDeleted(notesBucket).count()
    }

    override suspend fun interlinkSuggestions(
        titleFilter: String,
        sort: SortOrder,
        excludeNoteKey: String?,
    ): NoteQueryResult {
        var cursor: Bucket.ObjectCursor<Note>? = null
        return try {
            val result = withContext(ioDispatcher) {
                val query = notesBucket.query()
                query.include(Note.PINNED_INDEX_NAME)
                query.include(Note.TITLE_INDEX_NAME)
                query.where(Note.DELETED_PROPERTY, Query.ComparisonType.NOT_EQUAL_TO, true)
                query.where(Note.TITLE_INDEX_NAME, Query.ComparisonType.LIKE, "%$titleFilter%")
                query.order(Note.PINNED_INDEX_NAME, Query.SortType.DESCENDING)
                applySortOrder(query, sort)
                query.limit(INTERLINK_SUGGESTIONS_LIMIT)
                val queryCursor = execute(query, CancellationSignal(), excludeNoteKey)
                cursor = queryCursor
                // Fill on the IO dispatcher, matching the legacy background filter thread.
                queryCursor.count
                ensureActive()
                NoteQueryResult.Notes(queryCursor, null)
            }
            cursor = null
            result
        } catch (exception: Throwable) {
            closeCursorAfterFailure(cursor, exception)
            throw exception
        }
    }

    override suspend fun referencesTo(key: String): List<NoteReference> {
        if (key.isBlank()) {
            return emptyList()
        }

        val link = SIMPLENOTE_LINK_PREFIX + key
        return cancellingQuery { signal ->
            // No scheme and an open end: letters typed against a bare link join the words at either end of it.
            val phrase = fullTextPhrase(link.substringAfter("://") + "*")
            val query = Note.all(notesBucket)
                .where(Query.FullTextMatch(Note.CONTENT_PROPERTY, phrase))
            // Read like the list's rows, which leaves out a note too long to read.
            execute(query, signal).use { cursor ->
                val references = mutableListOf<NoteReference>()
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val note = cursor.getObject() ?: continue
                    val count = referenceCount(link, note.content)
                    if (count == 0) {
                        continue
                    }
                    references.add(
                        NoteReference(
                            key = note.simperiumKey,
                            title = note.title,
                            date = note.modificationDate,
                            count = count,
                        )
                    )
                }
                references
            }
        }
    }

    override suspend fun hasUnsyncedNotes(): Boolean = withContext(ioDispatcher) {
        // Asked first, as a change can be stored meanwhile.
        notesBucket.hasUnstoredChanges() || notesBucket.allObjects().use { cursor ->
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                if (note.isNew || note.isModified) {
                    return@use true
                }
            }
            // Android 8.1 and older can end the walk at a row too long to read, with notes left unseen.
            cursor.position < cursor.count
        }
    }

    override suspend fun allNotesForExport(): List<Note> = withContext(ioDispatcher) {
        // Asked first, so that a save stored meanwhile is in one of the two.
        val unstored = notesBucket.getAllUnstored().associateByTo(LinkedHashMap()) { it.simperiumKey }

        notesBucket.allObjects().use { cursor ->
            val notes = mutableListOf<Note>()
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                val key = note.simperiumKey
                val newest = unstored.remove(key) ?: note.takeUnless { notesBucket.hasDeleted(key) }
                newest?.let(notes::add)
            }
            check(cursor.position >= cursor.count) { "Not every note could be read" }
            notes + unstored.values
        }
    }

    override suspend fun openNotesForExport(): NotesExportSource? = withContext(ioDispatcher) {
        val statements = searchDatabase.statements() ?: return@withContext null
        val resetCount = notesBucket.resetCount
        // Asked first, so that a save stored meanwhile is in one of the two.
        val unstored = notesBucket.getUnstoredKeys()
        val keys = LinkedHashSet<String>()
        var page = statements.keys(after = null, EXPORT_KEYS_PAGE)

        while (page.isNotEmpty()) {
            keys.addAll(page)
            page = statements.keys(after = page.last(), EXPORT_KEYS_PAGE)
        }

        keys.addAll(unstored)

        object : NotesExportSource {
            override val keys: Collection<String> = keys

            override suspend fun note(key: String): Note? = withContext(ioDispatcher) {
                val note = notesBucket.getUnstored(key) ?: readForExport(statements, key)
                check(notesBucket.resetCount == resetCount) { "Logged out during the export" }
                note
            }
        }
    }

    // Not getStoredOrSkip: a note that can't be read fails the export instead of being left out of it.
    private fun readForExport(statements: SearchStatements<Note>, key: String): Note? {
        val synced = nullIfTooLong {
            try {
                notesBucket.get(key)
            } catch (_: BucketObjectMissingException) {
                null
            }
        }
        // The bucket gives neither a note without a synced copy nor one too long to read, whose synced copy is taken
        // for missing: the export of the unsynced notes then has it either way.
        val note = synced ?: (nullIfTooLong { statements.storedNote(key) } ?: statements.longNote(key))
            ?.also { it.setWithoutSyncedCopy(notesBucket) }
        return note?.takeUnless { notesBucket.hasDeleted(key) }
    }

    override fun hasUnfinishedWrites(): Boolean = unfinishedWrites.get() > 0

    // A write counts from its call until its caller goes on, so also before it gets to the thread it saves on.
    private inline fun <T> counted(write: () -> T): T {
        unfinishedWrites.incrementAndGet()
        return try {
            write()
        } finally {
            unfinishedWrites.decrementAndGet()
        }
    }

    private suspend fun <T> write(block: suspend CoroutineScope.() -> T): T =
        counted { withContext(ioDispatcher, block) }

    override suspend fun createNote(content: String, key: String?): Note = write {
        val note = if (key == null) notesBucket.newObject() else notesBucket.newObject(key)
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.content = content
        if (key != null) {
            // The welcome-note path primes the lazy title before the first save.
            note.title
        }
        note.save()
        note
    }

    override suspend fun saveNote(note: Note) = write {
        note.save()
    }

    // The import surface delegates to the legacy factories unchanged, and runs synchronously on
    // the caller's thread the way the whole import path always did.
    override fun noteForImport(content: String): Note = Note.fromContent(notesBucket, content)

    @Throws(JSONException::class, ParseException::class)
    override fun noteForImport(exportedJson: JSONObject): Note = Note.fromExportedJson(notesBucket, exportedJson)

    override fun saveImportedNote(note: Note) = note.save()

    override fun failedToStore(notes: List<Note>): Boolean {
        val resetCount = notesBucket.resetCount
        val tried = CountDownLatch(1)
        notesBucket.whenAllStored { tried.countDown() }

        while (!tried.await(1, TimeUnit.SECONDS)) {
            // A logout drops the action.
            if (notesBucket.resetCount != resetCount) return false
        }

        val unsaved = notesBucket.unsavedKeys.value
        return notes.any { it.simperiumKey in unsaved }
    }

    override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = write {
        keys.mapNotNull { key ->
            changeNewest(key) { note ->
                (note.isDeleted != trashed).also {
                    if (it) {
                        note.isDeleted = trashed
                        note.modificationDate = Calendar.getInstance()
                    }
                }
            }
        }
    }

    override suspend fun emptyTrash() = withContext(ioDispatcher) {
        // The read can take a while when other writes fail it, and a note trashed meanwhile wasn't in the trash that
        // is being emptied. A later date than now is from a device whose clock runs ahead.
        val startedAt = Calendar.getInstance()
        val isTrashedSinceStart = { note: Note ->
            // A note without a date reads as modified now.
            note.getProperty(Note.MODIFICATION_DATE_PROPERTY) != null &&
                note.modificationDate in startedAt..Calendar.getInstance()
        }

        notesBucket.changeNotes(
            Note.allDeleted(notesBucket),
            includeUnstored = false,
            isWanted = { it.isDeleted && !isTrashedSinceStart(it) },
            // It was in the trash, whatever gave it a new date since.
            isStillWanted = { it.isDeleted },
            change = { it.delete() },
        )
        Unit
    }

    override suspend fun setPinned(keys: List<String>, pinned: Boolean) = write {
        keys.mapNotNull { key ->
            changeNewest(key) { note ->
                (note.isPinned != pinned).also {
                    if (it) {
                        note.isPinned = pinned
                        note.modificationDate = Calendar.getInstance()
                    }
                }
            }
        }
    }

    override suspend fun permanentlyDelete(key: String) {
        withContext(ioDispatcher) {
            // Only from the trash: another device can have restored the note since "Delete" was offered. A key absent
            // from the bucket and the object store is already the sought outcome.
            getOrSkip(key)?.takeIf { it.isDeleted }?.delete()
        }
    }

    // One at a time and in order, so that each call compares with what the one before it saved.
    override suspend fun setPreviewEnabled(key: String, enabled: Boolean) = counted {
        previewWrites.withLock {
            withContext(ioDispatcher) {
                getOrSkip(key)?.also { note ->
                    // Only a Markdown note has a Preview page to remember.
                    if (note.isPreviewEnabled != enabled && (!enabled || note.isMarkdownEnabled)) {
                        note.isPreviewEnabled = enabled
                        note.save()
                    }
                }
            }
        }
    }

    override suspend fun setPublished(key: String, published: Boolean) = write {
        changeNewest(key) { note ->
            note.isPublished = published
            true
        }
    }

    override suspend fun getRevisions(key: String, max: Int): RevisionsResult = withContext(ioDispatcher) {
        // The stored copy has the version the server last accepted, which the request needs.
        val note = getStoredOrSkip(key) ?: return@withContext RevisionsResult.Failure
        suspendCancellableCoroutine<RevisionsResult> { continuation ->
            notesBucket.getRevisions(note, max, object : Bucket.RevisionsRequestCallbacks<Note> {
                override fun onComplete(revisionsMap: MutableMap<Int, Note>) {
                    if (continuation.isActive) {
                        continuation.resume(RevisionsResult.Success(revisionsMap.values.toList()))
                    }
                }

                override fun onRevision(key: String, version: Int, payload: JSONObject) = Unit

                override fun onError(exception: Throwable) {
                    if (continuation.isActive) {
                        continuation.resume(RevisionsResult.Failure)
                    }
                }
            })
        }
    }

    override fun noteChanges(): Flow<NoteChange> = callbackFlow {
        val networkListener = Bucket.OnNetworkChangeListener<Note> { _, type, key ->
            trySend(NoteChange.NetworkChanged(type, key))
        }
        val saveListener = Bucket.OnSaveObjectListener<Note> { _, note ->
            if (!note.isSaveWithNothingToSync) {
                trySend(NoteChange.Saved(note.simperiumKey))
            }
        }
        val deleteListener = Bucket.OnDeleteObjectListener<Note> { _, note ->
            trySend(NoteChange.Deleted(note.simperiumKey))
        }
        notesBucket.addOnNetworkChangeListener(networkListener)
        notesBucket.addOnSaveObjectListener(saveListener)
        notesBucket.addOnDeleteObjectListener(deleteListener)
        awaitClose {
            notesBucket.removeOnNetworkChangeListener(networkListener)
            notesBucket.removeOnSaveObjectListener(saveListener)
            notesBucket.removeOnDeleteObjectListener(deleteListener)
        }
        // Keyed events must not be dropped under backpressure: legacy consumers act per
        // callback, so the stream buffers losslessly instead of conflating.
    }.buffer(Channel.UNLIMITED).flowOn(ioDispatcher)

    // The newest save, stored or not: a flag written to an older copy would bring the older text back.
    private fun getOrSkip(key: String): Note? = notesBucket.getUnstored(key) ?: getStoredOrSkip(key)

    /**
     * Saves the newest copy of [key] after [change], unless that returns false. The save writes the whole note, so it
     * starts over if this note was saved since it was read, or its synced copy changed while it was read. It doesn't
     * see a change from another device that is only half stored, or one that comes after that.
     */
    private fun changeNewest(key: String, change: (Note) -> Boolean): Note? {
        while (true) {
            val saves = NoteSaves.watch(key)
            try {
                // A stored note has the version that was read before its row. A waiting save can have an older one.
                val before = if (notesBucket.getUnstored(key) != null) syncedVersion(key) else null
                val note = getOrSkip(key)
                if (note == null || !change(note)) return note
                // A change from another device is stored without a save.
                if (syncedVersion(key) != (before ?: note.syncedVersion)) continue
                synchronized(NoteSaves) {
                    if (!saves.isSaved) {
                        note.save()
                        return note
                    }
                }
            } finally {
                NoteSaves.end(saves)
            }
        }
    }

    private fun syncedVersion(key: String): Int = try {
        nullIfTooLong { notesBucket.getGhost(key)?.version } ?: 0
    } catch (_: GhostMissingException) {
        0
    }

    // Writes get the same missing-ghost fallback as reads: the legacy callers mutated held
    // instances, which worked without a ghost entry, so a note the editor can open must also
    // accept its pin/trash/preview/delete writes.
    private fun getStoredOrSkip(key: String): Note? = nullIfTooLong {
        notesBucket.getStored(key, ::scanObjectStore)
    }

    private fun applySortOrder(query: Query<Note>, sort: SortOrder) {
        when (sort) {
            SortOrder.MODIFIED_DESC -> query.order(Note.MODIFIED_INDEX_NAME, Query.SortType.DESCENDING)
            SortOrder.MODIFIED_ASC -> query.order(Note.MODIFIED_INDEX_NAME, Query.SortType.ASCENDING)
            SortOrder.CREATED_DESC -> query.order(Note.CREATED_INDEX_NAME, Query.SortType.DESCENDING)
            SortOrder.CREATED_ASC -> query.order(Note.CREATED_INDEX_NAME, Query.SortType.ASCENDING)
            SortOrder.CONTENT_ASC -> query.order(Note.CONTENT_PROPERTY, Query.SortType.ASCENDING)
            SortOrder.CONTENT_DESC -> query.order(Note.CONTENT_PROPERTY, Query.SortType.DESCENDING)
        }
    }

    private fun closeCursorAfterFailure(cursor: Bucket.ObjectCursor<Note>?, failure: Throwable) {
        try {
            cursor?.close()
        } catch (closeFailure: Throwable) {
            if (closeFailure !== failure) {
                failure.addSuppressed(closeFailure)
            }
        }
    }

    private fun fullTextPhrase(text: String): String = "\"${text.replace("\"", "\"\"")}\""

    private fun referenceCount(link: String, content: String): Int {
        var count = 0
        var index = content.indexOf(link)
        while (index >= 0) {
            count++
            index = content.indexOf(link, index + link.length)
        }
        return count
    }

    companion object {
        internal const val INTERLINK_SUGGESTIONS_LIMIT = 50
    }
}

private const val KEY_COLUMN = "object_key"
private const val EXPORT_KEYS_PAGE = 1_000

/** Rows without the notes' data, which is read for the one note asked for. */
private class NoteRows(
    cursor: Cursor,
    private val bucket: Bucket<Note>,
    private val statements: SearchStatements<Note>,
) : CursorWrapper(cursor), Bucket.ObjectCursor<Note> {
    private val keyColumn = cursor.getColumnIndexOrThrow(KEY_COLUMN)

    override fun getSimperiumKey(): String = getString(keyColumn)

    override fun getObject(): Note? = nullIfTooLong {
        try {
            bucket.get(simperiumKey)
        } catch (_: BucketObjectMissingException) {
            // A query also finds a note that has no synced copy, which the bucket doesn't give.
            statements.storedNote(simperiumKey)
        }
    }
}

private class ExcludingKeyCursor(
    private val delegate: Bucket.ObjectCursor<Note>,
    excludeKey: String,
) : CursorWrapper(delegate), Bucket.ObjectCursor<Note> {
    private val visiblePositions: IntArray
    private var currentPosition = -1

    init {
        val kept = ArrayList<Int>(delegate.count)
        for (i in 0 until delegate.count) {
            if (delegate.moveToPosition(i) && delegate.simperiumKey != excludeKey) {
                kept.add(i)
            }
        }
        visiblePositions = kept.toIntArray()
        delegate.moveToPosition(-1)
    }

    override fun getCount(): Int = visiblePositions.size

    override fun getPosition(): Int = currentPosition

    override fun moveToPosition(position: Int): Boolean {
        val count = visiblePositions.size
        if (position >= count) {
            currentPosition = count
            return false
        }
        if (position < 0) {
            currentPosition = -1
            return false
        }
        currentPosition = position
        return delegate.moveToPosition(visiblePositions[position])
    }

    override fun move(offset: Int): Boolean = moveToPosition(currentPosition + offset)

    override fun moveToFirst(): Boolean = moveToPosition(0)

    override fun moveToLast(): Boolean = moveToPosition(visiblePositions.size - 1)

    override fun moveToNext(): Boolean = moveToPosition(currentPosition + 1)

    override fun moveToPrevious(): Boolean = moveToPosition(currentPosition - 1)

    override fun isFirst(): Boolean = currentPosition == 0 && visiblePositions.isNotEmpty()

    override fun isLast(): Boolean = currentPosition == visiblePositions.size - 1 && visiblePositions.isNotEmpty()

    override fun isBeforeFirst(): Boolean = visiblePositions.isEmpty() || currentPosition == -1

    override fun isAfterLast(): Boolean = visiblePositions.isEmpty() || currentPosition == visiblePositions.size

    override fun getSimperiumKey(): String = delegate.simperiumKey

    override fun getObject(): Note? = delegate.getObject()
}
