package com.automattic.simplenote.utils

import android.app.Application
import android.os.Looper
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.Simplenote.Companion.TEN_SECONDS_MILLIS
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.StoredNotes
import com.google.common.util.concurrent.ListenableFuture
import com.simperium.android.DatabaseMaintenance
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.lang.reflect.Field
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SyncWorkerTest {
    private lateinit var noteBucket: Bucket<Note>
    private lateinit var worker: SyncWorker
    private val notes = StoredNotes()
    private val dispatcher = StandardTestDispatcher()
    private val maintenance = DatabaseMaintenance({ notes.database }, { false }, { false }, { Long.MAX_VALUE }, dispatcher)

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        val application = Mockito.mock(Simplenote::class.java)
        noteBucket = Mockito.mock(Bucket::class.java) as Bucket<Note>

        Mockito.`when`(application.applicationContext).thenReturn(application)
        Mockito.`when`(application.isInBackground).thenReturn(true)
        Mockito.`when`(application.databaseMaintenance).thenReturn(maintenance)

        val entryPoint = Mockito.mock(AppEntryPoint::class.java)
        Mockito.`when`(entryPoint.notesBucket()).thenReturn(noteBucket)

        Mockito.mockStatic(EntryPointAccessors::class.java).use { entryPointAccessors ->
            entryPointAccessors.`when`<AppEntryPoint> {
                EntryPointAccessors.fromApplication(application, AppEntryPoint::class.java)
            }.thenReturn(entryPoint)
            worker = SyncWorker(application, Mockito.mock(WorkerParameters::class.java))
        }
    }

    @Test
    fun stoppedWorkDoesNotRunDelayedCompletion() {
        val future: ListenableFuture<ListenableWorker.Result> = worker.startWork()

        markWorkerStopped()
        worker.onStopped()
        Mockito.verify(noteBucket).stop()

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1L, TimeUnit.MILLISECONDS)

        assertFalse(future.isDone)
        Mockito.verify(noteBucket, Mockito.times(1)).stop()
    }

    @Test
    fun cancelledWorkDoesNotRunDelayedCompletion() {
        val future: ListenableFuture<ListenableWorker.Result> = worker.startWork()

        assertTrue(future.cancel(false))
        Mockito.clearInvocations(noteBucket)

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1L, TimeUnit.MILLISECONDS)

        Mockito.verifyNoInteractions(noteBucket)
    }

    @Test
    fun runningWorkStillCompletesAfterDelay() {
        val future: ListenableFuture<ListenableWorker.Result> = worker.startWork()

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1L, TimeUnit.MILLISECONDS)
        runMaintenance()

        Mockito.verify(noteBucket).start()
        Mockito.verify(noteBucket).stop()
        assertTrue(future.isDone)
        assertFalse(future.isCancelled)
    }

    @Test
    fun dueMaintenanceRunsAfterTheSyncAndBeforeTheResult() {
        notes.pileUp()

        val future = syncedWorker()

        Mockito.verify(noteBucket).stop()
        assertFalse(future.isDone)
        runMaintenance()
        assertEquals(1, segments())
        assertEquals(ListenableWorker.Result.success(), future.get(0, TimeUnit.SECONDS))
    }

    @Test
    fun nothingRunsInAProcessThatShowedAScreen() {
        maintenance.onShown()

        assertLeftAlone {
            val future = syncedWorker()

            assertEquals(ListenableWorker.Result.success(), future.get(0, TimeUnit.SECONDS))
        }
    }

    @Test
    fun comingToTheFrontCancelsTheMaintenance() {
        assertLeftAlone {
            val future = syncedWorker()

            maintenance.onShown()
            runMaintenance()

            assertEquals(ListenableWorker.Result.success(), future.get(0, TimeUnit.SECONDS))
        }
    }

    @Test
    fun stoppingTheWorkerCancelsTheMaintenance() {
        assertLeftAlone {
            syncedWorker()

            markWorkerStopped()
            worker.onStopped()
        }
    }

    @Test
    fun aStopWhileTheBucketsStopLeavesTheMaintenanceOut() {
        Mockito.doAnswer { markWorkerStopped() }.`when`(noteBucket).stop()

        assertLeftAlone { syncedWorker() }
    }

    @Test
    fun cancellingTheWorkCancelsTheMaintenance() {
        assertLeftAlone { assertTrue(syncedWorker().cancel(false)) }
    }

    @Test
    fun theTimeLimitGivesSuccessAndCancelsTheMaintenance() {
        assertLeftAlone {
            val future = syncedWorker()

            idle(TEN_SECONDS_MILLIS - 2L)
            assertFalse(future.isDone)
            idle(2L)

            assertEquals(ListenableWorker.Result.success(), future.get(0, TimeUnit.SECONDS))
        }
    }

    @Test
    fun aFailureInTheMaintenanceStillGivesSuccess() {
        assertLeftAlone {
            notes.database.execSQL("PRAGMA query_only = 1")
            val failures = loggedFailures()
            val future = syncedWorker()

            runMaintenance()

            assertEquals(ListenableWorker.Result.success(), future.get(0, TimeUnit.SECONDS))
            assertEquals(failures + 1, loggedFailures())
        }
    }

    private fun loggedFailures() = AppLog.get().split("Database maintenance: tidying the text index failed").size

    private fun syncedWorker() = worker.startWork().also { idle(TEN_SECONDS_MILLIS + 1L) }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    private fun runMaintenance() = dispatcher.scheduler.advanceUntilIdle()

    private fun segments() = notes.long("SELECT count(*) FROM note_ft_segdir")

    private fun assertLeftAlone(run: () -> Unit) {
        notes.pileUp()
        val segments = segments()

        run()
        runMaintenance()

        assertEquals(segments, segments())
    }

    private fun markWorkerStopped() {
        val stopReason: Field = ListenableWorker::class.java.getDeclaredField("mStopReason")
        stopReason.isAccessible = true
        (stopReason.get(worker) as AtomicInteger).set(STOP_REASON_CANCELLED_BY_APP)
    }

    private companion object {
        const val STOP_REASON_CANCELLED_BY_APP = 1
    }
}
