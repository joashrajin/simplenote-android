package com.automattic.simplenote

import android.content.ComponentCallbacks2
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundSyncStopTest {
    private val app = ApplicationProvider.getApplicationContext<Simplenote>()
    private val buckets = mock<SimperiumBuckets> {
        on { account } doReturn mock()
        on { notes } doReturn mock()
        on { tags } doReturn mock()
        on { preferences } doReturn mock()
    }.also {
        app.mBuckets = it
        app.databaseMaintenance = mock()
    }

    // Android sends this to a process that it has put in the background, a moment after the app was hidden.
    @Test
    fun aLaterTrimDoesNotKeepTheBucketsRunning() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Simplenote.TEN_SECONDS_MILLIS.toLong()))

        verify(buckets.account).stop()
        verify(buckets.notes).stop()
        verify(buckets.tags).stop()
        verify(buckets.preferences).stop()
    }

    // As in a process that a widget or a background job has started.
    @Test
    fun aTrimInAProcessThatShowedNothingLeavesItInTheBackground() {
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

        assertTrue(app.isInBackground)
    }

    companion object {
        // The application's Simperium client reads a key store of the version Robolectric's Bouncy Castle refuses.
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @BeforeClass
        @JvmStatic
        fun allowOldKeyStores() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @AfterClass
        @JvmStatic
        fun refuseOldKeyStores() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
