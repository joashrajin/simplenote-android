package com.simperium.android

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.utils.AppLog
import com.simperium.client.Bucket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the database small, while the app is hidden. Each part holds the database until it is done, so reads and saves
 * wait for it, the main thread's reads too. No part starts once the app is back, a save waits or a logout runs, and
 * coming back also stops the tidying.
 */
@Singleton
class DatabaseMaintenance internal constructor(
    private val database: () -> SQLiteDatabase,
    private val isSaving: () -> Boolean,
    private val isLoggingOut: () -> Boolean,
    private val freeBytes: (File) -> Long,
    dispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(
        client: GuardedAndroidClient,
        notes: Bucket<Note>,
        backgroundWrites: BackgroundWrites,
        @IoDispatcher dispatcher: CoroutineDispatcher,
    ) : this(
        { client.database },
        notes::hasUnstoredChanges,
        { backgroundWrites.isDiscarding },
        { it.usableSpace },
        dispatcher,
    )

    private class Part(
        val name: String,
        val isDue: (SQLiteDatabase) -> Boolean,
        val run: (SQLiteDatabase, CancellationSignal) -> Unit,
    )

    private var isTextIndexTidied = false

    private val parts = listOf(
        Part("tidying the text index", ::isTextIndexPiledUp, ::tidyTextIndex),
    ) + UNUSED_INDEXES.map { name ->
        // The smaller one goes first, and frees room for the other's journal.
        Part("emptying $name", { !it.isStub(name) }, { database, _ -> database.replaceByStub(name) })
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val isRunning = AtomicBoolean()

    // Only the main thread touches them.
    private var currentHide: CancellationSignal? = null
    private var wasShown = false

    /** Returns the signal of this time the app is hidden, which [run] takes. It is cancelled once that is over. */
    fun onHidden(): CancellationSignal {
        currentHide?.cancel()
        return CancellationSignal().also { currentHide = it }
    }

    fun onShown() {
        wasShown = true
        currentHide?.cancel()
    }

    /**
     * As [onHidden], for the end of a sync in a process that only runs in the background, which is never hidden.
     * Null once a screen was shown, as hiding it takes care of the database then.
     */
    fun onSyncedUnseen(): CancellationSignal? = if (wasShown) null else onHidden()

    fun run(hide: CancellationSignal) = run(hide) {}

    /** Does what is due, unless [hide] is over or something is already being done, and calls [onEnd] either way. */
    fun run(hide: CancellationSignal, onEnd: () -> Unit) {
        // Before the flag, so that the run of an earlier hide can't keep out the run of this one.
        if (hide.isCanceled || !isRunning.compareAndSet(false, true)) {
            onEnd()
            return
        }
        scope.launch {
            try {
                runDueParts(hide)
            } finally {
                isRunning.set(false)
                onEnd()
            }
        }
    }

    private fun mayRun(hide: CancellationSignal) = !hide.isCanceled && !isSaving() && !isLoggingOut()

    private fun runDueParts(hide: CancellationSignal) {
        for (part in parts) {
            if (!mayRun(hide)) {
                return
            }
            if (!fileUse.tryAcquire()) {
                log("a backup is reading the database")
                return
            }
            try {
                run(part, database(), hide)
            } catch (exception: OperationCanceledException) {
                log("${part.name} cancelled")
                return
            } catch (exception: SQLiteException) {
                log("${part.name} failed: ${exception.javaClass.simpleName}")
                return
            } finally {
                fileUse.release()
            }
        }
    }

    private fun run(part: Part, database: SQLiteDatabase, hide: CancellationSignal) {
        if (!part.isDue(database)) {
            return
        }
        val file = File(database.path)
        val size = file.length()
        if (size > MAX_FILE_BYTES) {
            log("the database is too large for ${part.name}, $size bytes")
            return
        }
        // Well over what a part can use: the journal took up to a quarter of the file, and tidying also writes a copy
        // of the text index.
        if (freeBytes(file.absoluteFile.parentFile!!) < size) {
            log("too little storage for ${part.name}, $size bytes")
            return
        }
        val start = SystemClock.elapsedRealtime()
        part.run(database, hide)
        database.checkpointIfWriteAhead()
        log("${part.name}, $size -> ${file.length()} bytes in ${SystemClock.elapsedRealtime() - start} ms")
    }

    private fun log(message: String) = AppLog.add(AppLog.Type.SYNC, "Database maintenance: $message")

    // In write-ahead mode the file only shrinks, and the log beside it is only emptied, by a checkpoint.
    private fun SQLiteDatabase.checkpointIfWriteAhead() {
        val mode = rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (mode.equals("wal", ignoreCase = true)) {
            rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
    }

    // Every start reindexes every note, which adds to the text index until SQLite merges it much later. More than one
    // segment at this level means hundreds of texts were written again since it was last tidied.
    private fun isTextIndexPiledUp(database: SQLiteDatabase): Boolean = !isTextIndexTidied &&
        database.rawQuery("SELECT count(*) FROM $FULL_TEXT_TABLE_SEGMENTS WHERE level >= 2", null).use {
            it.moveToFirst() && it.getInt(0) > 1
        }

    // As a query, which unlike execSQL can be cancelled. A run that is cancelled late may have stored its work, which
    // the check of the segments then sees.
    private fun tidyTextIndex(database: SQLiteDatabase, hide: CancellationSignal) {
        val optimize = "INSERT INTO $FULL_TEXT_TABLE($FULL_TEXT_TABLE) VALUES('optimize')"
        database.rawQuery(optimize, null, hide).use { it.moveToFirst() }
        // Not while the reindex of this start goes on: what it still writes piles up again.
        isTextIndexTidied = !database.isReindexing()
    }

    private fun SQLiteDatabase.isReindexing() = rawQuery(
        "SELECT 1 FROM ${PersistentStore.REINDEX_QUEUE_TABLE} WHERE bucket = ? LIMIT 1",
        arrayOf(Note.BUCKET_NAME),
    ).use { it.moveToFirst() }

    internal companion object {
        // For the process, as the system creates the backup agent itself.
        private val fileUse = Semaphore(1)

        /**
         * Runs [block], which reads the database's file, while no part runs. A part that is due may still go first. A
         * file that is rewritten while it is copied gives a copy that can't be opened.
         */
        fun <T> whileFileIsRead(block: () -> T): T {
            fileUse.acquireUninterruptibly()
            return try {
                block()
            } finally {
                fileUse.release()
            }
        }

        /**
         * On a database with no rows yet, so that not even the first download writes them. It holds up the start of
         * the app for as long as it takes to create two empty indexes.
         */
        fun stubIndexesIfEmpty(database: SQLiteDatabase) {
            try {
                val isEmpty = database.rawQuery("SELECT 1 FROM indexes LIMIT 1", null).use { !it.moveToFirst() }
                if (isEmpty) {
                    UNUSED_INDEXES.filterNot { database.isStub(it) }.forEach { database.replaceByStub(it) }
                }
            } catch (exception: SQLiteException) {
                AppLog.add(AppLog.Type.SYNC, "Database maintenance failed: ${exception.javaClass.simpleName}")
            }
        }

        // Simperium creates these if their names are missing, and no query needs them: index_name starts with the same
        // columns. An index of no rows under each name keeps them away.
        private val UNUSED_INDEXES = listOf("index_key", "index_value")
        private const val STUB_CONDITION = "WHERE 0"

        private fun SQLiteDatabase.isStub(name: String): Boolean =
            rawQuery("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = ?", arrayOf(name)).use {
                it.moveToFirst() && it.getString(0).endsWith(STUB_CONDITION)
            }

        private fun SQLiteDatabase.replaceByStub(name: String) {
            beginTransactionNonExclusive()
            try {
                execSQL("DROP INDEX IF EXISTS $name")
                execSQL("CREATE INDEX $name ON indexes(bucket) $STUB_CONDITION")
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }

        // Emptying an index can't be stopped, and took 0.8 s for a file of 110 MB on the slow cores of a phone. Larger
        // accounts would wait longer, and stay over the 25 MB of a backup anyway.
        private const val MAX_FILE_BYTES = 150L * 1024 * 1024
        private const val FULL_TEXT_TABLE = "${Note.BUCKET_NAME}_ft"
        private const val FULL_TEXT_TABLE_SEGMENTS = "${FULL_TEXT_TABLE}_segdir"
    }
}
