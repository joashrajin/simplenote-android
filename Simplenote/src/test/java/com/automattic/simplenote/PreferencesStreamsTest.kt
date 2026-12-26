package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock

/**
 * The LogOutTask and export-scan replacement semantics: results deliver through the given
 * lifecycle scope and die with it, the way the legacy WeakReference guards dropped work for a
 * dead fragment.
 */
@ExperimentalCoroutinesApi
class PreferencesStreamsTest {

    @Test
    fun hasUnsyncedNotesDeliversTheRepositoryAnswer() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn true
        }
        val received = mutableListOf<Boolean>()

        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        runCurrent()

        assertEquals(listOf(true), received)
    }

    @Test
    fun hasUnsyncedNotesIsDroppedWithACancelledScope() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doReturn true
        }
        val received = mutableListOf<Boolean>()

        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        backgroundScope.cancel()
        runCurrent()

        assertTrue(received.isEmpty())
    }

    @Test
    fun hasUnsyncedNotesFailsClosedWhenTheRepositoryThrows() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doThrow IllegalStateException("cursor closed")
        }
        val received = mutableListOf<Boolean>()

        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        runCurrent()

        assertEquals(listOf(true), received)
    }

    @Test
    fun hasUnsyncedNotesDeliversNothingWhenTheCheckIsCancelled() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doThrow CancellationException("scope cancelled")
        }
        val received = mutableListOf<Boolean>()

        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        runCurrent()

        assertTrue(received.isEmpty())
    }

    @Test
    fun aSecondCheckWhileOneIsInFlightIsIgnored() = runTest {
        val gate = CompletableDeferred<Unit>()
        var queries = 0
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doSuspendableAnswer {
                queries++
                gate.await()
                true
            }
        }
        val received = mutableListOf<Boolean>()

        val first = PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        runCurrent()
        val second = PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, first) { received.add(it) }
        gate.complete(Unit)
        runCurrent()

        assertSame(first, second)
        assertEquals(1, queries)
        assertEquals(listOf(true), received)
    }

    @Test
    fun aCheckRunsAgainOnceThePreviousOneFinishedOrFailed() = runTest {
        var queries = 0
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doSuspendableAnswer {
                if (queries++ == 0) throw IllegalStateException("cursor closed") else false
            }
        }
        val received = mutableListOf<Boolean>()

        val failed = PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, null) { received.add(it) }
        runCurrent()
        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, failed) { received.add(it) }
        runCurrent()

        assertEquals(listOf(true, false), received)
    }

    @Test
    fun aCheckRunsAgainOnceTheViewScopeOfThePreviousOneDied() = runTest {
        val viewScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val gate = CompletableDeferred<Unit>()
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doSuspendableAnswer {
                gate.await()
                true
            }
        }
        val received = mutableListOf<String>()

        val stale = PreferencesStreams.hasUnsyncedNotes(viewScope, repository, null) { received.add("stale") }
        viewScope.cancel()
        PreferencesStreams.hasUnsyncedNotes(backgroundScope, repository, stale) { received.add("fresh") }
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf("fresh"), received)
    }

    @Test
    fun exportNotesWritesTheRepositoryListAndToastsTheWriteResult() = runTest {
        val notes = listOf(Note("a"), Note("b"))
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doReturn notes
        }
        val written = mutableListOf<List<Note>>()
        val toasts = mutableListOf<PreferencesStreams.ExportResult>()

        PreferencesStreams.exportNotes(
            backgroundScope,
            repository,
            { list ->
                written.add(list)
                null
            },
            { toasts.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertEquals(listOf(notes), written)
        assertEquals(listOf(PreferencesStreams.ExportResult.Failure), toasts)
    }

    @Test
    fun anExportAlreadyStartedSurvivesCancellationAndStillReportsItsResult() = runTest {
        // The legacy export wrote synchronously once the user picked a file; a fragment dying
        // mid-export must still produce the file and report the result.
        val scopeDispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + scopeDispatcher)
        val gate = CompletableDeferred<Unit>()
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                gate.await()
                emptyList()
            }
        }
        var wrote = false
        var toasted = false
        val results = mutableListOf<PreferencesStreams.ExportResult>()

        PreferencesStreams.exportNotes(
            scope,
            repository,
            {
                wrote = true
                4
            },
            { toasted = true },
            StandardTestDispatcher(testScheduler),
            onFinished = { results.add(it) },
        )
        scope.cancel()
        gate.complete(Unit)
        runCurrent()

        assertTrue(wrote)
        assertFalse(toasted)
        assertEquals(listOf(PreferencesStreams.ExportResult.Success(4)), results)
    }

    @Test
    fun exportNotesToastsFailureWhenTheRepositoryThrows() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doThrow IllegalStateException("cursor closed")
        }
        var wrote = false
        val toasts = mutableListOf<PreferencesStreams.ExportResult>()

        PreferencesStreams.exportNotes(
            backgroundScope,
            repository,
            {
                wrote = true
                1
            },
            { toasts.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertFalse(wrote)
        assertEquals(listOf(PreferencesStreams.ExportResult.Failure), toasts)
    }

    @Test
    fun exportNotesToastsFailureWhenTheWriteThrows() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doReturn listOf(Note("a"))
        }
        val toasts = mutableListOf<PreferencesStreams.ExportResult>()

        PreferencesStreams.exportNotes(
            backgroundScope,
            repository,
            { throw IllegalStateException("provider gone") },
            { toasts.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertEquals(listOf(PreferencesStreams.ExportResult.Failure), toasts)
    }

    @Test
    fun exportNotesEndsWithoutAToastWhenTheWriteIsCancelled() = runTest {
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doReturn listOf(Note("a"))
        }
        val toasts = mutableListOf<PreferencesStreams.ExportResult>()

        PreferencesStreams.exportNotes(
            backgroundScope,
            repository,
            { throw CancellationException("write cancelled") },
            { toasts.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertEquals(emptyList<PreferencesStreams.ExportResult>(), toasts)
    }

    @Test
    fun exportStateTransitionsFromIdleToRunningAndBackToIdle() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repository = mock<NotesRepository> {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                gate.await()
                listOf(Note("a"))
            }
        }
        assertEquals(PreferencesStreams.TransferState.Idle, PreferencesStreams.exportState.value)

        PreferencesStreams.exportNotes(
            backgroundScope,
            repository,
            { notes -> notes.size },
            { },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertEquals(PreferencesStreams.TransferState.Running, PreferencesStreams.exportState.value)

        gate.complete(Unit)
        runCurrent()
        assertEquals(PreferencesStreams.TransferState.Idle, PreferencesStreams.exportState.value)
    }

    @Test
    fun importNotesDeliversSuccessOnTheScopeDispatcher() = runTest {
        val results = mutableListOf<PreferencesStreams.ImportResult>()
        var imported = false

        PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                imported = true
                3
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertTrue(imported)
        assertEquals(listOf(PreferencesStreams.ImportResult.Success(3)), results)
    }

    @Test
    fun importNotesMapsEachFailureReason() = runTest {
        val reasons = listOf(
            Importer.FailureReason.FileError,
            Importer.FailureReason.ParseError,
            Importer.FailureReason.UnknownExportType,
        )

        reasons.forEach { reason ->
            val results = mutableListOf<PreferencesStreams.ImportResult>()

            PreferencesStreams.importNotes(
                backgroundScope,
                null,
                { throw Importer.ImportException(reason) },
                { results.add(it) },
                StandardTestDispatcher(testScheduler),
            )
            runCurrent()

            assertEquals(listOf(PreferencesStreams.ImportResult.Failure(reason)), results)
        }
    }

    @Test
    fun anImportAlreadyStartedSurvivesCancellationAndStillDeliversItsResult() = runTest {
        val scopeDispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + scopeDispatcher)
        val gate = CompletableDeferred<Unit>()
        var completed = false
        var callbackInvoked = false

        PreferencesStreams.importNotes(
            scope,
            null,
            {
                gate.await()
                completed = true
                1
            },
            { callbackInvoked = true },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        scope.cancel()
        gate.complete(Unit)
        runCurrent()

        assertTrue(completed)
        assertTrue(callbackInvoked)
    }

    @Test
    fun aSecondImportWhileOneIsInFlightIsIgnored() = runTest {
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        val results = mutableListOf<PreferencesStreams.ImportResult>()

        val first = PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                runs++
                gate.await()
                1
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        val second = PreferencesStreams.importNotes(
            backgroundScope,
            first,
            {
                runs++
                1
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        gate.complete(Unit)
        runCurrent()

        assertSame(first, second)
        assertEquals(1, runs)
        assertEquals(listOf(PreferencesStreams.ImportResult.Success(1)), results)
    }

    @Test
    fun anImportRunsAgainOnceThePreviousOneFinishedOrFailed() = runTest {
        var runs = 0
        val results = mutableListOf<PreferencesStreams.ImportResult>()

        val failed = PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                if (runs++ == 0) {
                    throw Importer.ImportException(Importer.FailureReason.ParseError)
                }
                1
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        PreferencesStreams.importNotes(
            backgroundScope,
            failed,
            {
                runs++
                2
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertEquals(2, runs)
        assertEquals(
            listOf(
                PreferencesStreams.ImportResult.Failure(Importer.FailureReason.ParseError),
                PreferencesStreams.ImportResult.Success(2),
            ),
            results,
        )
    }

    @Test
    fun importNotesEndsWithoutACallbackWhenCancelled() = runTest {
        val results = mutableListOf<PreferencesStreams.ImportResult>()

        PreferencesStreams.importNotes(
            backgroundScope,
            null,
            { throw CancellationException("import cancelled") },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertTrue(results.isEmpty())
    }

    @Test
    fun isImportRunningStaysSetUntilTheImportEnds() = runTest {
        val gate = CompletableDeferred<Unit>()

        PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                gate.await()
                1
            },
            { },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertTrue(PreferencesStreams.isImportRunning)
        assertEquals(PreferencesStreams.TransferState.Running, PreferencesStreams.importState.value)

        gate.complete(Unit)
        runCurrent()
        assertFalse(PreferencesStreams.isImportRunning)
        assertEquals(PreferencesStreams.TransferState.Idle, PreferencesStreams.importState.value)
    }

    @Test
    fun isImportRunningIsClearedWhenTheImportFails() = runTest {
        PreferencesStreams.importNotes(
            backgroundScope,
            null,
            { throw Importer.ImportException(Importer.FailureReason.ParseError) },
            { },
            StandardTestDispatcher(testScheduler),
        )
        assertTrue(PreferencesStreams.isImportRunning)
        assertEquals(PreferencesStreams.TransferState.Running, PreferencesStreams.importState.value)
        runCurrent()

        assertFalse(PreferencesStreams.isImportRunning)
        assertEquals(PreferencesStreams.TransferState.Idle, PreferencesStreams.importState.value)
    }

    @Test
    fun anImportStartedFromAnotherScreenBlocksANewOneUntilItEnds() = runTest {
        val gate = CompletableDeferred<Unit>()
        var runs = 0

        PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                runs++
                gate.await()
                1
            },
            { },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        val blocked = PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                runs++
                1
            },
            { },
            StandardTestDispatcher(testScheduler),
        )
        gate.complete(Unit)
        runCurrent()
        val next = PreferencesStreams.importNotes(
            backgroundScope,
            null,
            {
                runs++
                1
            },
            { },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertNull(blocked)
        assertNotNull(next)
        assertEquals(2, runs)
    }

    @Test
    fun isImportRunningIsClearedWhenTheScopeWasCancelledBeforeTheImportStarted() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scope.cancel()
        var imported = false

        PreferencesStreams.importNotes(
            scope,
            null,
            {
                imported = true
                1
            },
            { },
            StandardTestDispatcher(testScheduler),
        )
        runCurrent()

        assertFalse(imported)
        assertFalse(PreferencesStreams.isImportRunning)
        assertEquals(PreferencesStreams.TransferState.Idle, PreferencesStreams.importState.value)
    }

    @Test
    fun bothCallbacksGetTheResultEvenWhenTheScopeWasCancelledDuringTheImport() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val gate = CompletableDeferred<Unit>()
        val finished = mutableListOf<PreferencesStreams.ImportResult>()
        val results = mutableListOf<PreferencesStreams.ImportResult>()

        PreferencesStreams.importNotes(
            scope,
            null,
            {
                gate.await()
                5
            },
            { results.add(it) },
            StandardTestDispatcher(testScheduler),
            { finished.add(it) },
        )
        runCurrent()
        scope.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(PreferencesStreams.ImportResult.Success(5)), finished)
        assertEquals(listOf(PreferencesStreams.ImportResult.Success(5)), results)
    }

    // A scan's failure wins over the cancellation, so the scope has to be asked.
    @Test
    fun hasUnsyncedNotesDeliversNothingWhenTheCheckFailsAfterTheScopeIsGone() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repository = mock<NotesRepository> {
            onBlocking { hasUnsyncedNotes() } doSuspendableAnswer {
                scope.cancel()
                throw IllegalStateException("cursor closed")
            }
        }
        val received = mutableListOf<Boolean>()

        PreferencesStreams.hasUnsyncedNotes(scope, repository, null) { received.add(it) }
        runCurrent()

        assertTrue(received.isEmpty())
    }
}
