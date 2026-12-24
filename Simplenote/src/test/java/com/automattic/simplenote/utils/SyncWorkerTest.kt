package com.automattic.simplenote.utils

import android.app.Application
import android.os.Looper
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.Simplenote.Companion.TEN_SECONDS_MILLIS
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.google.common.util.concurrent.ListenableFuture
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors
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

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        val application = Mockito.mock(Simplenote::class.java)
        noteBucket = Mockito.mock(Bucket::class.java) as Bucket<Note>

        Mockito.`when`(application.applicationContext).thenReturn(application)
        Mockito.`when`(application.isInBackground).thenReturn(true)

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

        Mockito.verify(noteBucket).start()
        Mockito.verify(noteBucket).stop()
        assertTrue(future.isDone)
        assertFalse(future.isCancelled)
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
