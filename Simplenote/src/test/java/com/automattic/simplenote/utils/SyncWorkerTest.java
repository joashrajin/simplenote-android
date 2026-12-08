package com.automattic.simplenote.utils;

import static com.automattic.simplenote.Simplenote.TEN_SECONDS_MILLIS;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;

import androidx.work.ListenableWorker;
import androidx.work.WorkerParameters;

import com.automattic.simplenote.Simplenote;
import com.automattic.simplenote.di.AppEntryPoint;
import com.automattic.simplenote.models.Note;
import com.google.common.util.concurrent.ListenableFuture;
import com.simperium.client.Bucket;

import dagger.hilt.android.EntryPointAccessors;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class SyncWorkerTest {
    private static final int STOP_REASON_CANCELLED_BY_APP = 1;

    private Bucket<Note> noteBucket;
    private SyncWorker worker;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        Simplenote application = mock(Simplenote.class);
        noteBucket = mock(Bucket.class);

        when(application.getApplicationContext()).thenReturn(application);
        when(application.isInBackground()).thenReturn(true);

        AppEntryPoint entryPoint = mock(AppEntryPoint.class);
        when(entryPoint.notesBucket()).thenReturn(noteBucket);

        try (MockedStatic<EntryPointAccessors> entryPointAccessors = mockStatic(EntryPointAccessors.class)) {
            entryPointAccessors.when(
                () -> EntryPointAccessors.fromApplication(application, AppEntryPoint.class))
                .thenReturn(entryPoint);
            worker = new SyncWorker(application, mock(WorkerParameters.class));
        }
    }

    @Test
    public void stoppedWorkDoesNotRunDelayedCompletion() throws Exception {
        ListenableFuture<ListenableWorker.Result> future = worker.startWork();

        markWorkerStopped();
        worker.onStopped();
        verify(noteBucket).stop();

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1, TimeUnit.MILLISECONDS);

        assertFalse(future.isDone());
        verify(noteBucket, times(1)).stop();
    }

    @Test
    public void cancelledWorkDoesNotRunDelayedCompletion() {
        ListenableFuture<ListenableWorker.Result> future = worker.startWork();

        assertTrue(future.cancel(false));
        clearInvocations(noteBucket);

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1, TimeUnit.MILLISECONDS);

        verifyNoInteractions(noteBucket);
    }

    @Test
    public void runningWorkStillCompletesAfterDelay() throws Exception {
        ListenableFuture<ListenableWorker.Result> future = worker.startWork();

        shadowOf(Looper.getMainLooper()).idleFor(TEN_SECONDS_MILLIS + 1, TimeUnit.MILLISECONDS);

        verify(noteBucket).start();
        verify(noteBucket).stop();
        assertTrue(future.isDone());
        assertFalse(future.isCancelled());
    }

    private void markWorkerStopped() throws Exception {
        Field stopReason = ListenableWorker.class.getDeclaredField("mStopReason");
        stopReason.setAccessible(true);
        ((AtomicInteger) stopReason.get(worker)).set(STOP_REASON_CANCELLED_BY_APP);
    }
}