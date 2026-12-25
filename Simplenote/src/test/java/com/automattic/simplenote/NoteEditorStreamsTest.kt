package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.simperium.client.Bucket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * The AsyncTask-replacement semantics NoteEditorStreams carries for the editor: loads deliver on
 * the scope and are dropped with it, writes survive the scope the way a started AsyncTask always
 * ran to completion, and the mutations hand the caller the note the repository saved.
 */
@ExperimentalCoroutinesApi
class NoteEditorStreamsTest {

    private val repository = FakeNotesRepository()

    @Test
    fun loadNoteDeliversTheRepositoryNote() = runTest {
        val note = Note("a")
        repository.notes["a"] = note
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.loadNote("a") { loaded -> received.add(loaded) }
        runCurrent()

        assertEquals(listOf<Note?>(note), received)
        assertEquals(listOf("a"), repository.lookups)
    }

    @Test
    fun loadNoteDeliversNullForAMissingKey() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.loadNote("gone") { loaded -> received.add(loaded) }
        runCurrent()

        assertEquals(listOf<Note?>(null), received)
    }

    @Test
    fun aLoadInFlightWhenTheScopeDiesNeverDelivers() = runTest {
        repository.notes["a"] = Note("a")
        repository.getNoteGate = CompletableDeferred()
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.loadNote("a") { loaded -> received.add(loaded) }
        runCurrent()
        backgroundScope.coroutineContext[Job]?.cancel()
        repository.getNoteGate?.complete(Unit)
        runCurrent()

        assertTrue(received.isEmpty())
    }

    @Test
    fun saveRunsOnTheIoDispatcherAndCompletesBeforeTheCallback() = runTest {
        val ioDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler))
        val streams = NoteEditorStreams(repository, backgroundScope, ioDispatcher)
        val order = mutableListOf<String>()

        streams.saveNote({ order.add("saved") }, { order.add("callback") })
        runCurrent()

        assertEquals(listOf("saved", "callback"), order)
        assertTrue(ioDispatcher.dispatched)
    }

    @Test
    fun aSaveAlreadyStartedSurvivesCancellationButSkipsTheCallback() = runTest {
        // The editor scope dying between a save's start and its completion is the
        // destroy-mid-autosave window; the legacy SaveNoteTask always ran to completion and
        // only its onPostExecute was guarded out.
        val scopeDispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + scopeDispatcher)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val streams = NoteEditorStreams(repository, scope, ioDispatcher)
        var saved = false
        var callbackRan = false

        streams.saveNote({ saved = true }, { callbackRan = true })
        scope.cancel()
        runCurrent()

        assertTrue(saved)
        assertFalse(callbackRan)
    }

    @Test
    fun setPreviewEnabledHandsBackTheSavedNoteWithoutReadingItAgain() = runTest {
        val saved = Note("a")
        repository.notes["a"] = saved
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.setPreviewEnabled("a", true) { note -> received.add(note) }
        runCurrent()

        assertEquals(listOf("setPreviewEnabled(a, true)"), repository.operations)
        assertEquals(emptyList<String>(), repository.lookups)
        assertEquals(listOf<Note?>(saved), received)
    }

    @Test
    fun setPinnedHandsBackTheSavedNoteWithoutReadingItAgain() = runTest {
        val saved = Note("a")
        repository.notes["a"] = saved
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.setPinned("a", true) { note -> received.add(note) }
        runCurrent()

        assertEquals(listOf("setPinned([a], true)"), repository.operations)
        assertEquals(emptyList<String>(), repository.lookups)
        assertEquals(listOf<Note?>(saved), received)
    }

    @Test
    fun aMutationOnAVanishedKeyHandsBackNull() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.setPinned("gone", true) { note -> received.add(note) }
        runCurrent()

        assertEquals(listOf("setPinned([gone], true)"), repository.operations)
        assertEquals(listOf<Note?>(null), received)
    }

    @Test
    fun setTrashedWritesThroughTheRepository() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)

        streams.setTrashed("a", true)
        runCurrent()

        assertEquals(listOf("setTrashed([a], true)"), repository.operations)
    }

    @Test
    fun permanentlyDeleteRunsTheCallbackAfterTheRepositoryDelete() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val order = mutableListOf<String>()
        repository.onOperation = { order.add(it) }

        streams.permanentlyDelete("a") { order.add("deleted-callback") }
        runCurrent()

        assertEquals(listOf("permanentlyDelete(a)", "deleted-callback"), order)
    }

    @Test
    fun setPublishedHandsBackTheSavedNoteWithoutReadingItAgain() = runTest {
        val saved = Note("a")
        repository.notes["a"] = saved
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<Note?>()

        streams.setPublished("a", true) { note -> received.add(note) }
        runCurrent()

        assertEquals(listOf("setPublished(a, true)"), repository.operations)
        assertEquals(emptyList<String>(), repository.lookups)
        assertEquals(listOf<Note?>(saved), received)
    }

    @Test
    fun getRevisionsDeliversTheRepositorySuccess() = runTest {
        val revision = Note("a")
        repository.revisionsResult = RevisionsResult.Success(listOf(revision))
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<RevisionsResult>()

        streams.getRevisions("a", 30) { result -> received.add(result) }
        runCurrent()

        assertEquals(listOf("getRevisions(a, 30)"), repository.operations)
        assertEquals(listOf<RevisionsResult>(RevisionsResult.Success(listOf(revision))), received)
    }

    @Test
    fun getRevisionsDeliversTheRepositoryFailure() = runTest {
        repository.revisionsResult = RevisionsResult.Failure
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<RevisionsResult>()

        streams.getRevisions("a", 30) { result -> received.add(result) }
        runCurrent()

        assertEquals(listOf<RevisionsResult>(RevisionsResult.Failure), received)
    }

    @Test
    fun referencesToDeliversTheRepositoryReferences() = runTest {
        val reference = NoteReference("b", "Referencing note", Calendar.getInstance(), 2)
        repository.references = listOf(reference)
        val streams = NoteEditorStreams(repository, backgroundScope)
        val received = mutableListOf<List<NoteReference>>()

        streams.referencesTo("a") { references -> received.add(references) }
        runCurrent()

        assertEquals(listOf("referencesTo(a)"), repository.operations)
        assertEquals(listOf(listOf(reference)), received)
    }

    @Test
    fun interlinkSuggestionsBlocksThroughToTheRepositoryResult() {
        // No runTest: the method's contract is a synchronous return on the caller's thread,
        // the way the autocomplete CursorAdapter consumes it on its filter thread.
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        repository.interlinkResult = NoteQueryResult.Notes(cursor, null)
        val streams = NoteEditorStreams(repository, CoroutineScope(SupervisorJob()))

        val result = streams.interlinkSuggestions("groc", SortOrder.MODIFIED_DESC)

        assertSame(repository.interlinkResult, result)
        assertEquals(listOf("interlinkSuggestions(groc, MODIFIED_DESC)"), repository.operations)
    }

    @Test
    fun interlinkSuggestionsPassesAnInvalidQueryThrough() {
        repository.interlinkResult = NoteQueryResult.InvalidQuery
        val streams = NoteEditorStreams(repository, CoroutineScope(SupervisorJob()))

        assertSame(NoteQueryResult.InvalidQuery, streams.interlinkSuggestions("%", SortOrder.CONTENT_ASC))
    }

    @Test
    fun cancelInterlinkSuggestionsCancelsInFlightQueryAndReturnsNull() {
        val started = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        repository.onInterlinkStarted = { started.countDown() }
        repository.onInterlinkCancelled = { cancelled.set(true) }
        repository.interlinkGate = CompletableDeferred()
        val streams = NoteEditorStreams(repository, CoroutineScope(SupervisorJob()))
        val result = AtomicReference<NoteQueryResult?>(NoteQueryResult.InvalidQuery)

        val worker = thread {
            result.set(streams.interlinkSuggestions("groc", SortOrder.MODIFIED_DESC))
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        streams.cancelInterlinkSuggestions()
        worker.join(5_000)

        assertFalse(worker.isAlive)
        assertTrue(cancelled.get())
        assertNull(result.get())
    }

    @Test
    fun cancellingScopeCancelsInFlightInterlinkSuggestionsAndReturnsNull() {
        val started = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        repository.onInterlinkStarted = { started.countDown() }
        repository.onInterlinkCancelled = { cancelled.set(true) }
        repository.interlinkGate = CompletableDeferred()
        val scope = CoroutineScope(SupervisorJob())
        val streams = NoteEditorStreams(repository, scope)
        val result = AtomicReference<NoteQueryResult?>(NoteQueryResult.InvalidQuery)

        val worker = thread {
            result.set(streams.interlinkSuggestions("groc", SortOrder.MODIFIED_DESC))
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        scope.cancel()
        worker.join(5_000)

        assertFalse(worker.isAlive)
        assertTrue(cancelled.get())
        assertNull(result.get())
    }

    @Test
    fun interlinkSuggestionsCancelsSupersededInFlightQuery() {
        val firstStarted = CountDownLatch(1)
        val firstCancelled = AtomicBoolean(false)
        val firstGate = CompletableDeferred<Unit>()
        val secondResult = NoteQueryResult.Notes(mock(), null)
        var calls = 0
        repository.interlinkHandler = { filter, _ ->
            calls++
            if (filter == "first") {
                firstStarted.countDown()
                try {
                    firstGate.await()
                } catch (e: CancellationException) {
                    firstCancelled.set(true)
                    throw e
                }
                NoteQueryResult.InvalidQuery
            } else {
                secondResult
            }
        }
        val streams = NoteEditorStreams(repository, CoroutineScope(SupervisorJob()))
        val firstResult = AtomicReference<NoteQueryResult?>(NoteQueryResult.InvalidQuery)

        val firstWorker = thread {
            firstResult.set(streams.interlinkSuggestions("first", SortOrder.MODIFIED_DESC))
        }
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

        val second = streams.interlinkSuggestions("second", SortOrder.MODIFIED_DESC)
        firstWorker.join(5_000)

        assertFalse(firstWorker.isAlive)
        assertTrue(firstCancelled.get())
        assertNull(firstResult.get())
        assertSame(secondResult, second)
        assertEquals(2, calls)
    }

    @Test
    fun interlinkSuggestionsReturnsNullImmediatelyWhenScopeAlreadyCancelled() {
        val scope = CoroutineScope(SupervisorJob())
        scope.cancel()
        val streams = NoteEditorStreams(repository, scope)

        val result = streams.interlinkSuggestions("groc", SortOrder.MODIFIED_DESC)

        assertNull(result)
        assertTrue(repository.operations.isEmpty())
    }

    @Test
    fun aRemoteModifyForTheCurrentKeyDeliversTheRefreshedNote() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "a"))
        runCurrent()

        assertEquals(listOf("modified:a"), listener.events)
        assertEquals(listOf("a"), repository.lookups)
    }

    // Two-pane tablet: another note was opened while the refreshed copy was being read.
    @Test
    fun aRemoteModifyIsDroppedWhenAnotherNoteOpenedDuringTheRead() = runTest {
        repository.notes["a"] = Note("a")
        repository.getNoteGate = CompletableDeferred()
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "a"))
        runCurrent()
        listener.currentKey = "b"
        repository.getNoteGate?.complete(Unit)
        runCurrent()

        assertEquals(listOf("a"), repository.lookups)
        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun aRemoteModifyForAnotherKeyIsIgnored() = runTest {
        repository.notes["b"] = Note("b")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "b"))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun aRemoteModifyNeverMatchesWhenNoNoteIsOpen() = runTest {
        // Legacy compared through the held note and a null key could never match; the keyless
        // flow must not let null == null pair a keyless change with a note-less editor.
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener()

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, null))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun aRemoteModifyWhoseNoteVanishedIsSwallowed() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "a"))
        runCurrent()

        assertEquals(listOf("a"), repository.lookups)
        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun nonModifyNetworkChangesAreIgnored() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INSERT, "a"))
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INDEX, null))
        runCurrent()

        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun aSavedChangeDeliversTheReReadNote() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a"), listener.events)
        assertEquals(listOf("a"), repository.lookups)
    }

    @Test
    fun aSavedChangeForANonOpenKeySkipsGetNoteLookupAndCallback() = runTest {
        repository.notes["b"] = Note("b")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("b"))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun aSavedChangeWhenNoNoteIsOpenSkipsGetNoteLookupAndCallback() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener()

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun aSavedChangeForAVanishedNoteDeliversNothing() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "gone" }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("gone"))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertEquals(listOf("gone"), repository.lookups)
    }

    @Test
    fun deletedChangesAreIgnored() = runTest {
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener()

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Deleted("a"))
        runCurrent()

        assertTrue(listener.events.isEmpty())
        assertTrue(repository.lookups.isEmpty())
    }

    @Test
    fun aSavedCallbackCanTearDownTheCollectionLikeTheSaveWhilePausedRemoval() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }
        listener.onSaved = { streams.stopChangeCollection() }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a"), listener.events)
    }

    @Test
    fun statementsAfterAStopInsideTheSavedCallbackStillRun() = runTest {
        // The fragment's save-while-paused teardown removes its before-update listener and
        // writes an AppLog line AFTER calling stopChangeCollection from inside the callback;
        // the cancel must be cooperative enough for those statements to execute.
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }
        listener.onSaved = {
            streams.stopChangeCollection()
            listener.events.add("after-stop")
        }

        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a", "after-stop"), listener.events)
    }

    @Test
    fun startChangeCollectionIsIdempotentWhileRunning() = runTest {
        // The legacy counterpart was an addListener on every onResume that the bucket's
        // listener Set deduplicated; a second start must not double-deliver.
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a"), listener.events)
    }

    @Test
    fun theChangeCollectionRestartsAfterAStop() = runTest {
        repository.notes["a"] = Note("a")
        val streams = NoteEditorStreams(repository, backgroundScope)
        val listener = RecordingChangeListener().apply { currentKey = "a" }

        streams.startChangeCollection(listener)
        runCurrent()
        streams.stopChangeCollection()
        runCurrent()
        streams.startChangeCollection(listener)
        runCurrent()
        repository.changes.emit(NoteChange.Saved("a"))
        runCurrent()

        assertEquals(listOf("saved:a"), listener.events)
    }

    @Test
    fun computeLinksDispatchesOnDefaultDispatcherAndDeliversMatches() = runTest {
        val defaultDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler))
        val streams = NoteEditorStreams(
            repository,
            backgroundScope,
            defaultDispatcher = defaultDispatcher
        )
        val expected = listOf(SimplenoteLinkify.LinkMatch(0, 19, "https://example.com"))
        val received = mutableListOf<List<SimplenoteLinkify.LinkMatch>>()

        streams.computeLinks("https://example.com", 1, { _, _ -> expected }) { matches ->
            received.add(matches)
        }
        runCurrent()

        assertTrue(defaultDispatcher.dispatched)
        assertEquals(listOf(expected), received)
    }

    @Test
    fun computeLinksCancelsPriorInFlightJobBeforeLaunchingNewOne() = runTest {
        val defaultDispatcher = StandardTestDispatcher(testScheduler)
        val streams = NoteEditorStreams(
            repository,
            backgroundScope,
            defaultDispatcher = defaultDispatcher
        )
        val firstResult = listOf(SimplenoteLinkify.LinkMatch(0, 5, "https://first.example"))
        val secondResult = listOf(SimplenoteLinkify.LinkMatch(0, 6, "https://second.example"))
        val received = mutableListOf<List<SimplenoteLinkify.LinkMatch>>()

        val firstJob = streams.computeLinks("first", 1, { _, _ -> firstResult }) { matches ->
            received.add(matches)
        }
        val secondJob = streams.computeLinks("second", 1, { _, _ -> secondResult }) { matches ->
            received.add(matches)
        }
        runCurrent()

        assertTrue(firstJob.isCancelled)
        assertTrue(secondJob.isCompleted)
        assertEquals(listOf(secondResult), received)
    }

    @Test
    fun cancelLinkifyCancelsInFlightComputationAndSuppressesCallback() = runTest {
        val defaultDispatcher = StandardTestDispatcher(testScheduler)
        val streams = NoteEditorStreams(
            repository,
            backgroundScope,
            defaultDispatcher = defaultDispatcher
        )
        val received = mutableListOf<List<SimplenoteLinkify.LinkMatch>>()

        val job = streams.computeLinks(
            "https://example.com",
            1,
            { _, _ -> listOf(SimplenoteLinkify.LinkMatch(0, 19, "https://example.com")) }
        ) { matches ->
            received.add(matches)
        }
        streams.cancelLinkify()
        runCurrent()

        assertTrue(job.isCancelled)
        assertTrue(received.isEmpty())
    }

    private class RecordingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var dispatched = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatched = true
            delegate.dispatch(context, block)
        }
    }

    private class RecordingChangeListener : NoteEditorStreams.ChangeListener {
        var currentKey: String? = null
        var onSaved: (Note) -> Unit = {}
        val events = mutableListOf<String>()

        override fun currentNoteKey(): String? = currentKey

        override fun onNoteModifiedRemotely(refreshed: Note) {
            events.add("modified:" + refreshed.simperiumKey)
        }

        override fun onNoteSaved(note: Note) {
            events.add("saved:" + note.simperiumKey)
            onSaved(note)
        }
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()
        val lookups = mutableListOf<String>()
        val operations = mutableListOf<String>()
        var onOperation: (String) -> Unit = {}
        var getNoteGate: CompletableDeferred<Unit>? = null
        var revisionsResult: RevisionsResult = RevisionsResult.Failure
        var references: List<NoteReference> = emptyList()
        var interlinkResult: NoteQueryResult = NoteQueryResult.InvalidQuery
        var interlinkGate: CompletableDeferred<Unit>? = null
        var onInterlinkStarted: () -> Unit = {}
        var onInterlinkCancelled: () -> Unit = {}
        var interlinkHandler: (suspend (String, SortOrder) -> NoteQueryResult)? = null

        private fun record(operation: String) {
            operations.add(operation)
            onOperation(operation)
        }

        override suspend fun getNote(key: String): Note? {
            lookups.add(key)
            getNoteGate?.await()
            return notes[key]
        }

        override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> {
            record("setPinned($keys, $pinned)")
            return keys.mapNotNull { notes[it] }
        }

        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? {
            record("setPreviewEnabled($key, $enabled)")
            return notes[key]
        }

        override suspend fun setPublished(key: String, published: Boolean): Note? {
            record("setPublished($key, $published)")
            return notes[key]
        }

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
            record("setTrashed($keys, $trashed)")
            return keys.mapNotNull { notes[it] }
        }

        override suspend fun permanentlyDelete(key: String) {
            record("permanentlyDelete($key)")
        }

        override suspend fun getRevisions(key: String, max: Int): RevisionsResult {
            record("getRevisions($key, $max)")
            return revisionsResult
        }

        override suspend fun referencesTo(key: String): List<NoteReference> {
            record("referencesTo($key)")
            return references
        }

        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult {
            record("interlinkSuggestions($titleFilter, $sort)")
            interlinkHandler?.let { return it(titleFilter, sort) }
            onInterlinkStarted()
            try {
                interlinkGate?.await()
            } catch (e: CancellationException) {
                onInterlinkCancelled()
                throw e
            }
            return interlinkResult
        }

        override fun noteChanges(): Flow<NoteChange> = changes

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult =
            error("unused in these tests")

        override suspend fun createNote(content: String, key: String?): Note =
            error("unused in these tests")

        override suspend fun saveNote(note: Note) = error("unused in these tests")

        override suspend fun emptyTrash() = error("unused in these tests")

        override suspend fun trashedNoteCount(): Int = error("unused in these tests")

        override suspend fun hasUnsyncedNotes(): Boolean = error("unused in these tests")

        override suspend fun allNotesForExport(): List<Note> = error("unused in these tests")

        override fun noteForImport(content: String): Note = error("unused in these tests")

        override fun noteForImport(exportedJson: JSONObject): Note = error("unused in these tests")

        override fun saveImportedNote(note: Note) = error("unused in these tests")
    }
}
