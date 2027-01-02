package com.automattic.simplenote.models

import android.database.CursorIndexOutOfBoundsException
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.carryEdits
import com.automattic.simplenote.utils.database
import com.automattic.simplenote.utils.withEntryChanges
import com.simperium.client.Bucket
import com.simperium.client.Bucket.ChangeType
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** Writes of the note bucket that Simperium's change thread makes itself, without the pool of Bucket.sync. */
interface ChangeThreadWrites {
    /** Keeps the connection to the server closed for as long as [isPaused]. */
    fun pauseSync(isPaused: Boolean)

    /** Stores [note] before returning. Nothing is sent or reported. */
    fun store(bucket: Bucket<Note>, note: Note)

    /**
     * If a change of [key] was sent and isn't answered yet, queues another one. It sends what the stored copy has and
     * the server's doesn't, once that answer is in.
     */
    fun sendAgainIfUnanswered(bucket: Bucket<Note>, key: String)

    /**
     * The version that a change made here was made from, if the server's answer to it made [version] of [key] and the
     * synced copy of that may not be stored. Null otherwise.
     */
    fun sourceOfOwnChange(bucket: Bucket<Note>, key: String, version: Int): Int?

    /**
     * Whether a deletion from the server has taken the synced copy of [key]. The row is deleted on another thread, so
     * it can still be there.
     */
    fun isDeletedByServer(key: String): Boolean

    /** What the answer to a change that couldn't be applied brings, while its task stores the note of [key]. */
    fun answerBeingStored(bucket: Bucket<Note>, key: String): Ghost?

    /** A download of all notes is over, and every save made so far is stored. */
    fun forgetReplaced(bucket: Bucket<Note>)
}

/**
 * Stores the saves and deletes of each note one at a time and in order. Bucket.sync and Bucket.remove run on a pool
 * of threads, so two writes of one note handed over together can be stored in reverse, and a read straight after a
 * save can still return the copy from before it.
 *
 * [Note.save] and [Note.delete] come here for every note of a bucket [attachTo] was called for. The bucket gets a
 * note's next write once it reports the last one; saves made meanwhile become one. [newest] is the saved copy that
 * isn't stored yet. Thread-safe. The bucket is never called with the lock held.
 *
 * A save that finds no room in the store is kept, and handed over again on the note's next save, by
 * [retryFailedSaves] and by a timer, until it is stored: see [unsavedKeys]. There is no syncing meanwhile.
 *
 * It also merges a change from another device with the note's unsent text by line, as the editor does for an open note,
 * and with its unsent tags and system tags entry by entry. A save that isn't stored yet gets the change too.
 */
