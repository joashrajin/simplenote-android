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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    sealed interface TransferState {
        data object Idle : TransferState
        data object Running : TransferState
    }

    private val importRunning = AtomicBoolean(false)
    private val _importState = MutableStateFlow<TransferState>(TransferState.Idle)

    /** Observable import transfer state for Settings UI (View and Compose). */
    val importState: StateFlow<TransferState> = _importState.asStateFlow()

    /**
     * True from the moment [importNotes] accepts an import until that import ends or fails. It lives here rather
     * than in PreferencesFragment because Settings can be closed and reopened while the import keeps saving notes,
     * and logging out then would empty the store under it.
     */
    @JvmStatic
    val isImportRunning: Boolean
        get() = importRunning.get()

    private val runningExports = AtomicInteger()
    private val _exportState = MutableStateFlow<TransferState>(TransferState.Idle)

    /** Observable export transfer state for Settings UI (View and Compose). */
    val exportState: StateFlow<TransferState> = _exportState.asStateFlow()

    /** True while an export reads the store. Logging out then would empty it and leave the file short. */
    @JvmStatic
    val isExportRunning: Boolean
        get() = runningExports.get() > 0

    sealed interface ImportResult {
        data class Success(val noteCount: Int) : ImportResult
        data class Failure(
            val reason: Importer.FailureReason,
            val message: String? = null,
        ) : ImportResult
    }

    sealed interface ExportResult {
        data class Success(val noteCount: Int) : ExportResult
        data object Failure : ExportResult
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
            // A check that failed is delivered even to a scope that was cancelled, with its screen gone.
            ensureActive()
            onResult.accept(hasUnsyncedNotes)
        }
    }

    /**
     * [export] runs off Main and must not touch fragment lifecycle; it returns the exported note count on success or
     * null on failure. [onFinished] gets the result on the scope's thread also when the scope was cancelled meanwhile,
     * [onToast] only on a live scope.
     */
    @JvmOverloads
    fun exportNotes(
        scope: CoroutineScope,
        export: suspend () -> Int?,
        onToast: Consumer<ExportResult>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onFinished: Consumer<ExportResult> = Consumer {},
    ) {
        scope.launch {
            runningExports.incrementAndGet()
            _exportState.value = TransferState.Running
            withContext(NonCancellable) {
                val result = withContext(ioDispatcher) {
                    try {
                        val exportedCount = export()
                        if (exportedCount != null) {
                            ExportResult.Success(exportedCount)
                        } else {
                            ExportResult.Failure
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ExportResult.Failure
                    } finally {
                        if (runningExports.decrementAndGet() == 0) {
                            _exportState.value = TransferState.Idle
                        }
                    }
                }
                onFinished.accept(result)
                if (this@launch.isActive) {
                    onToast.accept(result)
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
        write: Function<List<Note>, Int?>,
        onToast: Consumer<ExportResult>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        onFinished: Consumer<ExportResult> = Consumer {},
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
        import: suspend () -> Int,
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
        _importState.value = TransferState.Running
        val job = scope.launch {
            withContext(NonCancellable) {
                val result = withContext(ioDispatcher) {
                    val finished: ImportResult = try {
                        ImportResult.Success(import())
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
        job.invokeOnCompletion {
            importRunning.set(false)
            _importState.value = TransferState.Idle
        }
        return job
    }
}
