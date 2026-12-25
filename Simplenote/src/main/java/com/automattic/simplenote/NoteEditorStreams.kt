package com.automattic.simplenote

import android.app.Activity
import androidx.core.util.Consumer
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.permanentlyDeleteUnlessRestored
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.simperium.client.Bucket
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * The coroutine seam between the Java editor classes — NoteEditorFragment, NoteEditorActivity,
 * NoteUtils, SimplenoteLinkify — and [NotesRepository]. It carries the editor's note load/save
 * data access that used to run on AsyncTasks or synchronously on Main: [loadNote] replaces
 * LoadNoteTask's bucket read (the repository owns its missing-key fallback scan), [saveNote]
 * SaveNoteTask's background execution of the fragment's synchronous save, and the mutation
 * methods the direct get-mutate-save sequences in NoteEditorActivity and NoteUtils.
 *
 * Writes run inside [NonCancellable] because every legacy counterpart — an AsyncTask already
 * started, or a synchronous call on Main — always ran to completion once begun. Callbacks run
 * on Main and are skipped once the scope dies, like the legacy post steps behind their
 * activity-gone guards.
 */
class NoteEditorStreams @JvmOverloads constructor(
    private val notesRepository: NotesRepository,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    @Volatile
    private var changeCollection: Job? = null
    private var linkifyJob: Job? = null
    private val interlinkJob = AtomicReference<Job?>(null)

    fun loadNote(key: String, onLoaded: Consumer<Note?>) {
        scope.launch {
            val note = notesRepository.getNote(key)
            if (isActive) {
                onLoaded.accept(note)
            }
        }
    }

    /** As [loadNote], and also whether the note is gone, which one too long to read is not. */
    fun loadNoteOrWhetherGone(key: String, onLoaded: (note: Note?, isGone: Boolean) -> Unit) {
        scope.launch {
            val note = notesRepository.getNote(key)
            val isGone = note == null && !notesRepository.isStored(key)
            if (isActive) {
                onLoaded(note, isGone)
            }
        }
    }

    /**
     * [save] is NoteEditorFragment.storeCopy, still synchronous and bucket-based this phase. It runs in the background,
     * so the editor's text has to be read before.
     */
    fun saveNote(save: Runnable, onSaved: Runnable) {
        scope.launch {
            withContext(NonCancellable + ioDispatcher) {
                save.run()
            }
            if (isActive) {
                onSaved.run()
            }
        }
    }

    /**
     * The saved object renews the caller's note reference, the way the legacy code observed the
     * mutation through the shared instance it had fetched itself; null on a missing key, which
     * legacy surfaced as a caught exception that left the reference alone. Reading the note back
     * instead can return the copy from before the write, and the editor would save that over it.
     */
    fun setPreviewEnabled(key: String, enabled: Boolean, onComplete: Consumer<Note?>) {
        scope.launch {
            val saved = withContext(NonCancellable) {
                notesRepository.setPreviewEnabled(key, enabled)
            }
            if (isActive) {
                onComplete.accept(saved)
            }
        }
    }

    fun setPinned(key: String, pinned: Boolean, onComplete: Consumer<Note?>) {
        scope.launch {
            val saved = withContext(NonCancellable) {
                notesRepository.setPinned(listOf(key), pinned).firstOrNull()
            }
            if (isActive) {
                onComplete.accept(saved)
            }
        }
    }

    fun setPublished(key: String, published: Boolean, onComplete: Consumer<Note?>) {
        scope.launch {
            val saved = withContext(NonCancellable) {
                notesRepository.setPublished(key, published)
            }
            if (isActive) {
                onComplete.accept(saved)
            }
        }
    }

    /**
     * The history sheet's revisions request. Delivery on Main replaces the sheet's own
     * runOnUiThread marshalling around the raw Simperium callbacks; [RevisionsResult.Failure]
     * carries both the request error and a vanished key. Cancellable: the sheet the result
     * feeds dies with the scope.
     */
    fun getRevisions(key: String, max: Int, onResult: Consumer<RevisionsResult>) {
        scope.launch {
            val result = notesRepository.getRevisions(key, max)
            if (isActive) {
                onResult.accept(result)
            }
        }
    }

    fun referencesTo(key: String, onReferences: Consumer<List<NoteReference>>) {
        scope.launch {
            val references = notesRepository.referencesTo(key)
            if (isActive) {
                onReferences.accept(references)
            }
        }
    }

    /**
     * Blocking bridge for the editor's link-autocomplete CursorAdapter, whose
     * runQueryOnBackgroundThread contract is a synchronous return on the filter's background
     * thread — the one caller that cannot take a Main callback. Never call on Main.
     *
     * Returns null if cancelled by [cancelInterlinkSuggestions], a newer call, or [scope] teardown.
     */
    fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult? {
        val job = SupervisorJob(scope.coroutineContext[Job])
        interlinkJob.getAndSet(job)?.cancel()
        return try {
            runBlocking(job) {
                notesRepository.interlinkSuggestions(titleFilter, sort)
            }
        } catch (_: CancellationException) {
            null
        } finally {
            interlinkJob.compareAndSet(job, null)
            job.complete()
        }
    }

    fun cancelInterlinkSuggestions() {
        interlinkJob.getAndSet(null)?.cancel()
    }

    /**
     * The NoteEditorFragment side of the [noteChanges][NotesRepository.noteChanges] collection
     * that replaces its data bucket-listener callbacks. All methods run on Main.
     */
    interface ChangeListener {
        /** The key the editor holds open right now, or null before a note loads. */
        fun currentNoteKey(): String?

        /** The legacy onNetworkChange MODIFY branch for the open note, with the re-read done. */
        fun onNoteModifiedRemotely(refreshed: Note)

        /** Another device deleted the open note for good. */
        fun onNoteDeletedRemotely(key: String) = Unit

        /** The open note was saved, re-read from the bucket. Saves of other notes aren't delivered. */
        fun onNoteSaved(note: Note)
    }

    /**
     * Starts the change collection unless it is already running: the legacy counterpart was a
     * listener re-add on every onResume that the bucket's Set deduplicated. The fragment owns
     * the window — resume to (destroy | save-while-paused self-removal) — which is why this is
     * an explicit start/stop pair and not repeatOnLifecycle(RESUMED): the legacy listener kept
     * applying remote modifies to a paused editor, and the self-removal point is an event, not
     * a lifecycle state.
     */
    fun startChangeCollection(listener: ChangeListener) {
        if (changeCollection?.isActive == true) {
            return
        }
        changeCollection = scope.launch {
            collectChanges(listener)
        }
    }

    /** Whether [startChangeCollection] runs, so the listener hears of changes to its note. */
    val isCollectingChanges: Boolean
        get() = changeCollection?.isActive == true

    fun stopChangeCollection() {
        changeCollection?.cancel()
        changeCollection = null
    }

    /**
     * One change stream pump, factored out of [startChangeCollection] for the unit tests (the
     * NotesActivityStreams precedent). A MODIFY for the open note re-reads it, delivers it only if
     * that note is still open after the read, and swallows a missing key like the legacy
     * BucketObjectMissingException catch; a save re-reads the saved instance the legacy callback
     * carried, and a vanished one delivers nothing; deletes were an empty legacy callback.
     */
    suspend fun collectChanges(listener: ChangeListener) {
        notesRepository.noteChanges().collect { change ->
            when (change) {
                is NoteChange.NetworkChanged -> {
                    val key = change.key
                    if (change.type == Bucket.ChangeType.REMOVE && key != null && key == listener.currentNoteKey()) {
                        listener.onNoteDeletedRemotely(key)
                    }

                    if (change.type == Bucket.ChangeType.MODIFY && key != null && key == listener.currentNoteKey()) {
                        // The stored copy has the change merged in. A save of this editor that isn't stored yet
                        // doesn't, and the editor saves the merged note after it.
                        val refreshed = notesRepository.getStoredNote(key)
                        // The read suspends; on a two-pane tablet another note may have opened meanwhile.
                        if (refreshed != null && key == listener.currentNoteKey()) {
                            listener.onNoteModifiedRemotely(refreshed)
                        }
                    }
                }
                is NoteChange.Saved -> {
                    if (change.key == listener.currentNoteKey()) {
                        val note = notesRepository.getNote(change.key)
                        if (note != null && change.key == listener.currentNoteKey()) {
                            listener.onNoteSaved(note)
                        }
                    } else {
                        AppLog.add(Type.SYNC, "Saved note (ID: ${change.key})")
                    }
                }
                is NoteChange.Deleted -> Unit
            }
        }
    }

    fun computeLinks(
        textSnapshot: String,
        mask: Int,
        onComputed: Consumer<List<SimplenoteLinkify.LinkMatch>>,
    ): Job = computeLinks(textSnapshot, mask, SimplenoteLinkify::computeLinks, onComputed)

    internal fun computeLinks(
        textSnapshot: String,
        mask: Int,
        computer: (CharSequence, Int) -> List<SimplenoteLinkify.LinkMatch>,
        onComputed: Consumer<List<SimplenoteLinkify.LinkMatch>>,
    ): Job {
        linkifyJob?.cancel()
        val job = scope.launch {
            val matches = withContext(defaultDispatcher) {
                computer(textSnapshot, mask)
            }
            if (isActive) {
                onComputed.accept(matches)
            }
        }
        linkifyJob = job
        return job
    }

    fun cancelLinkify() {
        linkifyJob?.cancel()
        linkifyJob = null
    }

    fun setTrashed(key: String, trashed: Boolean) {
        scope.launch {
            withContext(NonCancellable) {
                notesRepository.setTrashed(listOf(key), trashed)
            }
        }
    }

    /** A note no longer in the trash is kept: [onKept] gets it, and [onDeleted] doesn't run. */
    fun permanentlyDelete(key: String, onKept: (Note) -> Unit = {}, onDeleted: Runnable) {
        scope.launch {
            val kept = withContext(NonCancellable) {
                notesRepository.permanentlyDeleteUnlessRestored(key)
            }
            if (isActive) {
                if (kept == null) onDeleted.run() else onKept(kept)
            }
        }
    }

    companion object {
        /**
         * Builds the seam for the static utility entry points (NoteUtils, SimplenoteLinkify)
         * that cannot take constructor injection. The activity must be a [LifecycleOwner];
         * every activity hosting these utilities is.
         */
        @JvmStatic
        fun from(activity: Activity): NoteEditorStreams {
            val repository = EntryPointAccessors.fromApplication(
                activity.applicationContext,
                NotesRepositoryEntryPoint::class.java,
            ).notesRepository()
            return NoteEditorStreams(repository, (activity as LifecycleOwner).lifecycleScope)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NotesRepositoryEntryPoint {
    fun notesRepository(): NotesRepository
}