class NoteWriteQueue private constructor(
    private val bucket: Bucket<Note>,
    private val changeThreadWrites: ChangeThreadWrites?,
) :
    Bucket.OnSaveObjectListener<Note>,
    Bucket.OnDeleteObjectListener<Note>,
    Bucket.OnBeforeUpdateObjectListener<Note>,
    Bucket.OnNetworkChangeListener<Note>,
    Bucket.OnSyncObjectListener<Note>,
    Bucket.OnLocalQueueChangeListener<Note> {

    /** [handedOver] is the write the bucket hasn't reported yet, a save unless [isDelete]. */
    private class Writes(val handedOver: Note, val isDelete: Boolean) {
        // The newest save, which is handedOver itself when none waits. Null once the bucket's copy is newer, or the
        // note is deleted and not created again.
        var newest: Note? = null
        var waitingDelete: Note? = null

        // The store failed, so the bucket has nothing of this to report any more.
        var isWaitingForRetry = false

        // handedOver is from before a change from another device, which newest has, or follows a save that was. See
        // [onLocalQueueChange].
        var isOvertaken = false

        // newest became null as the bucket's copy looked like handedOver, which may not be what stored it.
        var isTakenForStored = false

        val isDeletePending: Boolean
            get() = isDelete || waitingDelete != null

        /** handedOver, if it was taken for stored and the note has had no save or delete since. */
        val takenForStored: Note?
            get() = handedOver.takeIf { isTakenForStored && newest == null && !isDeletePending }
    }

    /**
     * [before] is the synced copy of [note] from before a change from another device, and [ownSource] what
     * [ChangeThreadWrites.sourceOfOwnChange] said then of the version that the change makes. It is asked that early, as
     * the catching up can be over before the listeners hear that the change is done.
     */
    private class Arriving(val note: Note, val before: Ghost?, val ownSource: Int?)

    private val lock = Any()
    private val writes = HashMap<String, Writes>()
    private val deletedKeys = HashSet<String>()

    private val storedActions = ArrayList<() -> Unit>()

    // Those that ran while a save had failed, to run again once it is stored.
    private val recoveredActions = ArrayList<() -> Unit>()

    private val failedKeys = HashSet<String>()
    private val mutableUnsavedKeys = MutableStateFlow(emptySet<String>())

    /** The keys of the notes whose newest save found no room in the store, and isn't stored yet. */
    internal val unsavedKeys: StateFlow<Set<String>> = mutableUnsavedKeys.asStateFlow()

    private var isFailureAnnounced = false
    private var retryDelayMillis = FIRST_RETRY_DELAY_MILLIS
    private var isRetryScheduled = false
    private var retryCount = 0
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val scheduledRetry = Runnable {
        synchronized(lock) {
            isRetryScheduled = false
            retryDelayMillis = (retryDelayMillis * 2).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
        }
        retryFailedSaves()
    }

    // Deleted before the bucket downloaded its index, which can store a note again without a report.
    private val keysBeforeIndex = HashSet<String>()

    // The key of the new note that each clash has, which the user can have edited or deleted since.
    private val keptClashes = ConcurrentHashMap<UUID, String>()

    // The note that a change from another device is being merged into, on the thread that merges it.
    private val merging = ThreadLocal<Note>()

    // That note until every listener is done with it.
    private val arriving = ThreadLocal<Arriving>()

    /** How often the bucket was emptied, which logging out does. */
    @Volatile
    internal var resetCount = 0
        private set

    /** How many saves with something to sync were made. It never goes down. */
    @Volatile
    internal var savesToSync = 0
        private set

    /** A copy of the newest save of [key] that isn't stored yet, or null if the bucket's copy is the newest. */
    fun newest(key: String): Note? = synchronized(lock) { writes[key]?.newest }?.copy()

    /** Whether a save of [key] isn't stored yet. */
    internal fun isWaiting(key: String): Boolean = synchronized(lock) { writes[key]?.newest != null }

    /** Copies of the saves that aren't stored yet, the newest of each note. */
    internal fun allNewest(): List<Note> =
        synchronized(lock) { writes.values.mapNotNull { it.newest } }.map { it.copy() }

    /** The keys of the notes [allNewest] gives. */
    internal fun newestKeys(): List<String> =
        synchronized(lock) { writes.filterValues { it.newest != null }.keys.toList() }

    /** Whether a change to a note isn't stored yet, so that the bucket can't tell it has to be synced. */
    internal fun hasUnstoredChanges(): Boolean = synchronized(lock) {
        writes.values.any { it.isDeletePending || it.newest?.isSaveWithNothingToSync == false }
    }

    /**
     * Runs [action] once no save is on its way to the store: now, or on the bucket's thread that stores the last one.
     * It doesn't wait for a save that failed, and runs [action] again once that one is stored. A logout drops it.
     */
    internal fun whenAllStored(action: () -> Unit) {
        synchronized(lock) {
            if (isStoring()) {
                storedActions.add(action)
                return
            }

            if (failedKeys.isNotEmpty()) {
                recoveredActions.add(action)
            }
        }

        action()
    }

    /** A download of all notes is over: what it replaced is forgotten once the saves made from it are stored. */
    internal fun forgetReplacedOnceStored() = whenAllStored {
        // Again once a failed save is stored, and not while one is still to come.
        if (unsavedKeys.value.isEmpty()) changeThreadWrites?.forgetReplaced(bucket)
    }

    /** True once for each time that saves start to fail, for the one screen that says so out loud. */
    internal fun takeFailureAnnouncement(): Boolean = synchronized(lock) {
        (failedKeys.isNotEmpty() && !isFailureAnnounced).also { if (it) isFailureAnnounced = true }
    }

    /**
     * Hands a failed save to the bucket again, or with [isEvery] all of them, as once one is stored. Only for the
     * main thread, where a logout runs too, so that none of them can reach the store after it.
     */
    internal fun retryFailedSaves(isEvery: Boolean = false) {
        val due = synchronized(lock) {
            val waiting = writes.entries.filter { it.value.isWaitingForRetry }
            val (deletes, saves) = waiting.partition { it.value.waitingDelete != null }
            // One save at a time while there is no room, a different one each time.
            val tried = if (isEvery || saves.size < 2) waiting else deletes + saves[retryCount++ % saves.size]

            tried.mapNotNull { entry ->
                val pending = entry.value
                val delete = pending.waitingDelete
                val next = if (delete != null) {
                    Writes(delete, isDelete = true).apply { newest = pending.newest }
                } else {
                    pending.newest?.let { save -> nextSave(save, pending) }
                }
                next?.also { entry.setValue(it) }
            }
        }
        due.forEach { handOver(it.handedOver, it.isDelete) }
    }

    /**
     * [note] found no room in the store. Its newest save is kept and tried again. Returns false if [note] isn't the
     * save that the bucket has.
     */
    internal fun onStoreFailed(note: Note): Boolean {
        synchronized(lock) {
            val key = note.simperiumKey
            val pending = writes[key]

            if (pending == null || pending.handedOver !== note || pending.isDelete) {
                return false
            }

            if (pending.newest == null && pending.waitingDelete == null) {
                // Removed or replaced by another device meanwhile.
                writes.remove(key)
            } else {
                pending.isWaitingForRetry = true
                if (pending.waitingDelete == null) {
                    failedKeys.add(key)
                }
                scheduleRetry()
                publishFailures()
            }
        }

        takeStoredActions().takeIf { it.isNotEmpty() }?.let { actions ->
            // Not on the bucket's thread, which holds off a logout here.
            mainHandler.post { actions.forEach { it() } }
        }
        return true
    }

    // Call with the lock held.
    private fun isStoring() = writes.any { (key, pending) -> pending.newest != null && key !in failedKeys }

    // Call with the lock held.
    private fun scheduleRetry() {
        if (!isRetryScheduled) {
            isRetryScheduled = true
            mainHandler.postDelayed(scheduledRetry, retryDelayMillis)
        }
    }

    // Call with the lock held, after a change to failedKeys.
    private fun publishFailures() {
        mutableUnsavedKeys.value = failedKeys.toSet()
        changeThreadWrites?.pauseSync(failedKeys.isNotEmpty())

        if (failedKeys.isEmpty()) {
            isFailureAnnounced = false
            retryDelayMillis = FIRST_RETRY_DELAY_MILLIS
        }
    }

    // Call with the lock held.
    private fun forgetFailure(key: String) {
        if (failedKeys.remove(key)) {
            publishFailures()
        }
    }

    /** Whether [key] was deleted here and can't have come back. False when that isn't certain. */
    internal fun hasDeleted(key: String): Boolean =
        synchronized(lock) { key in deletedKeys && key !in keysBeforeIndex }

    /** See [ChangeThreadWrites.isDeletedByServer]. */
    internal fun isDeletedByServer(key: String): Boolean = changeThreadWrites?.isDeletedByServer(key) == true

    internal fun save(note: Note) {
        val key = note.simperiumKey

        if (isDeleted(key)) {
            Log.w(TAG, "Dropped a save of a deleted note")
            return
        }

        // The caller can keep changing its note, so the bucket gets a copy of what was saved.
        val saved = note.copyForQueue()
        val isNext = synchronized(lock) {
            if (key in deletedKeys) {
                // Deleted since the check above.
                return
            }

            if (!saved.isSaveWithNothingToSync) {
                savesToSync++
            }

            val pending = writes[key]

            val isIdle = pending == null || pending.isWaitingForRetry && pending.waitingDelete == null

            if (isIdle) {
                writes[key] = nextSave(saved, pending)
            } else {
                pending?.newest = saved
            }

            isIdle
        }

        if (isNext) {
            handOver(saved, isDelete = false)
        }
    }

    internal fun delete(note: Note) {
        val key = note.simperiumKey
        val isNext = synchronized(lock) {
            val pending = writes[key]
            deletedKeys.add(key)
            keysBeforeIndex.remove(key)
            forgetFailure(key)
            val isIdle = pending == null || pending.isWaitingForRetry

            if (isIdle) {
                writes[key] = Writes(note, isDelete = true)
            } else {
                pending?.newest = null
                pending?.waitingDelete = note
            }

            isIdle
        }

        if (isNext) {
            handOver(note, isDelete = true)
        }
    }

    /** A new note can have the key of a deleted one. Its saves wait for the delete. */
    internal fun onCreated(key: String) {
        synchronized(lock) { deletedKeys.remove(key) }
    }

    // The row is still there, so that the person can delete it again, and what is saved to it until then is kept.
    // Nothing deletes it by itself.
    internal fun onDeleteFailed(key: String) {
        synchronized(lock) {
            if (writes[key]?.waitingDelete == null) {
                deletedKeys.remove(key)
            }
        }
    }

    override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = false)

    override fun onDeleteObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = true)

    /**
     * [note] is the stored copy that a change from another device is about to be merged into. The bucket reports a save
     * some time after storing it. If that copy is already the save handed over, the merged one will be newer. The save
     * can still be on its way, as something else can have stored the same: see [carryOver].
     */
    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        val key = note?.simperiumKey ?: return
        note.mergeBase = note.syncedGhost
        note.mergedAgainst = null
        merging.set(note)
        val before = note.syncedGhost
        val ownSource = before?.let { changeThreadWrites?.sourceOfOwnChange(this.bucket, key, it.version + 1) }
        arriving.set(Arriving(note, before, ownSource))
        val handedOver = synchronized(lock) {
            writes[key]?.newest.takeIf { it === writes[key]?.handedOver && key !in failedKeys }
        } ?: return

        // An editor that has put its text in already makes the two look alike, stored or not.
        if (!note.isTextFromEditor && handedOver.hasSameProperties(note)) {
            synchronized(lock) {
                writes[key]?.let {
                    if (it.newest === handedOver) {
                        it.newest = null
                        it.isTakenForStored = true
                    }
                }
            }
        }
    }

    // An open editor has saved its text with the change by now. A save from before the change that still waits to be
    // stored would be stored over it.
    override fun onSyncObject(bucket: Bucket<Note>?, key: String?) {
        val arrived = arriving.get()?.takeIf { it.note.simperiumKey == key } ?: return
        arriving.remove()
        val note = arrived.note
        val before = arrived.before ?: return
        val after = note.syncedGhost?.takeIf { it !== before } ?: return
        // Not always before, which can lack our own change that the server is sending again. The bucket merged nothing
        // if it couldn't apply the change.
        val base = note.mergedAgainst ?: mergeBase(note, before, note.content, after, arrived.ownSource)
        carryOver(note.simperiumKey, base, after)
    }

    // Simperium calls this as it queues a change, such as after it stores a save, with its lock on the changes held. An
    // overtaken save that has just landed is stored over here, before the change queued now is sent. One queued earlier
    // can still be sent from that row: the row is written before the lock is taken, and a retry doesn't take it.
    override fun onLocalQueueChange(bucket: Bucket<Note>?, queuedObjects: Set<String>?) {
        // Also one that replaced a failed save and isn't reported yet, but not one still waiting for its retry.
        val newer = synchronized(lock) {
            queuedObjects.orEmpty().mapNotNull { key ->
                writes[key]?.takeIf { it.isOvertaken && !it.isWaitingForRetry }?.newest
            }
        }
        newer.forEach { changeThreadWrites?.store(this.bucket, it) }
    }

    override fun onNetworkChange(bucket: Bucket<Note>?, type: ChangeType?, key: String?) {
        if (type == ChangeType.MODIFY) {
            mergeIfTheBucketCouldNot(key)
        }

        if (type == ChangeType.MODIFY || type == ChangeType.REMOVE) {
            key?.let { keepApartFromChange(it, isRemoval = type == ChangeType.REMOVE) }
        }

        synchronized(lock) {
            when (type) {
                ChangeType.REMOVE -> writes[key]?.let {
                    it.newest = null
                    it.isTakenForStored = false
                }
                // Another device brought the note back. A delete still on its way removes it again.
                ChangeType.INSERT, ChangeType.MODIFY ->
                    if (writes[key]?.isDeletePending != true) {
                        deletedKeys.remove(key)
                    }
                ChangeType.RESET -> {
                    resetCount++
                    // Logging out: these belong to the account that is gone, and the bucket won't report the ones it
                    // has, which BackgroundWrites discards.
                    writes.clear()
                    storedActions.clear()
                    recoveredActions.clear()
                    failedKeys.clear()
                    publishFailures()
                    if (isRetryScheduled) {
                        isRetryScheduled = false
                        mainHandler.removeCallbacks(scheduledRetry)
                    }
                    deletedKeys.clear()
                    keysBeforeIndex.clear()
                    keptClashes.clear()
                }
                ChangeType.INDEX -> keysBeforeIndex.addAll(deletedKeys)
                else -> Unit
            }
        }
    }

    /**
     * The bucket merged a change from another device into [note] and is about to store [properties]. It merges
     * character by character, which drops one side's word where both changed it and can put words inside other words,
     * so the text is merged again from both sides, unless the editor's went into it: then the editor does that.
     * It also takes a list from one side whole, so the lists are merged again entry by entry.
     */
    internal fun mergeByLine(note: Note, properties: JSONObject) {
        val answer = changeThreadWrites?.answerBeingStored(bucket, note.simperiumKey)
        val taken = note.takeMergeBase()
        // An answer is merged without onBeforeUpdateObject, into a row that still has its synced copy.
        val before = (if (answer == null) taken else note.syncedGhost) ?: return keepRowOfOwnAdd(note, properties)
        val theirs = answer ?: note.syncedGhost ?: return
        val source = changeThreadWrites?.sourceOfOwnChange(bucket, note.simperiumKey, theirs.version)
        val base = mergeBase(note, before, note.content, theirs, source)
        note.mergedAgainst = base
        val areListsEdited = mergeEntries(base, note, properties, theirs)
        val isTrashKept = source != null && theirs.isNextAfter(before) && keepTrashState(note, theirs, properties)
        var isTextEdited = false

        if (!note.isTextFromEditor) {
            // A save that isn't stored yet has the row's text, and what was typed since.
            val waiting = if (answer == null) synchronized(lock) { waitingSave(note.simperiumKey) } else null
            val ours = waiting?.content ?: note.content
            properties.put(Note.CONTENT_PROPERTY, mergedContent(note, base, ours, theirs))
            isTextEdited = ours != base.content
        }

        // The server can have these edits already, in a change it has yet to answer. It then merges that itself, and
        // the answer only updates the synced copy here. So the note has to be sent again.
        if (areListsEdited || isTrashKept || isTextEdited) {
            changeThreadWrites?.sendAgainIfUnanswered(bucket, note.simperiumKey)
        }
    }

    // A new note's first answer found no room, and now arrives again as a note added elsewhere, which the bucket
    // would store over the row. There is no synced copy from before to merge with.
    private fun keepRowOfOwnAdd(note: Note, properties: JSONObject) {
        val key = note.simperiumKey
        val version = note.syncedGhost?.version ?: return
        if (changeThreadWrites?.sourceOfOwnChange(bucket, key, version) == null) return
        val row = bucket.getUnstored(key) ?: nullIfTooLong { if (isStored(key)) bucket.get(key) else null } ?: return
        val kept = row.diffableValue
        kept.keys().forEach { properties.put(it, kept.get(it)) }
        changeThreadWrites.sendAgainIfUnanswered(bucket, key)
    }

    /**
     * What to merge [ours] and the server's copy of [note] against, where [base] is the synced copy from before.
     * Without room for the synced copy of an answer, our own change arrives again as if another device had made it.
     * There is nothing to take from it, as [ours] has it or has changed it since.
     */
    private fun mergeBase(
        note: Note,
        base: Ghost,
        ours: String,
        theirs: Ghost? = note.syncedGhost,
        source: Int? = theirs?.let { changeThreadWrites?.sourceOfOwnChange(bucket, note.simperiumKey, it.version) },
    ): Ghost {
        if (theirs == null || source == null) return base
        // It can have another device's change under it, which the text of [ours] then lost in a clash.
        val text = if (source != base.version && ours == base.content) base else theirs
        // Lists and the trash don't clash, so there [ours] has what was done here. That goes only for a copy that is our
        // change alone on top of [base]: a later one has other changes too, which [ours] never had.
        if (text === theirs || !theirs.isNextAfter(base)) return text
        val properties = JSONObject(base.diffableValue.toString())
        for (name in LIST_PROPERTIES + Note.DELETED_PROPERTY) {
            properties.put(name, theirs.diffableValue.opt(name))
        }
        return Ghost(base.simperiumKey, base.version, properties)
    }

    private fun Ghost.isNextAfter(other: Ghost) = version == other.version + 1

    // For a copy that is our own change alone. Simperium keeps what differs from the copy before, but takes a note that
    // was put back to how it was for one left alone, and would move it to or from the trash again.
    private fun keepTrashState(note: Note, theirs: Ghost, into: JSONObject): Boolean {
        val deleted = theirs.diffableValue.opt(Note.DELETED_PROPERTY)
        // Simperium-iOS sets booleans as integer values (0 or 1).
        val isDeletedThere = deleted == true || deleted is Number && deleted.toInt() != 0
        if (note.isDeleted == isDeletedThere) return false
        into.put(Note.DELETED_PROPERTY, note.isDeleted)
        return true
    }

    // A note the bucket can't merge is left as it was, and would be sent over the other device's text.
    private fun mergeIfTheBucketCouldNot(key: String?) {
        val note = merging.get()?.takeIf { it.simperiumKey == key } ?: return
        merging.remove()
        val taken = note.takeMergeBase()?.takeUnless { note.isTextFromEditor } ?: return
        if (synchronized(lock) { isLeftToCarryOver(note) }) return
        val unstored = newest(note.simperiumKey)
        val local = unstored ?: note
        val ownSource = arriving.get()?.takeIf { it.note === note }?.ownSource
        val base = mergeBase(note, taken, local.content, source = ownSource)
        local.content = mergedContent(note, base, local.content)
        mergeEntries(base, local, local.diffableValue, note.syncedGhost)

        if (unstored != null || changeThreadWrites == null) {
            local.save()
            // An earlier save can still be on its way to the row without what was merged in.
            synchronized(lock) { writes[note.simperiumKey]?.isOvertaken = true }
        } else {
            // A save's write on the pool could land after the next change of this batch, and undo it.
            changeThreadWrites.store(bucket, local)
            changeThreadWrites.sendAgainIfUnanswered(bucket, local.simperiumKey)
        }
    }

    // Call with the lock held. Whether [carryOver] will put the change that [note] now has into the newest save, which
    // it does only for one made without it. A save that had failed by now is for [keepApartFromChange].
    private fun isLeftToCarryOver(note: Note): Boolean {
        val after = note.syncedGhost ?: return false
        val pending = writes[note.simperiumKey]?.takeIf { note.simperiumKey !in failedKeys } ?: return false
        return pending.handedOver.isOlderThan(after) && pending.newest?.isOlderThan(after) == true
    }

    // Call with the lock held. The newest save, unless it found no room.
    private fun waitingSave(key: String): Note? = writes[key]?.newest.takeIf { key !in failedKeys }

    // Has the newest save of the note take the change from [before] to [after], if it was made without it. A save the
    // bucket has from before the change is overtaken either way, also one that was taken for stored. A save that fails
    // as the change arrives takes it too, and is tried again with it.
    private fun carryOver(key: String, before: Ghost, after: Ghost) {
        while (true) {
            val (pending, save) = synchronized(lock) {
                val pending = writes[key]?.takeIf { it.handedOver.isOlderThan(after) } ?: return
                pending to (pending.newest ?: pending.takenForStored ?: return)
            }
            // Without room for the synced copy, it was put back, and the server sends the change again.
            if (!isSyncedCopy(key, after)) return
            // Not with the lock held, as a clash makes a new note.
            val carried = if (save.isOlderThan(after)) withChange(save, before, after) else save

            val isTaken = synchronized(lock) {
                // Saved, deleted or reported meanwhile otherwise.
                val isUnchanged = writes[key] === pending && (pending.newest ?: pending.takenForStored) === save

                if (isUnchanged) {
                    pending.newest = carried
                    pending.isOvertaken = true
                    if (carried !== save && !carried.isSaveWithNothingToSync) savesToSync++
                }

                isUnchanged
            }

            if (isTaken) {
                // At once too, so that the row isn't behind the synced copy until then.
                changeThreadWrites?.store(bucket, carried)
                return
            }
        }
    }

    // Saved from a copy of the server's from before [ghost].
    private fun Note.isOlderThan(ghost: Ghost) = savedFromVersion < ghost.version

    private fun isSyncedCopy(key: String, ghost: Ghost) = try {
        bucket.getGhost(key).version == ghost.version
    } catch (_: GhostMissingException) {
        false
    }

    /** A copy of [save] with what was done to its note since [before], on top of [after]. */
    private fun withChange(save: Note, before: Ghost, after: Ghost): Note {
        val (properties, isClash) = merged(bucket.schema as Note.Schema, save, before, after)
        if (isClash) keepAsNewNote(save, before.version, save.content)
        return save.copyOnto(after, properties).copyForQueue()
    }

    // Sync is paused while a save has failed, so only a change that was being applied when it failed gets here. The
    // failed text becomes a note of its own, which is kept like any other save.
    private fun keepApartFromChange(key: String, isRemoval: Boolean) {
        val failed = synchronized(lock) { writes[key]?.newest.takeIf { key in failedKeys } } ?: return
        if (!isRemoval && isTurnedDown(failed)) return

        // Created first, so that sync doesn't go on in between.
        if (nullIfTooLong { isStored(key) && bucket.get(key).content == failed.content } != true) {
            bucket.saveAsNewNote(failed, failed.content)
        }

        synchronized(lock) {
            writes.remove(key)
            forgetFailure(key)
        }
    }

    // A change that found no room is told of too, with its synced copy put back. A save that isn't older than that copy
    // is then behind nothing: it is tried again, and the change is merged into it when it is sent again.
    private fun isTurnedDown(failed: Note): Boolean {
        val arrived = arriving.get()?.takeIf { it.note.simperiumKey == failed.simperiumKey } ?: return false
        val before = arrived.before ?: return false
        // A copy too long to read counts as stored, so that the text is kept apart.
        return !failed.isOlderThan(before) && nullIfTooLong { isSyncedCopy(failed.simperiumKey, before) } == true
    }

    // Null if no change was applied to this note, or if it is being deleted here.
    private fun Note.takeMergeBase(): Ghost? {
        val base = mergeBase?.takeIf { it !== syncedGhost } ?: return null
        mergeBase = null
        return base.takeUnless { hasDeleted(simperiumKey) }
    }

    /** [ours] and the server's text put together, or the server's if they clash, with [ours] kept in a new note. */
    private fun mergedContent(note: Note, base: Ghost, ours: String, from: Ghost? = note.syncedGhost): String {
        val theirs = from.content
        return carryEdits(base.content, ours, theirs) ?: theirs.also { keepAsNewNote(note, base.version, ours) }
    }

    // Once. Without room for what the server sent, it is asked for again and clashes again.
    private fun keepAsNewNote(note: Note, baseVersion: Int, ours: String) {
        val clash = UUID.nameUUIDFromBytes("${note.simperiumKey}/$baseVersion/$ours".toByteArray())
        val copy = keptClashes[clash]
        // Deleted for good, it would take this text with it.
        if (copy != null) {
            if (bucket.getUnstored(copy) != null) return
            if (!hasDeleted(copy) && nullIfTooLong { isStored(copy) } != false) return
        }

        // Stored before the bucket stores the note without this text, so that it isn't lost if the app dies.
        keptClashes[clash] = bucket.saveAsNewNote(note, ours) { changeThreadWrites?.store(bucket, it) }.simperiumKey
    }

    /** [note] was saved or deleted while the bucket was being emptied, which can be after its [ChangeType.RESET]. */
    internal fun onDiscarded(note: Note) {
        synchronized(lock) {
            if (writes[note.simperiumKey]?.handedOver === note) {
                writes.remove(note.simperiumKey)
                forgetFailure(note.simperiumKey)
            }
        }

        // What waited for this one too. On the main thread, not the bucket's, which holds off a logout here.
        takeStoredActions().takeIf { it.isNotEmpty() }?.let { actions -> mainHandler.post { actions.forEach { it() } } }
    }

    private fun onReported(note: Note?, isDelete: Boolean) {
        val key = note?.simperiumKey ?: return
        val next = synchronized(lock) {
            val pending = writes[key]

            if (pending == null || pending.handedOver !== note || pending.isDelete != isDelete) {
                return
            }

            val hadFailed = key in failedKeys
            forgetFailure(key)
            // There is room again for the others.
            if (hadFailed && failedKeys.isNotEmpty()) mainHandler.post { retryFailedSaves(isEvery = true) }
            // A delete can have taken the one that was being tried, and the timer with it.
            if (failedKeys.isNotEmpty()) scheduleRetry()
            takeNext(key, pending)
        }

        if (next != null) {
            handOver(next.handedOver, next.isDelete)
        }

        takeStoredActions().forEach { it() }
    }

    private fun takeStoredActions(): List<() -> Unit> = synchronized(lock) {
        if (isStoring()) {
            return emptyList()
        }

        val actions = storedActions.toList()
        storedActions.clear()

        if (failedKeys.isNotEmpty()) {
            recoveredActions.addAll(actions)
            actions
        } else {
            (actions + recoveredActions).also { recoveredActions.clear() }
        }
    }

    // Call with the lock held.
    private fun takeNext(key: String, pending: Writes): Writes? {
        val delete = pending.waitingDelete
        val save = pending.newest.takeIf { it !== pending.handedOver }
        val next = when {
            delete != null -> Writes(delete, isDelete = true).apply { newest = pending.newest }
            save != null -> nextSave(save, pending)
            else -> null
        }

        if (next == null) {
            writes.remove(key)
        } else {
            writes[key] = next
        }

        return next
    }

    // A save that takes the place of [last] in the queue. A late write of an earlier one can land on it, so it stays
    // marked as long as saves follow one another, also over one that failed.
    private fun nextSave(save: Note, last: Writes?) = Writes(save, isDelete = false).apply {
        newest = save
        isOvertaken = last?.isOvertaken == true
    }

    private fun handOver(note: Note, isDelete: Boolean) {
        try {
            if (isDelete) {
                bucket.remove(note)
            } else {
                bucket.sync(note)
            }
        } catch (exception: RuntimeException) {
            // The bucket won't report this write, and the note's later ones must not wait for it.
            synchronized(lock) { writes.remove(note.simperiumKey) }
            throw exception
        }
    }

    // A deleted note can also come back without a report, when the bucket downloads its index. Then it is stored again.
    private fun isDeleted(key: String): Boolean {
        val isRemovalPending = synchronized(lock) {
            if (key !in deletedKeys) {
                return false
            }

            writes[key]?.isDeletePending == true
        }

        if (isRemovalPending || !isStored(key)) {
            return true
        }

        return synchronized(lock) {
            // It may have been deleted again during the read.
            val isDeletedAgain = writes[key]?.isDeletePending == true
            if (!isDeletedAgain) {
                deletedKeys.remove(key)
            }
            isDeletedAgain
        }
    }

    private fun isStored(key: String) = try {
        bucket.get(key) != null
    } catch (_: BucketObjectMissingException) {
        false
    }

    companion object {
        private const val TAG = "NoteWriteQueue"
        internal const val FIRST_RETRY_DELAY_MILLIS = 5_000L
        private const val MAX_RETRY_DELAY_MILLIS = 15_000L

        // Merged entry by entry.
        private val LIST_PROPERTIES = listOf(Note.TAGS_PROPERTY, Note.SYSTEM_TAGS_PROPERTY)

        /**
         * [after] with what was done to the note of [save] since [before]. True if their texts clash, and then it has
         * the text of [after].
         */
        internal fun merged(schema: Note.Schema, save: Note, before: Ghost, after: Ghost): Pair<JSONObject, Boolean> {
            // With defaults, as the save has them, and read back, as a stored number can have another type.
            val from = JSONObject(schema.withDefaults(before.diffableValue).toString())
            val ours = save.diffableValue
            val properties = JSONObject(after.diffableValue.toString())

            for (name in ours.keys()) {
                if (ours.get(name).toString() != from.opt(name)?.toString()) {
                    properties.put(name, ours.get(name))
                }
            }

            mergeEntries(before, save, properties, after)
            val content = carryEdits(before.content, save.content, after.content)
            properties.put(Note.CONTENT_PROPERTY, content ?: after.content)
            return properties to (content == null)
        }

        /**
         * Puts into [into] the lists of [theirs] with what was added to and removed from them in [note] since [base].
         * Returns whether anything was.
         */
        private fun mergeEntries(base: Ghost, note: Note, into: JSONObject, theirs: Ghost? = note.syncedGhost): Boolean {
            val remote = theirs?.diffableValue ?: return false
            var isEdited = false

            for (name in LIST_PROPERTIES) {
                val ours = note.diffableValue.optJSONArray(name) ?: continue
                val before = base.diffableValue.optJSONArray(name) ?: JSONArray()
                val entries = withEntryChanges(remote.optJSONArray(name) ?: JSONArray(), before, ours)
                isEdited = isEdited || ours.toString() != before.toString()
                // A list that the server's copy lacks is not added empty, which would be sent.
                if (remote.has(name) || entries.length() > 0) {
                    into.put(name, entries)
                }
            }

            return isEdited
        }

        /** Sends every later save and delete of [bucket]'s notes through a queue. [schema] must be the bucket's. */
        fun attachTo(bucket: Bucket<Note>, schema: Note.Schema, changeThreadWrites: ChangeThreadWrites? = null) {
            val queue = NoteWriteQueue(bucket, changeThreadWrites)
            bucket.addOnSaveObjectListener(queue)
            bucket.addOnDeleteObjectListener(queue)
            bucket.addOnBeforeUpdateObjectListener(queue)
            bucket.addOnNetworkChangeListener(queue)
            bucket.addOnSyncObjectListener(queue)
            bucket.addOnLocalQueueChangeListener(queue)
            schema.writeQueue = queue
        }
    }
}

