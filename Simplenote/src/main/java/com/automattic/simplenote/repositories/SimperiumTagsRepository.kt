package com.automattic.simplenote.repositories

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
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

class SimperiumTagsRepository @Inject constructor(
    private val tagsBucket: Bucket<Tag>,
    private val notesBucket: Bucket<Note>,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val collaboratorsRepository: CollaboratorsRepository,
    private val tagNoteCountReader: TagNoteCountReader,
) : TagsRepository {
    internal constructor(
        tagsBucket: Bucket<Tag>,
        notesBucket: Bucket<Note>,
        ioDispatcher: CoroutineDispatcher,
        tagNoteCountReader: TagNoteCountReader = TagNoteCountReader.NONE,
    ) : this(
        tagsBucket = tagsBucket,
        notesBucket = notesBucket,
        ioDispatcher = ioDispatcher,
        collaboratorsRepository = SimperiumCollaboratorsRepository(notesBucket, ioDispatcher),
        tagNoteCountReader = tagNoteCountReader,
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
        saveTag(tagName)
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

    private fun recordRename(key: String, newHash: String) {
        // Tags renamed into this one before go on with it.
        for (entry in renames.entries) {
            if (entry.value == key) {
                entry.setValue(newHash)
            }
        }
        renames[key] = newHash
        // A tag of the new name exists, so its key leads nowhere. This also drops a change of case alone.
        renames.remove(newHash)
    }

    override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean {
        var isRenamed = false
        changeTagOnNotes(TagChange(oldTag.simperiumKey, TagUtils.hashTag(tagName))) {
            try {
                val index = (if (oldTag.hasIndex()) oldTag.index else null) ?: tagsBucket.count()
                // Before the old tag is deleted, which is when the screens start to look for it.
                recordRename(oldTag.simperiumKey, TagUtils.hashTag(tagName))
                val isOldTagDeleted = oldTag.renameTo(oldTag.name, tagName, index, notesBucket)
                isRenamed = true
                isOldTagDeleted
            } catch (e: BucketObjectNameInvalid) {
                Log.e(Simplenote.TAG, "Unable to rename tag", e)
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
    }.conflate().flowOn(ioDispatcher)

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
    }.conflate().mapLatest {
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
        val tags = Tag.all(tagsBucket).reorder().order(Tag.NOTE_COUNT_INDEX_NAME, Query.SortType.DESCENDING)

        if (!query.endsWith(SearchQueryBuilder.TAG_PREFIX)) {
            tags.where(Tag.NAME_PROPERTY, Query.ComparisonType.LIKE, "%$query%")
        }

        tags.execute().use { cursor ->
            val names = mutableListOf<String>()
            while (cursor.moveToNext()) {
                names.add(cursor.getObject().name)
            }
            names
        }
    }

    private fun cursorToTagItems(cursor: Bucket.ObjectCursor<Tag>): List<TagItem> {
        val count = cursor.count
        if (count == 0) {
            return emptyList()
        }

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
        val noteCounts = countNotesByTag(targetTagNames)
        return tags.map { tag -> TagItem(tag, noteCounts[tag.name] ?: 0) }
    }

    // The read retries if concurrent note writes interrupt SQLite or invalidate cursor rows.
    private fun countNotesByTag(targetTagNames: Set<String>): Map<String, Int> = readAgainWhileRowsChange {
        tagNoteCountReader.countNotesByTag(targetTagNames) ?: countNotesByTagFromBucket(targetTagNames)
    }

    private fun countNotesByTagFromBucket(targetTagNames: Set<String>): Map<String, Int> {
        val counts = HashMap<String, Int>(targetTagNames.size)
        notesBucket.query().execute().use { notesCursor ->
            while (notesCursor.moveToNext()) {
                val noteTags = notesCursor.`object`.tags
                if (noteTags.isEmpty()) {
                    continue
                }
                if (noteTags.size == 1) {
                    val tagName = noteTags[0]
                    if (tagName in targetTagNames) {
                        counts[tagName] = (counts[tagName] ?: 0) + 1
                    }
                } else {
                    val seenOnNote = HashSet<String>(noteTags.size)
                    for (tagName in noteTags) {
                        if (tagName in targetTagNames && seenOnNote.add(tagName)) {
                            counts[tagName] = (counts[tagName] ?: 0) + 1
                        }
                    }
                }
            }
        }
        return counts
    }
}
