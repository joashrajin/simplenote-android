package com.automattic.simplenote.repositories

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.Log
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.models.anyNote
import com.automattic.simplenote.models.changeNotes
import com.automattic.simplenote.models.readAgainWhileRowsChange
import com.automattic.simplenote.models.resetCount
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.database
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

class SimperiumTagsRepository internal constructor(
    private val tagsBucket: Bucket<Tag>,
    private val notesBucket: Bucket<Note>,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val collaboratorsRepository: CollaboratorsRepository,
    private val changeDebounceMs: Long = DEFAULT_CHANGE_DEBOUNCE_MS,
) : TagsRepository {
    @Inject
    constructor(
        tagsBucket: Bucket<Tag>,
        notesBucket: Bucket<Note>,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        collaboratorsRepository: CollaboratorsRepository,
    ) : this(
        tagsBucket = tagsBucket,
        notesBucket = notesBucket,
        ioDispatcher = ioDispatcher,
        collaboratorsRepository = collaboratorsRepository,
        changeDebounceMs = DEFAULT_CHANGE_DEBOUNCE_MS,
    )

    internal constructor(
        tagsBucket: Bucket<Tag>,
        notesBucket: Bucket<Note>,
        ioDispatcher: CoroutineDispatcher,
        changeDebounceMs: Long = DEFAULT_CHANGE_DEBOUNCE_MS,
    ) : this(
        tagsBucket = tagsBucket,
        notesBucket = notesBucket,
        ioDispatcher = ioDispatcher,
        collaboratorsRepository = SimperiumCollaboratorsRepository(notesBucket, ioDispatcher),
        changeDebounceMs = changeDebounceMs,
    )

    /** A rename or delete of the tag [key], which gives its notes the tag [newKey] if there is one. */
    private class TagChange(val key: String, val newKey: String?)

    private val tagChanges = MutableStateFlow(emptyList<TagChange>())

    // The hash of the name each renamed or merged tag now goes by, by its old key. No hash is also a key.
    private val renames = ConcurrentHashMap<String, String>()

    // One change at a time: a tag can be renamed again or deleted while notes are still being given it.
    private val tagChangeMutex = Mutex()

    init {
        tagsBucket.addOnDeleteObjectListener { _, tag ->
            tagChanges.update { changes -> changes.filter { it.key != tag.simperiumKey } }
        }
        // A tag made again under an old name is a tag of its own.
        tagsBucket.addOnSaveObjectListener { _, tag -> renames.remove(tag.simperiumKey) }
        tagsBucket.addOnNetworkChangeListener { _, type, key ->
            // Logging out. A delete that isn't stored yet won't be reported.
            if (type == Bucket.ChangeType.RESET) {
                tagChanges.value = emptyList()
                renames.clear()
            } else if (type == Bucket.ChangeType.INSERT) {
                key?.let(renames::remove)
            }
        }
    }
    override fun saveTag(tagName: String): Boolean {
        return try {
            TagUtils.createTagIfMissing(tagsBucket, tagName)
            true
        } catch (bucketObjectNameInvalid: BucketObjectNameInvalid) {
            false
        }
    }

    override suspend fun saveTagAsync(tagName: String): Boolean = withContext(ioDispatcher) {
        try {
            saveTag(tagName)
        } catch (exception: SQLiteException) {
            // Storing a new tag writes at once, which fails when the storage is full. An import leaves that to fail
            // as a whole, through saveTag: false would have it drop the tag as an invalid one.
            Log.e(Simplenote.TAG, "Unable to save tag", exception)
            false
        }
    }

    override fun isTagValid(tagName: String): Boolean {
        return TagUtils.hashTagValid(tagName)
    }

    override suspend fun isTagMissing(tagName: String): Boolean = withContext(ioDispatcher) {
        TagUtils.isTagMissing(tagsBucket, tagName)
    }

    override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean = withContext(ioDispatcher) {
        val isRenamingToLexical = TagUtils.hashTag(tagName) == TagUtils.hashTag(oldTagName)
        !isRenamingToLexical && !TagUtils.isTagMissing(tagsBucket, tagName)
    }

    override suspend fun getCanonicalTagName(tagName: String): String = withContext(ioDispatcher) {
        TagUtils.getCanonicalFromLexical(tagsBucket, tagName) ?: tagName
    }

    override fun renamedTo(key: String): String? = renames[key]

    /** Returns a function that undoes what this recorded, as far as nothing has changed it since. */
    private fun recordRename(key: String, newHash: String): () -> Unit {
        // Tags renamed into this one before go on with it.
        val redirected = renames.entries.filter { it.value == key }.map { it.key }
        redirected.forEach { renames[it] = newHash }
        renames[key] = newHash
        // A tag of the new name exists, so its key leads nowhere. This also drops a change of case alone.
        val dropped = renames.remove(newHash)
        val resetCount = notesBucket.resetCount

        return {
            // After a logout the record is another account's.
            if (notesBucket.resetCount == resetCount) {
                redirected.forEach { renames.replace(it, newHash, key) }
                renames.remove(key, newHash)
                // Not once the new tag is there, which it is after its creation or if it arrived meanwhile.
                if (dropped != null && tagsBucket.isMissing(newHash)) {
                    renames[newHash] = dropped
                }
            }
        }
    }

    private fun Bucket<Tag>.isMissing(key: String) = try {
        getObject(key)
        false
    } catch (_: BucketObjectMissingException) {
        true
    }

    override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean {
        var isRenamed = false
        changeTagOnNotes(TagChange(oldTag.simperiumKey, TagUtils.hashTag(tagName))) {
            var undoRecord: () -> Unit = {}
            try {
                val index = (if (oldTag.hasIndex()) oldTag.index else null) ?: tagsBucket.count()
                // Before the old tag is deleted, which is when the screens start to look for it.
                undoRecord = recordRename(oldTag.simperiumKey, TagUtils.hashTag(tagName))
                val isOldTagDeleted = oldTag.renameTo(oldTag.name, tagName, index, notesBucket)
                isRenamed = true
                isOldTagDeleted
            } catch (e: BucketObjectNameInvalid) {
                Log.e(Simplenote.TAG, "Unable to rename tag", e)
                false
            } catch (e: SQLiteException) {
                Log.e(Simplenote.TAG, "Unable to rename tag", e)
                // The old tag is still there, and leads nowhere else.
                undoRecord()
                isRenamed = false
                false
            }
        }
        return isRenamed
    }

    override suspend fun deleteTag(tag: Tag) = changeTagOnNotes(TagChange(tag.simperiumKey, newKey = null)) {
        val isFinished = notesBucket.changeNotes(
            tag.findNotes(notesBucket, tag.name),
            includeUnstored = true,
            isWanted = { it.hasTagLike(tag) },
            change = { it.removeTag(tag.name) },
        )

        if (isFinished) {
            tag.delete()
        }

        isFinished
    }

    override suspend fun isTagOnNotes(tag: Tag): Boolean = withContext(ioDispatcher) {
        notesBucket.anyNote(tag.findNotes(notesBucket, tag.name)) { it.hasTagLike(tag) }
    }

    private fun Note.hasTagLike(tag: Tag) = TagUtils.findTagsMatch(tags, tag.name).isNotEmpty()

    /** Calls [change], which returns whether it deleted the tag. If so, the change ends when the bucket reports it. */
    private suspend fun changeTagOnNotes(tagChange: TagChange, change: () -> Boolean) {
        val resetCount = notesBucket.resetCount
        var isTagDeleted = false
        tagChanges.update { it + tagChange }
        try {
            // The screen that asked for it can close meanwhile, and some notes must not be left with the old tag.
            withContext(NonCancellable + ioDispatcher) {
                tagChangeMutex.withLock {
                    // After a logout the tag would be changed in the next account.
                    isTagDeleted = notesBucket.resetCount == resetCount && change()
                }
            }
        } finally {
            if (!isTagDeleted) {
                tagChanges.update { it - tagChange }
            }
        }
    }

    override fun tagsBeingChanged(): Flow<Set<String>> = tagChanges.map { changes ->
        changes.flatMapTo(HashSet()) { listOfNotNull(it.key, it.newKey) }
    }

    override suspend fun tagsChanged(): Flow<Boolean> = callbackFlow {
        val callbackOnSaveObject = Bucket.OnSaveObjectListener<Tag> { _, _ -> trySend(true).isSuccess }
        val callbackOnDeleteObject = Bucket.OnDeleteObjectListener<Tag> { _, _ -> trySend(true).isSuccess }
        val callbackOnNetworkChange = Bucket.OnNetworkChangeListener<Tag> { _, _, _ -> trySend(true).isSuccess }

        tagsBucket.addOnSaveObjectListener(callbackOnSaveObject)
        tagsBucket.addOnDeleteObjectListener(callbackOnDeleteObject)
        tagsBucket.addOnNetworkChangeListener(callbackOnNetworkChange)
        AppLog.add(AppLog.Type.SYNC, "Added tag bucket listener (TagsActivity)")

        awaitClose {
            tagsBucket.removeOnSaveObjectListener(callbackOnSaveObject)
            tagsBucket.removeOnDeleteObjectListener(callbackOnDeleteObject)
            tagsBucket.removeOnNetworkChangeListener(callbackOnNetworkChange)
            AppLog.add(AppLog.Type.SYNC, "Removed tag bucket listener (TagsActivity)")
        }
    }.conflate().coalesce(changeDebounceMs).conflate().flowOn(ioDispatcher)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = callbackFlow {
        val callbackOnSaveObject = Bucket.OnSaveObjectListener<Tag> { _, _ -> trySend(Unit).isSuccess }
        val callbackOnDeleteObject = Bucket.OnDeleteObjectListener<Tag> { _, _ -> trySend(Unit).isSuccess }
        val callbackOnNetworkChange = Bucket.OnNetworkChangeListener<Tag> { _, _, _ -> trySend(Unit).isSuccess }

        tagsBucket.addOnSaveObjectListener(callbackOnSaveObject)
        tagsBucket.addOnDeleteObjectListener(callbackOnDeleteObject)
        tagsBucket.addOnNetworkChangeListener(callbackOnNetworkChange)
        AppLog.add(AppLog.Type.SYNC, "Added tag bucket listeners (NotesActivity)")
        trySend(Unit)

        awaitClose {
            tagsBucket.removeOnSaveObjectListener(callbackOnSaveObject)
            tagsBucket.removeOnDeleteObjectListener(callbackOnDeleteObject)
            tagsBucket.removeOnNetworkChangeListener(callbackOnNetworkChange)
            AppLog.add(AppLog.Type.SYNC, "Removed tag bucket listeners (NotesActivity)")
        }
    }.conflate().coalesce(changeDebounceMs, emitFirstImmediately = true).conflate().mapLatest {
        withContext(ioDispatcher) {
            val query = if (sortAlphabetically) {
                Tag.allSortedAlphabetically(tagsBucket)
            } else {
                Tag.allWithName(tagsBucket)
            }
            query.execute().use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.`object`)
                    }
                }
            }
        }
    }.distinctUntilChangedBy { tags ->
        tags.map { tag -> tag.simperiumKey to tag.name }
    }

    override suspend fun allTags(): List<TagItem> = withContext(ioDispatcher) {
        val tagQuery = Tag.all(tagsBucket).reorder().orderByKey()
        tagQuery.execute().use { cursor -> cursorToTagItems(cursor) }
    }

    override suspend fun searchTags(query: String): List<TagItem> = withContext(ioDispatcher) {
        val tags = Tag.all(tagsBucket)
                .where(Tag.NAME_PROPERTY, Query.ComparisonType.LIKE, "%$query%")
                .orderByKey()
                .reorder()
        tags.execute().use { cursor -> cursorToTagItems(cursor) }
    }

    override suspend fun suggestTags(query: String): List<String> = withContext(ioDispatcher) {
        val tags = tagsBucket.query().include(Tag.NAME_PROPERTY)

        if (!query.endsWith(SearchQueryBuilder.TAG_PREFIX)) {
            tags.where(Tag.NAME_PROPERTY, Query.ComparisonType.LIKE, "%$query%")
        }

        var database: SQLiteDatabase? = null
        val names = tags.execute().use { cursor ->
            database = cursor.database()
            val nameColumnIndex = cursor.getColumnIndex(Tag.NAME_PROPERTY)
            buildList {
                while (cursor.moveToNext()) {
                    ensureActive()
                    val indexedName = if (nameColumnIndex >= 0) cursor.getString(nameColumnIndex) else null
                    val name = when {
                        indexedName != null -> indexedName
                        nameColumnIndex >= 0 -> cursor.simperiumKey ?: cursor.`object`.name
                        else -> cursor.`object`.name
                    }
                    add(name)
                }
            }
        }

        if (names.isEmpty()) {
            return@withContext emptyList()
        }

        val noteCounts = countNotesByTag(names.toSet(), includeTrashed = false, database = database)
        names.sortedByDescending { name -> noteCounts[name] ?: 0 }
    }

    private suspend fun cursorToTagItems(cursor: Bucket.ObjectCursor<Tag>): List<TagItem> {
        val count = cursor.count
        if (count == 0) {
            return emptyList()
        }

        val database = cursor.database()
        val tags = ArrayList<Tag>(count)
        repeat(count) {
            if (cursor.moveToNext()) {
                val tag = cursor.`object`
                if (!collaboratorsRepository.isValidCollaborator(tag.name)) {
                    tags.add(tag)
                }
            }
        }
        if (tags.isEmpty()) {
            return emptyList()
        }

        val targetTagNames = HashSet<String>(tags.size)
        for (tag in tags) {
            targetTagNames.add(tag.name)
        }
        val noteCounts = countNotesByTag(targetTagNames, includeTrashed = true, database = database)
        return tags.map { tag -> TagItem(tag, noteCounts[tag.name] ?: 0) }
    }

    // Cancelling stops the statement inside the database, so that the next search doesn't wait for this one.
    private suspend fun <T> cancellingQuery(block: (CancellationSignal) -> T): T = coroutineScope {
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

    // The walk reads again from the start, with new counts, if notes are deleted meanwhile.
    private suspend fun countNotesByTag(
        targetTagNames: Set<String>,
        includeTrashed: Boolean,
        database: SQLiteDatabase? = null,
    ): Map<String, Int> {
        if (database != null) {
            return countFromIndexCancellable(database, targetTagNames, includeTrashed)
        }
        val context = currentCoroutineContext()
        var notesDatabase: SQLiteDatabase? = null
        val fallbackCounts = readAgainWhileRowsChange {
            context.ensureActive()
            val counts = HashMap<String, Int>(targetTagNames.size)
            notesBucket.query().execute().use { notesCursor ->
                val db = notesCursor.database()
                if (db != null) {
                    notesDatabase = db
                } else {
                    countFromNotes(notesCursor, targetTagNames, includeTrashed, counts, context)
                }
            }
            counts
        }
        return notesDatabase?.let { countFromIndexCancellable(it, targetTagNames, includeTrashed) } ?: fallbackCounts
    }

    private suspend fun countFromIndexCancellable(
        database: SQLiteDatabase,
        targetTagNames: Set<String>,
        includeTrashed: Boolean,
    ): Map<String, Int> = cancellingQuery { signal ->
        readAgainWhileRowsChange {
            signal.throwIfCanceled()
            val counts = HashMap<String, Int>(targetTagNames.size)
            countFromIndex(database, targetTagNames, includeTrashed, counts, signal)
            counts
        }
    }

    // Every note's tags are in the index under the property's name, so no note has to be read and built.
    private fun countFromIndex(
        database: SQLiteDatabase,
        targetTagNames: Set<String>,
        includeTrashed: Boolean,
        counts: HashMap<String, Int>,
        signal: CancellationSignal,
    ) {
        if (targetTagNames.isEmpty()) {
            return
        }
        // A note with no row for the property was never trashed.
        val notTrashed = if (includeTrashed) "" else
            "AND key NOT IN (SELECT key FROM indexes WHERE bucket = ? AND name = ? AND value = 1) "
        val notTrashedArgs = if (includeTrashed) emptyArray() else arrayOf(Note.BUCKET_NAME, Note.DELETED_PROPERTY)
        for (chunk in targetTagNames.chunked(TAG_COUNT_CHUNK_SIZE)) {
            signal.throwIfCanceled()
            val placeholders = chunk.joinToString(", ") { "?" }
            val args = Array(3 + chunk.size + notTrashedArgs.size) { index ->
                when {
                    index == 0 -> Note.BUCKET_NAME
                    index == 1 -> Note.TAGS_PROPERTY
                    index < 2 + chunk.size -> chunk[index - 2]
                    index == 2 + chunk.size -> Note.BUCKET_NAME
                    else -> notTrashedArgs[index - 3 - chunk.size]
                }
            }
            database.rawQuery(
                // The reindex can write a note's rows again just after the note was deleted for good.
                // An imported tag can be indexed as a number, which is never equal to the text of a name.
                "SELECT CAST(value AS TEXT) AS tag, COUNT(DISTINCT key) FROM indexes WHERE bucket = ? AND name = ? " +
                    "AND CAST(value AS TEXT) IN ($placeholders) " +
                    "AND key IN (SELECT key FROM objects WHERE bucket = ?) ${notTrashed}GROUP BY tag",
                args,
                signal,
            ).use { rows ->
                while (rows.moveToNext()) {
                    signal.throwIfCanceled()
                    val tagName = rows.getString(0)
                    counts[tagName] = rows.getInt(1)
                }
            }
        }
    }

    private fun countFromNotes(
        notesCursor: Bucket.ObjectCursor<Note>,
        targetTagNames: Set<String>,
        includeTrashed: Boolean,
        counts: HashMap<String, Int>,
        coroutineContext: CoroutineContext,
    ) {
        while (notesCursor.moveToNext()) {
            coroutineContext.ensureActive()
            val note = notesCursor.`object`
            if (!includeTrashed && note.isDeleted) continue
            for (tagName in note.tags.toSet()) {
                if (tagName in targetTagNames) {
                    counts[tagName] = (counts[tagName] ?: 0) + 1
                }
            }
        }
    }

    private fun <T> Flow<T>.coalesce(windowMs: Long, emitFirstImmediately: Boolean = false): Flow<T> {
        if (windowMs <= 0L) return this
        return channelFlow {
            var isFirst = emitFirstImmediately
            val lock = Any()
            var pendingJob: Job? = null
            var hasPending = false
            var latestValue: T? = null

            fun scheduleFlush(value: T) {
                synchronized(lock) {
                    latestValue = value
                    hasPending = true
                    if (pendingJob?.isActive == true) {
                        return
                    }
                    pendingJob = launch {
                        while (true) {
                            delay(windowMs)
                            val toSend = synchronized(lock) {
                                if (!hasPending) {
                                    pendingJob = null
                                    return@launch
                                }
                                hasPending = false
                                @Suppress("UNCHECKED_CAST")
                                latestValue as T
                            }
                            send(toSend)
                            synchronized(lock) {
                                if (!hasPending) {
                                    pendingJob = null
                                    return@launch
                                }
                            }
                        }
                    }
                }
            }

            collect { value ->
                if (isFirst) {
                    isFirst = false
                    send(value)
                } else {
                    scheduleFlush(value)
                }
            }
            val jobToJoin = synchronized(lock) { pendingJob }
            jobToJoin?.join()
        }
    }

    companion object {
        const val DEFAULT_CHANGE_DEBOUNCE_MS = 200L
        // Safely below SQLite's 999 bind parameter limit alongside the fixed bucket/name arguments.
        internal const val TAG_COUNT_CHUNK_SIZE = 500
    }
}