/** See [NoteWriteQueue.whenAllStored]. */
fun Bucket<Note>.whenAllStored(action: () -> Unit) {
    (schema as? Note.Schema)?.writeQueue?.whenAllStored(action) ?: action()
}

internal val Ghost?.content: String
    get() = this?.diffableValue?.optString(Note.CONTENT_PROPERTY).orEmpty()

/** Saves [content] as a new note with the tags and Markdown setting of [note], after [beforeSave] of it. */
fun Bucket<Note>.saveAsNewNote(note: Note, content: String, beforeSave: (Note) -> Unit = {}): Note {
    val newNote = newNoteLike(note, content)
    beforeSave(newNote)
    newNote.save()
    return newNote
}

/** A new note, not saved yet, with [content] and the tags and Markdown setting of [note]. */
internal fun Bucket<Note>.newNoteLike(note: Note, content: String, newNote: Note = newObject()): Note {
    newNote.content = content
    newNote.creationDate = Calendar.getInstance()
    newNote.modificationDate = newNote.creationDate
    // A collaborator is an email tag. Keeping it would share the note again after someone deleted it for good.
    newNote.tags = note.tags.filterNot { StrUtils.isEmail(it) }
    newNote.isMarkdownEnabled = note.isMarkdownEnabled
    return newNote
}

