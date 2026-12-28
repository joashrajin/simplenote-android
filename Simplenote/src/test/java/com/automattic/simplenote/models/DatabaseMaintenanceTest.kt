package com.automattic.simplenote.models

import android.app.Application
import android.app.backup.FullBackupDataOutput
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.SimplenoteBackupAgent
import com.automattic.simplenote.utils.AppLog
import com.simperium.android.DatabaseMaintenance
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DatabaseMaintenanceTest {
    private val notes = StoredNotes()
    private val backgroundWrites = BackgroundWrites()
    private var isSaving = false
    private var freeBytes = Long.MAX_VALUE

    /** Runs as each part asks for the free storage, which is just before it starts. */
    private var asPartStarts: () -> Unit = {}

    private val maintenance = maintenance()

    @Test
    fun aFewSavesLeaveTheTextIndexAsItIs() {
        notes.addNotes(40)
        val segments = segments()

        hideAndRun()

        assertEquals(segments, segments())
    }

    @Test
    fun aPiledUpTextIndexIsTidiedAndEveryQueryGivesTheSame() {
        pileUp()
        val before = notes.results()
        assertTrue(oldSegments() > 1)

        hideAndRun()

        assertEquals(1, segments())
        assertTrue(timesLogged("tidying the text index, \\d+ -> \\d+ bytes in \\d+ ms") > 0)
        assertEquals(before, notes.results())
        notes.database.execSQL("INSERT INTO note_ft(note_ft) VALUES('integrity-check')")
    }

    @Test
    fun theTextIndexIsTidiedOnceInAProcess() {
        pileUp()
        hideAndRun()
        pileUp()
        val segments = segments()

        hideAndRun()

        assertEquals(segments, segments())
    }

    @Test
    fun theTextIndexIsTidiedAgainAfterAReindexThatWasStillOn() {
        pileUp()
        notes.database.execSQL("INSERT INTO reindex_queue VALUES ('note', 'note0')")
        hideAndRun()
        notes.database.execSQL("DELETE FROM reindex_queue")
        pileUp()

        hideAndRun()

        assertEquals(1, segments())
    }

    @Test
    fun theEndOfARunIsToldWhetherOrNotAnythingRan() {
        var ends = 0
        val dispatcher = StandardTestDispatcher()
        val maintenance = maintenance(dispatcher)
        val over = maintenance.onHidden()
        val hide = maintenance.onHidden()

        maintenance.run(over) { ends++ }
        assertEquals(1, ends)
        maintenance.run(hide) { ends++ }
        assertEquals(1, ends)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, ends)
    }

    @Test
    fun tidyingCancelledBeforeItStartsIsDoneTheNextTime() {
        pileUp()
        val segments = segments()
        val cancelled = timesLogged(CANCELLED)
        // The last thing before the part runs.
        asPartStarts = { maintenance.onShown() }

        hideAndRun()

        assertEquals(segments, segments())
        assertEquals(cancelled + 1, timesLogged(CANCELLED))
        asPartStarts = {}
        hideAndRun()
        assertEquals(1, segments())
    }

    @Test
    fun tidyingCancelledWhileItRunsIsDoneTheNextTime() {
        pileUp(words = 3_000)
        val segments = segments()
        val cancelled = timesLogged(CANCELLED)
        var comingBack: Thread? = null
        asPartStarts = {
            comingBack = thread {
                Thread.sleep(CANCEL_AFTER_MILLIS)
                maintenance.onShown()
            }
        }

        hideAndRun()

        comingBack?.join()
        assertEquals(cancelled + 1, timesLogged(CANCELLED))
        assertEquals(segments, segments())
        assertFalse(notes.database.inTransaction())
        asPartStarts = {}
        hideAndRun()
        assertEquals(1, segments())
    }

    @Test
    fun nothingRunsWhileABackupReadsTheFile() {
        assertLeftAlone { whileABackupReads { hideAndRun() } }

        hideAndRun()

        assertEquals(1, segments())
    }

    @Test
    fun aBackupWaitsForThePartThatRuns() {
        pileUp()
        var segmentsRead = 0
        var backup: Thread? = null
        var waited = false
        asPartStarts = {
            // Only the first part, which is the tidying.
            asPartStarts = {}
            backup = thread { DatabaseMaintenance.whileFileIsRead { segmentsRead = segments().toInt() } }
            waited = backup.isWaitingWithin(SECONDS_TO_WAIT)
        }

        hideAndRun()

        backup?.join()
        assertTrue(waited)
        assertEquals(1, segmentsRead)
    }

    @Test
    fun theBackupAgentKeepsThePartsOutWhileTheFilesAreCopied() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val agent = object : SimplenoteBackupAgent() {
            init {
                attachBaseContext(application)
            }
        }
        var backup: Thread? = null

        whileABackupReads {
            backup = thread { agent.onFullBackup(mock<FullBackupDataOutput>()) }
            assertTrue(backup.isWaitingWithin(SECONDS_TO_WAIT))
        }

        backup?.join()
        assertLeftIdle()
    }

    @Test
    fun theRunOfAnEarlierHideDoesNothing() {
        pileUp()
        val segments = segments()
        val first = maintenance.onHidden()
        maintenance.onShown()
        maintenance.onHidden()

        maintenance.run(first)

        assertEquals(segments, segments())
    }

    @Test
    fun theRunOfAnEarlierHideDoesNotKeepOutTheNextOne() {
        pileUp()
        val dispatcher = StandardTestDispatcher()
        val maintenance = maintenance(dispatcher)
        val first = maintenance.onHidden()
        val second = maintenance.onHidden()

        // As whenAllStored runs them once the last save is stored.
        maintenance.run(first)
        maintenance.run(second)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, segments())
    }

    @Test
    fun aDatabaseOverTheLimitIsLeftAlone() {
        notes.database.execSQL("CREATE TABLE filler (data)")
        notes.database.execSQL("INSERT INTO filler VALUES (zeroblob(${151 * 1024 * 1024}))")
        assertLeftAlone { hideAndRun() }
    }

    @Test
    fun nothingRunsWhileTheAppIsShown() = assertLeftAlone {
        val hide = maintenance.onHidden()
        maintenance.onShown()
        maintenance.run(hide)
    }

    @Test
    fun nothingRunsWhileASaveWaits() = assertLeftAlone {
        isSaving = true
        hideAndRun()
    }

    @Test
    fun nothingRunsDuringALogout() = assertLeftAlone {
        duringALogout { hideAndRun() }
    }

    @Test
    fun nothingRunsWithoutFreeStorage() = assertLeftAlone {
        freeBytes = File(notes.database.path).length() - 1
        hideAndRun()
    }

    @Test
    fun aPartThatFailsLeavesNoTransactionAndRunsTheNextTime() {
        pileUp()
        notes.database.execSQL("PRAGMA query_only = 1")

        hideAndRun()

        assertFalse(notes.database.inTransaction())
        assertTrue(oldSegments() > 1)
        // Caught and logged: an exception that escapes the coroutine wouldn't fail this test.
        assertTrue(AppLog.get().contains("Database maintenance: tidying the text index failed: SQLite"))
        notes.database.execSQL("PRAGMA query_only = 0")
        hideAndRun()
        assertEquals(1, segments())
    }

    @Test
    fun aWriteAheadLogIsEmptiedAfterwards() {
        notes.database.enableWriteAheadLogging()
        pileUp()
        val log = File(notes.database.path + "-wal")
        assertTrue(log.length() > 0)

        hideAndRun()

        assertEquals(1, segments())
        assertEquals(0, log.length())
    }

    private fun maintenance(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) = DatabaseMaintenance(
        { notes.database },
        { isSaving },
        { backgroundWrites.isDiscarding },
        { asPartStarts(); freeBytes },
        dispatcher,
    )

    private fun hideAndRun() = maintenance.run(maintenance.onHidden())

    private fun timesLogged(pattern: String) = Regex(pattern).findAll(AppLog.get()).count()

    private fun assertLeftAlone(run: () -> Unit) {
        pileUp()
        val segments = segments()

        run()

        assertEquals(segments, segments())
    }

    // Something is only idle if it can be taken.
    private fun assertLeftIdle() {
        pileUp()
        hideAndRun()
        assertEquals(1, segments())
    }

    private fun Thread?.isWaitingWithin(seconds: Int): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        while (System.nanoTime() < end) {
            val waitsHere = this?.stackTrace?.any { it.methodName == "whileFileIsRead" } == true
            if (waitsHere && this?.state == Thread.State.WAITING) return true
            Thread.sleep(1)
        }
        return false
    }

    private fun whileABackupReads(run: () -> Unit) {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val backup = thread {
            DatabaseMaintenance.whileFileIsRead {
                started.countDown()
                finish.await()
            }
        }
        started.await()
        try {
            run()
        } finally {
            finish.countDown()
            backup.join()
        }
    }

    private fun duringALogout(run: () -> Unit) {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val logout = thread {
            backgroundWrites.discardDuring {
                started.countDown()
                finish.await()
            }
        }
        started.await()
        try {
            run()
        } finally {
            finish.countDown()
            logout.join()
        }
    }

    private fun pileUp(words: Int = 0) = notes.pileUp(words)

    private fun segments() = notes.long("SELECT count(*) FROM note_ft_segdir")

    private fun oldSegments() = notes.long("SELECT count(*) FROM note_ft_segdir WHERE level >= 2")

    private companion object {
        const val CANCELLED = "tidying the text index cancelled"
        const val CANCEL_AFTER_MILLIS = 10L
        const val SECONDS_TO_WAIT = 20
    }
}
