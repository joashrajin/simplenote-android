package com.automattic.simplenote

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectNameInvalid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The change-stream dispatch and mute semantics NotesActivityStreams carries for NotesActivity:
 * the legacy bucket-listener bodies (INDEX toolbar branch, per-save re-read, refresh on every
 * change) and the stopListeningToNotesBucket suppression window reproduced as the mute flag.
 */
@ExperimentalCoroutinesApi
class NotesActivityStreamsTest {

    // repeatOnLifecycle hops through Dispatchers.Main.immediate; the rule provides it.
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val repository = FakeNotesRepository()
    private val recorded = mutableListOf<String>()
    private var currentKey: String? = null
    private val listener = object : NotesActivityStreams.Listener {
        override fun currentNoteKey(): String? = currentKey

        override fun onIndexingComplete() {
            recorded.add("indexing-complete")
        }

        override fun onNotesChanged() {
            recorded.add("changed")
        }

        override fun onNoteSaved(note: Note) {
            recorded.add("saved:" + note.simperiumKey)
        }

        override fun onRefreshDropped() {
            recorded.add("dropped")
        }
    }

    private fun TestScope.collectingStreams(): NotesActivityStreams {
        val streams = NotesActivityStreams(repository, backgroundScope)
        backgroundScope.launch { streams.collectChanges(listener) }
        runCurrent()
        return streams
    }