/** The note's newest saved copy, stored or not. */
@Throws(BucketObjectMissingException::class)
fun Bucket<Note>.getNewest(key: String): Note = getUnstored(key) ?: getStoredOrThrow(key)

// The synced copy of a note can be too long to read too, which the bucket doesn't report as a missing note.
private fun Bucket<Note>.getStoredOrThrow(key: String): Note =
    nullIfTooLong { getStored(key) } ?: throw BucketObjectMissingException()

/**
 * As [getNewest], for a caller that has held the note since before and may save it. One that had a synced copy then and
 * has none now counts as missing: a save that was still on its way when another device deleted it wrote its row again,
 * and a save of that row would be sent as a new note.
 */
fun Bucket<Note>.getNewestOf(held: Note): Note {
    val key = held.simperiumKey
    val unstored = getUnstored(key)
    val note = unstored ?: getStoredOrThrow(key)

    if (held.syncedVersion > 0) {
        // A stored copy says so itself. Asking the bucket reads the whole synced copy again, at every save.
        val hasNone = if (unstored == null) note.isWithoutSyncedCopy else nullIfTooLong { containsKey(key) } == false
        if (hasNone) throw BucketObjectMissingException()
    }

    return note
}

/**
 * The note's stored copy, or null if there is none. The bucket doesn't give a note that has no synced copy, so [readRow]
 * reads that one, unless the note was deleted: then its row can still be on the way out.
 */
