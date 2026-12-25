package com.automattic.simplenote

import androidx.arch.core.util.Function
import androidx.core.util.Consumer
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The coroutine seam between PreferencesFragment and [NotesRepository]: the logout unsynced-notes
 * check that LogOutTask ran on an AsyncTask, and the export/import I/O that ran synchronously
 * on Main. The unsynced-notes result dies with the scope the way the legacy WeakReference guard
 * dropped work for a dead fragment; the export and import work run under [NonCancellable]
 * because the legacy operation could never be lost once the user had picked a file — only its toast
 * is lifecycle-bound. Both fail closed: a failed check reports unsynced notes so the user still gets
 * the warning, and failed exports/imports report failure through the toast.
 */
object PreferencesStreams {

    private val importRunning = AtomicBoolean(false)

    /**
     * True from the moment [importNotes] accepts an import until that import ends or fails. It lives here rather
     * than in PreferencesFragment because Settings can be closed and reopened while the import keeps saving notes,
     * and logging out then would empty the store under it.
     */
    @JvmStatic
    val isImportRunning: Boolean
        get() = importRunning.get()

    private val runningExports = AtomicInteger()

    /** True while an export reads the store. Logging out then would empty it and leave the file short. */
    @JvmStatic
    val isExportRunning: Boolean
        get() = runningExports.get() > 0

    sealed interface ImportResult {
        data object Success : ImportResult
        data class Failure(
            val reason: Importer.FailureReason,
            val message: String? = null,
        ) : ImportResult
    }

    /** Returns [inFlight] untouched while it is still active, so a repeated logout tap runs one check. */
    @JvmStatic
    fun hasUnsyncedNotes(
        scope: CoroutineScope,
        repository: NotesRepository,
        inFlight: Job?,
        onResult: Consumer<Boolean>,
    ): Job {
        if (inFlight?.isActive == true) {
            return inFlight
        }
        return scope.launch {
            val hasUnsyncedNotes = try {
                repository.hasUnsyncedNotes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                true
            }
            onResult.accept(hasUnsyncedNotes)
        }
    }

    /**
     * [export] streams notes off Main under [NonCancellable] and must not touch fragment lifecycle; it returns write
     * success. [onFinished] gets the result on the scope's thread also when the scope was cancelled meanwhile,
     * [onToast] only on a live scope.
     */
    @JvmOverloads
    fun exportNotes(
        scope: CoroutineScope,
        export: suspend () -> Boolean,
        onToast: Consumer<Boolean>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onFinished: Consumer<Boolean> = Consumer {},
    ) {
        scope.launch {
            runningExports.incrementAndGet()
            withContext(NonCancellable) {
                val success = withContext(ioDispatcher) {
                    try {
                        export()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    } finally {
                        runningExports.decrementAndGet()
                    }
                }
                onFinished.accept(success)
                if (this@launch.isActive) {
                    onToast.accept(success)
                }
            }
        }
    }

    /**
     * [write] runs off Main and must not touch fragment lifecycle; it returns write success. [onFinished] gets the
     * result on the scope's thread also when the scope was cancelled meanwhile, [onToast] only on a live scope.
     */
    @JvmStatic
    @JvmOverloads
    fun exportNotes(
        scope: CoroutineScope,
        repository: NotesRepository,
        write: Function<List<Note>, Boolean>,
        onToast: Consumer<Boolean>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onFinished: Consumer<Boolean> = Consumer {},
    ) {
        exportNotes(
            scope = scope,
            export = { write.apply(repository.allNotesForExport()) },
            onToast = onToast,
            ioDispatcher = ioDispatcher,
            onFinished = onFinished,
        )
    }

    /**
     * Returns [inFlight] untouched while it is still active, and null while an import started anywhere else is
     * running, so overlapping imports do not run. [isImportRunning] stays set until the returned job completes.
     * [import] runs off Main under [NonCancellable] and must not touch fragment lifecycle. [onFinished] gets the
     * result on that same thread and [onResult] on the scope's thread, both also when the scope was cancelled
     * meanwhile.
     */
    @JvmOverloads
    fun importNotes(
        scope: CoroutineScope,
        inFlight: Job?,
        import: suspend () -> Unit,
        onResult: Consumer<ImportResult>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onFinished: Consumer<ImportResult> = Consumer {},
    ): Job? {
        if (inFlight?.isActive == true) {
            return inFlight
        }
        if (!importRunning.compareAndSet(false, true)) {
            return null
        }
        val job = scope.launch {
            withContext(NonCancellable) {
                val result = withContext(ioDispatcher) {
                    val finished: ImportResult = try {
                        import()
                        ImportResult.Success
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Importer.ImportException) {
                        ImportResult.Failure(e.reason, e.message)
                    } catch (e: Exception) {
                        ImportResult.Failure(Importer.FailureReason.FileError, e.message)
                    }
                    onFinished.accept(finished)
                    finished
                }
                onResult.accept(result)
            }
        }
        // Also runs for a job whose scope was cancelled before it started.
        job.invokeOnCompletion { importRunning.set(false) }
        return job
    }
}