    @Test
    fun indexNetworkChangeSignalsIndexingCompleteBeforeTheRefresh() = runTest {
        collectingStreams()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INDEX, null))
        runCurrent()

        assertEquals(listOf("indexing-complete"), recorded)

        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("indexing-complete", "changed"), recorded)
    }

    @Test
    fun nonIndexNetworkChangeOnlyRefreshes() = runTest {
        collectingStreams()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun savedChangeForOpenNoteDeliversTheReReadNoteAndRefreshes() = runTest {
        repository.notes["a"] = Note("a")
        currentKey = "a"
        collectingStreams()

        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a"), recorded)
        assertEquals(listOf("a"), repository.lookups)

        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("saved:a", "changed"), recorded)
    }

    @Test
    fun savedChangeForNonOpenKeySkipsGetNoteLookupAndCallback() = runTest {
        repository.notes["b"] = Note("b")
        currentKey = "a"
        collectingStreams()

        repository.changes.emit(NoteChange.Saved("b"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("changed"), recorded)
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun savedChangeForAVanishedNoteRefreshesWithoutTheSaveCallback() = runTest {
        currentKey = "gone"
        collectingStreams()

        repository.changes.emit(NoteChange.Saved("gone"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("changed"), recorded)
        assertEquals(listOf("gone"), repository.lookups)
    }

    @Test
    fun deletedChangeOnlyRefreshes() = runTest {
        collectingStreams()

        repository.changes.emit(NoteChange.Deleted("a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun burstOf50NoteChangesTriggersSingleRefreshWhileIndexCompletesImmediately() = runTest {
        collectingStreams()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INDEX, null))
        runCurrent()
        assertEquals(listOf("indexing-complete"), recorded)

        repeat(49) { index ->
            repository.changes.emit(NoteChange.Saved("note-$index"))
            advanceTimeBy(2)
        }
        runCurrent()
        assertEquals(listOf("indexing-complete"), recorded)

        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("indexing-complete", "changed"), recorded)
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun changesThatKeepComingStillRefreshTheList() = runTest {
        collectingStreams()

        repeat(10) { index ->
            repository.changes.emit(NoteChange.Saved("note-$index"))
            advanceTimeBy(100)
        }
        runCurrent()

        assertTrue("Refreshed ${recorded.size} times in one second", recorded.size >= 4)
    }

    @Test
    fun aChangeAfterARefreshSchedulesAnother() = runTest {
        collectingStreams()

        repeat(2) {
            repository.changes.emit(NoteChange.Deleted("a"))
            advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
            runCurrent()
        }

        assertEquals(listOf("changed", "changed"), recorded)
    }

    @Test
    fun aScreenThatStopsBeforeARefreshRanSaysSoOnce() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        val collection = backgroundScope.launch { streams.collectChanges(listener) }
        runCurrent()

        repository.changes.emit(NoteChange.Deleted("a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS - 1)
        collection.cancel()
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("dropped"), recorded)
    }

    @Test
    fun aScreenThatStopsAfterItsRefreshHasNothingToSay() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        val collection = backgroundScope.launch { streams.collectChanges(listener) }
        runCurrent()

        repository.changes.emit(NoteChange.Deleted("a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        collection.cancel()
        runCurrent()

        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun mutedChangesAreDroppedForGoodAndUnmuteResumesDelivery() = runTest {
        repository.notes["a"] = Note("a")
        currentKey = "a"
        val streams = collectingStreams()

        streams.mute()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INDEX, null))
        repository.changes.emit(NoteChange.Saved("a"))
        repository.changes.emit(NoteChange.Deleted("a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        // The legacy hack removed the listeners outright: nothing is processed, nothing is
        // replayed, and the save is never even re-read.
        assertTrue(recorded.isEmpty())
        assertTrue(repository.lookups.isEmpty())

        streams.unmute()
        repository.changes.emit(NoteChange.Deleted("a"))
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun aSaveReReadAlreadyInFlightWhenTheMuteLandsStillDelivers() = runTest {
        repository.notes["a"] = Note("a")
        currentKey = "a"
        repository.getNoteGate = CompletableDeferred()
        val streams = collectingStreams()

        backgroundScope.launch { repository.changes.emit(NoteChange.Saved("a")) }
        runCurrent()
        streams.mute()
        repository.getNoteGate?.complete(Unit)
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()

        // The legacy listener body always ran to completion once invoked; the mute gates
        // arrival, not resolution.
        assertEquals(listOf("saved:a", "changed"), recorded)
    }

    @Test
    fun trashNoteTogglesThroughTheRepositoryAndHandsBackTheReReadNote() = runTest {
        val note = Note("a")
        repository.notes["a"] = note
        val streams = NotesActivityStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.trashNote("a", true) { refreshed -> received.add(refreshed) }
        runCurrent()

        assertEquals(listOf("setTrashed([a], true)"), repository.operations)
        assertEquals(listOf<Note?>(note), received)
    }

    @Test
    fun restoreNotesRestoresEveryKeyBeforeTheCompletion() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        val completions = mutableListOf<String>()
        repository.onOperation = { completions.add(it) }

        streams.restoreNotes(listOf("x", "y")) { completions.add("complete") }
        runCurrent()

        assertEquals(listOf("setTrashed([x, y], false)", "complete"), completions)
    }

    @Test
    fun emptyTrashRunsTheCompletionAfterTheRepositoryPass() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        val completions = mutableListOf<String>()
        repository.onOperation = { completions.add(it) }

        streams.emptyTrash { completions.add("complete") }
        runCurrent()

        assertEquals(listOf("emptyTrash", "complete"), completions)
    }

    @Test
    fun previewSelectionIsRoutedThroughTheRepository() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)

        streams.setPreviewEnabled("note-key", true)
        runCurrent()

        assertEquals(listOf("setPreviewEnabled(note-key, true)"), repository.operations)
    }

    @Test
    fun previewSelectionsStayOrderedAcrossActivityReplacement() = runTest {
        repository.previewOperationStarted = CompletableDeferred()
        repository.previewOperationGate = CompletableDeferred()
        val activityJob = Job()
        val oldActivityStreams = NotesActivityStreams(
            repository,
            CoroutineScope(coroutineContext + activityJob),
        )
        val newActivityStreams = NotesActivityStreams(repository, backgroundScope)

        oldActivityStreams.setPreviewEnabled("note-key", true)
        runCurrent()
        repository.previewOperationStarted?.await()
        newActivityStreams.setPreviewEnabled("note-key", false)
        runCurrent()

        assertEquals(listOf("setPreviewEnabled(note-key, true)"), repository.previewOperationStarts)
        activityJob.cancel()
        repository.previewOperationGate?.complete(Unit)
        runCurrent()

        assertEquals(
            listOf(
                "setPreviewEnabled(note-key, true)",
                "setPreviewEnabled(note-key, false)",
            ),
            repository.operations,
        )
        assertEquals(1, repository.maxConcurrentPreviewOperations)
    }

    @Test
    fun theWelcomeNoteRidesTheFixedKey() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)

        streams.createWelcomeNote("welcome")
        runCurrent()

        assertEquals(listOf("createNote(welcome, welcome-android)"), repository.operations)
    }

    @Test
    fun anInvalidWelcomeNoteNameIsSwallowed() = runTest {
        // The legacy creation caught BucketObjectNameInvalid and moved on; an escape here
        // would fail the test through the scope's uncaught-exception reporting.
        repository.createNoteFailure = BucketObjectNameInvalid("welcome-android")
        val streams = NotesActivityStreams(repository, backgroundScope)

        streams.createWelcomeNote("welcome")
        runCurrent()

        assertTrue(repository.operations.isEmpty())
    }

    @Test
    fun aSharedNoteIsCreatedWithoutAKeyAndDelivered() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        val received = mutableListOf<Note>()

        streams.createNoteFromShare("shared text") { note -> received.add(note) }
        runCurrent()

        assertEquals(listOf("createNote(shared text, null)"), repository.operations)
        assertEquals(listOf("generated"), received.map { note -> note.simperiumKey })
    }

    @Test
    fun trashedNoteCountDeliversTheRepositoryCount() = runTest {
        repository.trashedCount = 3
        val streams = NotesActivityStreams(repository, backgroundScope)
        val counts = mutableListOf<Int>()

        streams.trashedNoteCount { count -> counts.add(count) }
        runCurrent()

        assertEquals(listOf(3), counts)
    }

    @Test
    fun aFailedTrashedNoteCountDeliversNothing() = runTest {
        repository.trashedCountFailure = IllegalStateException("database")
        val streams = NotesActivityStreams(repository, this)
        val counts = mutableListOf<Int>()

        streams.trashedNoteCount { count -> counts.add(count) }
        runCurrent()

        assertEquals(emptyList<Int>(), counts)
    }

    @Test
    fun startCollectsOnlyWhileStarted() = runTest {
        val owner = TestLifecycleOwner(Lifecycle.State.CREATED, UnconfinedTestDispatcher(testScheduler))
        val streams = NotesActivityStreams(repository, backgroundScope)
        streams.start(owner.lifecycle, listener)
        runCurrent()

        backgroundScope.launch { repository.changes.emit(NoteChange.Deleted("early")) }
        runCurrent()
        assertEquals(emptyList<String>(), recorded)

        owner.currentState = Lifecycle.State.STARTED
        runCurrent()
        backgroundScope.launch { repository.changes.emit(NoteChange.Deleted("during")) }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("changed"), recorded)

        owner.currentState = Lifecycle.State.CREATED
        runCurrent()
        backgroundScope.launch { repository.changes.emit(NoteChange.Deleted("stopped")) }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun muteSurvivesTheStopStartCycle() = runTest {
        val owner = TestLifecycleOwner(Lifecycle.State.STARTED, UnconfinedTestDispatcher(testScheduler))
        val streams = NotesActivityStreams(repository, backgroundScope)
        streams.start(owner.lifecycle, listener)
        runCurrent()
        streams.mute()

        owner.currentState = Lifecycle.State.CREATED
        runCurrent()
        owner.currentState = Lifecycle.State.STARTED
        runCurrent()

        backgroundScope.launch { repository.changes.emit(NoteChange.Deleted("muted")) }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(emptyList<String>(), recorded)

        streams.unmute()
        backgroundScope.launch { repository.changes.emit(NoteChange.Deleted("open")) }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("changed"), recorded)
    }

    @Test
    fun trashNotesCallsSetTrashedTrueAndRunsOnComplete() = runTest {
        val streams = NotesActivityStreams(repository, backgroundScope)
        var completed = false

        streams.trashNotes(listOf("n1", "n2")) { completed = true }
        runCurrent()

        assertEquals(listOf("setTrashed([n1, n2], true)"), repository.operations)
        assertTrue(completed)
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()
        val lookups = mutableListOf<String>()
        val operations = mutableListOf<String>()
        var onOperation: (String) -> Unit = {}
        var getNoteGate: CompletableDeferred<Unit>? = null
        var createNoteFailure: Exception? = null
        var trashedCount = 0
        var trashedCountFailure: RuntimeException? = null
        var previewOperationStarted: CompletableDeferred<Unit>? = null
        var previewOperationGate: CompletableDeferred<Unit>? = null
        val previewOperationStarts = mutableListOf<String>()
        var maxConcurrentPreviewOperations = 0
        private var concurrentPreviewOperations = 0

        private fun record(operation: String) {
            operations.add(operation)
            onOperation(operation)
        }

        override fun noteChanges(): Flow<NoteChange> = changes

        override suspend fun getNote(key: String): Note? {
            lookups.add(key)
            getNoteGate?.await()
            return notes[key]
        }

        override suspend fun createNote(content: String, key: String?): Note {
            createNoteFailure?.let { failure -> throw failure }
            record("createNote($content, $key)")
            return Note(key ?: "generated")
        }

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
            record("setTrashed($keys, $trashed)")
            return emptyList()
        }

        override suspend fun emptyTrash() {
            record("emptyTrash")
        }

        override suspend fun trashedNoteCount(): Int = trashedCountFailure?.let { throw it } ?: trashedCount

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult =
            error("unused in these tests")

        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult =
            error("unused in these tests")

        override suspend fun referencesTo(key: String): List<NoteReference> =
            error("unused in these tests")

        override suspend fun hasUnsyncedNotes(): Boolean = error("unused in these tests")

        override suspend fun allNotesForExport(): List<Note> = error("unused in these tests")

        override suspend fun saveNote(note: Note) = error("unused in these tests")

        override suspend fun setPinned(keys: List<String>, pinned: Boolean) =
            error("unused in these tests")

        override suspend fun permanentlyDelete(key: String) =
            error("unused in these tests")

        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? {
            val operation = "setPreviewEnabled($key, $enabled)"
            previewOperationStarts.add(operation)
            concurrentPreviewOperations++
            maxConcurrentPreviewOperations = maxOf(
                maxConcurrentPreviewOperations,
                concurrentPreviewOperations,
            )
            previewOperationStarted?.complete(Unit)
            try {
                previewOperationGate?.await()
                record(operation)
            } finally {
                concurrentPreviewOperations--
            }
            return null
        }

        override suspend fun setPublished(key: String, published: Boolean) =
            error("unused in these tests")

        override suspend fun getRevisions(key: String, max: Int): RevisionsResult =
            error("unused in these tests")

        override fun noteForImport(content: String): Note = error("unused in these tests")

        override fun noteForImport(exportedJson: JSONObject): Note = error("unused in these tests")

        override fun saveImportedNote(note: Note) = error("unused in these tests")
    }
}