internal fun Bucket<Note>.getStored(key: String, readRow: (String) -> Note? = { readStored(it) }): Note? = try {
    get(key)
} catch (_: BucketObjectMissingException) {
    val isDeleted = hasDeleted(key) || (schema as? Note.Schema)?.writeQueue?.isDeletedByServer(key) == true
    if (isDeleted) null else readRow(key)
}

private fun Bucket<Note>.readStored(key: String): Note? {
    // A bucket doesn't give its database, and its cursors do. One that isn't read runs no query.
    val database = query()?.execute()?.use { it.database() } ?: return null
    return getIfStored(database, key)
}

/** Whether [isWanted] is true for a note the query finds, or for one since a save that isn't stored yet. */
fun Bucket<Note>.anyNote(query: Query<Note>, isWanted: (Note) -> Boolean): Boolean {
    // Before the query, so that a save stored in between is in one of the two.
    val unstored = (schema as? Note.Schema)?.writeQueue?.allNewest().orEmpty()
    return unstored.any(isWanted) || readAll(query, isWanted).isNotEmpty()
}

/** How often the bucket was emptied, which logging out does. */
val Bucket<Note>.resetCount: Int
    get() = (schema as? Note.Schema)?.writeQueue?.resetCount ?: 0

/** How many saves with something to sync were made, stored by now or not. */
val Bucket<Note>.savesToSync: Int
    get() = (schema as? Note.Schema)?.writeQueue?.savesToSync ?: 0

