package com.simperium.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AppLog
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import java.util.concurrent.TimeUnit

/**
 * Simperium's store, except that a start of the app indexes only the notes whose index may not match their row, not
 * every note. Whenever that can't be known, all are indexed as before: after an install, update, restore or system
 * update, after a week, and after a full run that didn't finish.
 *
 * Simperium writes a row and then its index in separate commits, so triggers note every row that is written, and drop
 * the note once an index is written for it. What they can't see is an index written from an older row than the one
 * stored, which takes two writers of a note at once: those notes are noted too, and indexed at the next start.
 */
class IncrementalPersistentStore(
    private val database: SQLiteDatabase,
    private val fingerprint: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
) : PersistentStore(database) {

    private val unsentEdits = UnsentEdits(database)

    override fun <T : Syncable> createStore(
        bucketName: String,
        schema: BucketSchema<T>,
    ): StorageProvider.BucketStore<T> =
        if (bucketName == Note.BUCKET_NAME) NoteStore(bucketName, schema) else super.createStore(bucketName, schema)

    private inner class NoteStore<T : Syncable>(
        bucketName: String,
        schema: BucketSchema<T>,
    ) : PersistentStore.DataStore<T>(bucketName, schema) {
        private val writers = HashMap<String, Int>()

        @Volatile
        private var isReindexing = false

        @Volatile
        private var run = 0L

        private var hadFullText = false
        private var startedAt = 0L

        override fun prepare(bucket: Bucket<T>) {
            hadFullText = attempt { hasFullText() } == true
            super.prepare(bucket)
        }

        override fun reindex(bucket: Bucket<T>) {
            startedAt = SystemClock.elapsedRealtime()
            val started = attempt { begin() }
            // Without a record of this run, the next start can't tell what it did.
            if (started == null) attempt { database.delete(STATE_TABLE, "bucket = ?", arrayOf(mBucketName)) }
            val thisRun = started?.run ?: (run + 1)
            run = thisRun
            isReindexing = true
            bucket.addOnNetworkChangeListener { _, type, _ ->
                // The same type is also reported for each page of a download, on another thread.
                if (type == Bucket.ChangeType.INDEX && isReindexerThread() && run == thisRun) {
                    attempt { finish(started) }
                }
            }

            // Queues every row and starts the thread that indexes what is queued. In one commit with the trimming, so
            // that it never sees the rows that are taken out again, and they cost next to no writing.
            database.beginTransaction()
            try {
                super.reindex(bucket)
                if (started?.isFull == false) {
                    attempt { keepOnlyStaleRows() }
                }
                attempt { report("${queued()} notes queued") }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        // The reindexer reads through here. Simperium calls a note it couldn't read missing, and the reindexer takes
        // it off the queue all the same, so the note is marked to be tried again at the next start.
        override fun get(key: String): T = try {
            super.get(key)
        } catch (exception: RuntimeException) {
            if (isReindexerThread()) markStale(key)
            throw exception
        }

        override fun save(note: T, key: String, json: String, indexes: List<BucketSchema.Index>) = writing(key) {
            // An edit made here, which Simperium queues after this.
            val edit = (note as? Note)?.takeIf { it.isFromWriteQueue }
            if (edit != null) unsentEdits.mark(mBucketName, key, edit.savedFromVersion)
            super.save(note, key, json, indexes)
        }

        override fun delete(note: T) = writing(note.simperiumKey) { super.delete(note) }

        override fun reset() {
            run++
            isReindexing = false
            attempt {
                database.delete(STATE_TABLE, "bucket = ?", arrayOf(mBucketName))
                database.delete(STALE_TABLE, "bucket = ?", arrayOf(mBucketName))
                database.delete(RECHECK_TABLE, "bucket = ?", arrayOf(mBucketName))
            }
            unsentEdits.clear(mBucketName)
            super.reset()
        }

        private fun writing(key: String, write: () -> Unit) {
            val isOverlapping = synchronized(writers) {
                val count = (writers[key] ?: 0) + 1
                writers[key] = count
                count > 1
            }

            try {
                // Before this write, so that a process that dies during it leaves the note of it.
                if (isOverlapping || isReindexing) recheck(key)
                write()
            } finally {
                synchronized(writers) {
                    val count = (writers[key] ?: 1) - 1
                    if (count == 0) writers.remove(key) else writers[key] = count
                }
            }
        }

        private fun recheck(key: String) {
            val isRecorded = attempt {
                database.execSQL(
                    "INSERT OR REPLACE INTO $RECHECK_TABLE (bucket, key, run) VALUES (?, ?, ?)",
                    arrayOf<Any>(mBucketName, key, run),
                )
            } != null
            // Then nothing can be skipped at the next start.
            if (!isRecorded) attempt { database.delete(STATE_TABLE, "bucket = ?", arrayOf(mBucketName)) }
        }

        private fun isReindexerThread() = Thread.currentThread().name == "$mBucketName-reindexer"

        private fun markStale(key: String) {
            val isMarked = attempt {
                database.execSQL(
                    "INSERT OR IGNORE INTO $STALE_TABLE (bucket, key) VALUES (?, ?)",
                    arrayOf(mBucketName, key),
                )
            } != null
            if (!isMarked) attempt { database.delete(STATE_TABLE, "bucket = ?", arrayOf(mBucketName)) }
        }

        private fun queued(): Long = database.rawQuery(
            "SELECT count(*) FROM $REINDEX_QUEUE_TABLE WHERE bucket = ?",
            arrayOf(mBucketName),
        ).use { if (it.moveToFirst()) it.getLong(0) else 0 }

        // To the log of the system too, where a device run reads how long it took.
        private fun report(message: String) {
            AppLog.add(AppLog.Type.SYNC, "Reindex: $message")
            Log.i(LOG_TAG, message)
        }

        private fun begin(): Run {
            val wasWatched = hasTriggers()
            createTables()

            var storedFingerprint: String? = null
            var fullAt = 0L
            var lastRun = 0L
            database.rawQuery(
                "SELECT fingerprint, full_at, run FROM $STATE_TABLE WHERE bucket = ?",
                arrayOf(mBucketName),
            ).use {
                if (it.moveToFirst()) {
                    storedFingerprint = it.getString(0)
                    fullAt = it.getLong(1)
                    lastRun = it.getLong(2)
                }
            }

            val current = fingerprint()
            val reason = when {
                !wasWatched -> "writes weren't watched"
                !hadFullText -> "no text index"
                storedFingerprint == null -> "no finished full run"
                storedFingerprint != current -> "the app or system changed"
                now() - fullAt !in 0..MAX_AGE_MILLIS -> "the last full run is old"
                else -> null
            }
            // Recheck rows can outlive the state, so the number must also be above theirs.
            val nextRun = maxOf(lastRun, highestRecheckRun()) + 1
            database.execSQL(
                "INSERT OR REPLACE INTO $STATE_TABLE (bucket, fingerprint, full_at, run) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(mBucketName, if (reason == null) current else null, fullAt, nextRun),
            )
            report(if (reason == null) "changed notes only" else "all notes, as $reason")

            return Run(nextRun, reason != null, current)
        }

        private fun finish(started: Run?) {
            // A run that failed leaves its rows queued, and is reported all the same.
            val isDone = database.rawQuery(
                "SELECT 1 FROM $REINDEX_QUEUE_TABLE WHERE bucket = ? LIMIT 1",
                arrayOf(mBucketName),
            ).use { !it.moveToFirst() }
            if (!isDone || started == null) return

            isReindexing = false
            report("done after ${SystemClock.elapsedRealtime() - startedAt} ms")
            database.delete(RECHECK_TABLE, "bucket = ? AND run < ${started.run}", arrayOf(mBucketName))
            if (started.isFull) {
                database.execSQL(
                    "UPDATE $STATE_TABLE SET fingerprint = ?, full_at = ? WHERE bucket = ? AND run = ?",
                    arrayOf<Any>(started.fingerprint, now(), mBucketName, started.run),
                )
            }
        }

        private fun keepOnlyStaleRows() {
            database.execSQL(
                "DELETE FROM $REINDEX_QUEUE_TABLE WHERE bucket = ?1 AND key NOT IN (" +
                    "SELECT key FROM $STALE_TABLE WHERE bucket = ?1 " +
                    "UNION SELECT key FROM $RECHECK_TABLE WHERE bucket = ?1 " +
                    "UNION SELECT key FROM $OBJECTS_TABLE AS o WHERE bucket = ?1 AND NOT EXISTS " +
                    "(SELECT 1 FROM $INDEXES_TABLE AS i WHERE i.bucket = o.bucket AND i.key = o.key))",
                arrayOf(mBucketName),
            )
        }

        private fun highestRecheckRun(): Long =
            database.rawQuery("SELECT max(run) FROM $RECHECK_TABLE WHERE bucket = ?", arrayOf(mBucketName)).use {
                if (it.moveToFirst()) it.getLong(0) else 0
            }

        private fun hasFullText(): Boolean {
            val columns = HashSet<String>()
            database.rawQuery("PRAGMA table_info(`$fullTextTableName`)", null).use {
                while (it.moveToNext()) columns.add(it.getString(it.getColumnIndexOrThrow("name")))
            }
            return columns.containsAll(mSchema.fullTextIndex.keys.toList() + "key")
        }
    }

    private class Run(val run: Long, val isFull: Boolean, val fingerprint: String)

    private fun hasTriggers(): Boolean = database.rawQuery(
        "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (${TRIGGERS.keys.joinToString { "'$it'" }})",
        null,
    ).use { it.moveToFirst() && it.getInt(0) == TRIGGERS.size }

    private fun createTables() {
        database.beginTransaction()
        try {
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS $STATE_TABLE " +
                    "(bucket TEXT PRIMARY KEY, fingerprint TEXT, full_at INTEGER NOT NULL, run INTEGER NOT NULL)",
            )
            database.execSQL("CREATE TABLE IF NOT EXISTS $STALE_TABLE (bucket, key, PRIMARY KEY (bucket, key))")
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS $RECHECK_TABLE " +
                    "(bucket, key, run INTEGER NOT NULL, PRIMARY KEY (bucket, key))",
            )
            TRIGGERS.forEach { (name, body) -> database.execSQL("CREATE TRIGGER IF NOT EXISTS $name $body") }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun <R : Any> attempt(action: () -> R): R? = try {
        action()
    } catch (exception: SQLiteException) {
        AppLog.add(AppLog.Type.SYNC, "Reindex record failed: ${exception.javaClass.simpleName}")
        null
    }

    companion object {
        internal const val STATE_TABLE = "reindex_state"
        internal const val STALE_TABLE = "stale_rows"
        internal const val RECHECK_TABLE = "recheck_rows"

        private const val LOG_TAG = "Reindex"
        private val MAX_AGE_MILLIS = TimeUnit.DAYS.toMillis(7)

        private const val MARK = "INSERT OR IGNORE INTO $STALE_TABLE (bucket, key) VALUES (new.bucket, new.key)"
        private const val UNMARK = "DELETE FROM $STALE_TABLE WHERE bucket = %s.bucket AND key = %<s.key"

        private val TRIGGERS = mapOf(
            "row_added" to "AFTER INSERT ON objects BEGIN $MARK; END",
            "row_changed" to "AFTER UPDATE ON objects BEGIN $MARK; END",
            "row_removed" to "AFTER DELETE ON objects BEGIN ${UNMARK.format("old")}; END",
            "row_indexed" to "AFTER INSERT ON indexes BEGIN ${UNMARK.format("new")}; END",
        )

        /**
         * Changes with every install of the app, also of the same version and after a restore, and with every update of
         * the system, whose text handling makes the titles and previews.
         */
        fun fingerprint(context: Context): String {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            return listOf(PackageInfoCompat.getLongVersionCode(info), info.lastUpdateTime, Build.FINGERPRINT)
                .joinToString("/")
        }
    }
}