/**
 * Calls [change] with the newest saved copy of every note the query finds that [isWanted], and with
 * [includeUnstored] also of those that are only wanted since a save that isn't stored yet. The notes are all read
 * before the first change, which can take a note out of the query. A note deleted meanwhile is skipped, and so is one
 * that isn't [isStillWanted] just before its change. Returns false if the bucket was emptied meanwhile: the notes left
 * belong to the account that is gone. A note too long to read is left as it is.
 */
fun Bucket<Note>.changeNotes(
    query: Query<Note>,
    includeUnstored: Boolean,
    isWanted: (Note) -> Boolean,
    isStillWanted: (Note) -> Boolean = isWanted,
    change: (Note) -> Unit,
): Boolean {
    val queue = (schema as? Note.Schema)?.writeQueue
    val resetCount = queue?.resetCount
    // Before the query, so that a save stored in between is in one of the two.
    val unstored = if (includeUnstored) queue?.allNewest().orEmpty().filter(isWanted) else emptyList()
    val notes = (unstored + readAll(query, isWanted)).distinctBy { it.simperiumKey }
    // The bucket finds these in a query but can't get them, so they are no sign of a deleted note.
    val keysWithoutGhost = notes.filter { it.isNew && !containsKey(it.simperiumKey) }.map { it.simperiumKey }.toSet()

    for (note in notes) {
        if (queue?.resetCount != resetCount) {
            return false
        }

        val newest = try {
            getNewestOf(note)
        } catch (_: BucketObjectMissingException) {
            note.takeIf { it.simperiumKey in keysWithoutGhost }
        }

        // What was saved since the read can have made the note unwanted.
        newest?.takeIf(isStillWanted)?.let(change)
    }

    return queue?.resetCount == resetCount
}

/** The notes of every row that [isWanted]. */
private fun Bucket<Note>.readAll(query: Query<Note>, isWanted: (Note) -> Boolean): List<Note> {
    val notes = LinkedHashMap<String, Note>()
    var database: SQLiteDatabase? = null

    try {
        readAgainWhileRowsChange {
            query.execute().use { cursor ->
                database = cursor.database()

                try {
                    while (cursor.moveToNext()) {
                        val note = cursor.getObject()

                        if (isWanted(note)) {
                            notes[note.simperiumKey] = note
                        }
                    }
                } catch (exception: IllegalStateException) {
                    // Android 8.1 and older say this for a row too long, which reading again doesn't help.
                    if (exception.message?.startsWith("Couldn't read row ") != true) throw exception
                    throw SQLiteBlobTooBigException(exception.message)
                }

                // They can also fail to move to such a row, which ends the loop before the last one.
                if (database != null && !cursor.isAfterLast) {
                    throw SQLiteBlobTooBigException("A row the cursor can't move to")
                }
            }
        }
    } catch (exception: SQLiteBlobTooBigException) {
        return readOneByOne(database ?: throw exception, query, isWanted)
    }

    return notes.values.toList()
}

/** [readAll] without the query, which fails as a whole on one note too long to read: the rows' notes by their keys. */
private fun Bucket<Note>.readOneByOne(
    database: SQLiteDatabase,
    query: Query<Note>,
    isWanted: (Note) -> Boolean,
): List<Note> = database.keysOfRows(name, query).mapNotNull { key ->
    var isRead = false
    val note = nullIfTooLong { getIfStored(database, key).also { isRead = true } }

    if (!isRead) {
        Log.w("NoteWriteQueue", "A note is too long to read")
    }

    note?.takeIf(isWanted)
}

/**
 * The keys of the rows that [query] finds, without reading the notes. It asks the index table what Simperium's own
 * statement asks it, so that SQLite compares the values the same way. Gives every key for a query it can't do that for.
 */
private fun SQLiteDatabase.keysOfRows(bucket: String, query: Query<Note>): List<String> {
    val arguments = ArrayList<String>()
    val selects = query.conditions.map { condition ->
        val subject = condition.subject
        val value = when {
            condition.comparisonType == Query.ComparisonType.MATCH || condition.includesNull() -> null
            // Written into the statement, as Simperium does: the index holds these as numbers.
            subject is Boolean -> if (subject) "1" else "0"
            subject is Int -> subject.toString()
            subject is String -> "?"
            else -> null
        }
        value?.let {
            arguments += listOf(bucket, condition.key)
            if (subject is String) arguments += subject
            "SELECT key FROM indexes WHERE bucket = ? AND name = ? AND value ${condition.comparisonType} $value"
        }
    }
    val isExact = selects.isNotEmpty() && null !in selects
    val statement = if (isExact) selects.joinToString(" INTERSECT ") else "SELECT key FROM objects WHERE bucket = ?"

    return rawQuery(statement, if (isExact) arguments.toTypedArray() else arrayOf(bucket)).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }
}

/** The stored note, or null if there is none. */
private fun Bucket<Note>.getIfStored(database: SQLiteDatabase, key: String): Note? = try {
    get(key)
} catch (_: BucketObjectMissingException) {
    // The bucket also says this of a note without a synced copy, and of one too long to read.
    database.rawQuery("SELECT data FROM objects WHERE bucket = ? AND key = ?", arrayOf(name, key)).use {
        if (it.count == 0) {
            null
        } else {
            if (!it.moveToFirst()) throw SQLiteBlobTooBigException("A row the cursor can't move to")
            val note = schema.buildWithDefaults(key, JSONObject(it.getString(0)))
            // The row can be read, so a synced copy that there is can't be, and a delete couldn't be sent.
            if (containsKey(key)) throw SQLiteBlobTooBigException("A synced copy too long to read")
            note.apply { setWithoutSyncedCopy(this@getIfStored) }
        }
    }
}

/** Calls [read], which must run its query itself, until no other write fails it: see [isCausedByChangedRows]. */
internal fun <T> readAgainWhileRowsChange(retryDelayMillis: Long = READ_RETRY_DELAY_MILLIS, read: () -> T): T {
    var attempt = 1

    while (true) {
        try {
            return read()
        } catch (exception: RuntimeException) {
            if (!exception.isCausedByChangedRows() || attempt++ == MAX_READ_ATTEMPTS) {
                throw exception
            }
            Thread.sleep(retryDelayMillis)
        }
    }
}

/**
 * Whether reading a cursor can have failed because rows left its query. The cursor loads a window of rows at a time
 * by running the query again, and fails on the rows that no longer exist. A new query works once the writes are done.
 */
fun RuntimeException.isCausedByChangedRows(): Boolean =
    this is SQLiteException && this !is SQLiteBlobTooBigException ||
        this is IllegalStateException && this !is CancellationException

/** What [read], of one note by its key, gives, or null for a note too long to read. */
internal inline fun <T> nullIfTooLong(read: () -> T): T? = try {
    read()
} catch (exception: RuntimeException) {
    if (!exception.isCausedByTooLongRow()) {
        throw exception
    }
    null
}

/** Whether reading a single row failed because it is longer than a cursor window. */
@PublishedApi
internal fun RuntimeException.isCausedByTooLongRow(): Boolean = this is SQLiteBlobTooBigException ||
    // Android 8.1 and older leave the window empty instead: reading a column of its row fails, or the cursor doesn't
    // move to it, which Simperium's read of one note doesn't check.
    this is IllegalStateException && message?.startsWith("Couldn't read row 0, col ") == true ||
    this is CursorIndexOutOfBoundsException && message == "Index -1 requested, with a size of 1"

const val READ_RETRY_DELAY_MILLIS = 250L

// Changing thousands of notes can take well over ten seconds.
const val MAX_READ_ATTEMPTS = 120

/** Whether this app deleted the note, stored or not. False when the note can have come back. */
fun Bucket<Note>.hasDeleted(key: String): Boolean = (schema as? Note.Schema)?.writeQueue?.hasDeleted(key) == true

/** Copies of the saves that aren't stored yet, the newest of each note. */
internal fun Bucket<Note>.getAllUnstored(): List<Note> = (schema as? Note.Schema)?.writeQueue?.allNewest().orEmpty()

/** The keys of the notes that have a save which isn't stored yet. */
internal fun Bucket<Note>.getUnstoredKeys(): List<String> =
    (schema as? Note.Schema)?.writeQueue?.newestKeys().orEmpty()

/** Whether a save or delete of a note isn't stored yet. */
fun Bucket<Note>.hasUnstoredChanges(): Boolean = (schema as? Note.Schema)?.writeQueue?.hasUnstoredChanges() == true

/** See [NoteWriteQueue.unsavedKeys]. */
val Bucket<Note>.unsavedKeys: StateFlow<Set<String>>
    get() = (schema as? Note.Schema)?.writeQueue?.unsavedKeys ?: MutableStateFlow(emptySet())

/** See [NoteWriteQueue.retryFailedSaves]. */
fun Bucket<Note>.retryFailedSaves() {
    (schema as? Note.Schema)?.writeQueue?.retryFailedSaves()
}

/** See [NoteWriteQueue.takeFailureAnnouncement]. */
fun Bucket<Note>.takeFailureAnnouncement(): Boolean =
    (schema as? Note.Schema)?.writeQueue?.takeFailureAnnouncement() == true

/** The note's newest save if the bucket hasn't stored it yet, or null. */
fun Bucket<Note>.getUnstored(key: String?): Note? = key?.let { (schema as? Note.Schema)?.writeQueue?.newest(it) }
