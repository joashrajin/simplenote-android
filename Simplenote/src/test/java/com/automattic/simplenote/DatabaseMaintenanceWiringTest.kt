package com.automattic.simplenote

import android.app.Activity
import android.content.ComponentCallbacks2
import android.os.CancellationSignal
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.NotesBucketFixture
import com.simperium.android.DatabaseMaintenance
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doReturnConsecutively
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatabaseMaintenanceWiringTest {
    private val app = ApplicationProvider.getApplicationContext<Simplenote>()
    private val hides = listOf(CancellationSignal(), CancellationSignal())
    private val maintenance = mock<DatabaseMaintenance> { on { onHidden() } doReturnConsecutively hides }
        .also { app.databaseMaintenance = it }

    @Test
    fun maintenanceRunsSomeTimeAfterTheAppIsHidden() {
        hide()

        verify(maintenance, never()).run(any())
        idle(Simplenote.TEN_SECONDS_MILLIS)
        verify(maintenance).run(hides[0])
    }

    @Test
    fun eachDelayedRunIsGivenTheSignalOfItsOwnHide() {
        hide()
        idle(Simplenote.TEN_SECONDS_MILLIS / 2)
        hide()

        idle(Simplenote.TEN_SECONDS_MILLIS / 2)

        verify(maintenance).run(hides[0])
        verify(maintenance, never()).run(hides[1])
        idle(Simplenote.TEN_SECONDS_MILLIS / 2)
        verify(maintenance).run(hides[1])
    }

    @Test
    fun aSaveThatWaitsWhenTheAppIsHiddenIsStoredBeforeTheRun() {
        val fixture = NotesBucketFixture()
        app.mBuckets = mock {
            on { notes } doReturn fixture.bucket
            on { tags } doReturn mock()
            on { preferences } doReturn mock()
            on { account } doReturn mock()
        }
        var storedAsItRan: String? = null
        whenever(maintenance.run(any())).thenAnswer { storedAsItRan = fixture.storedContent("typed") }
        fixture.bucket.newObject("typed").apply { content = "typed on the way out" }.save()

        hide()
        idle(Simplenote.TEN_SECONDS_MILLIS)

        verify(maintenance, never()).run(any())
        fixture.pool.runAll()
        verify(maintenance).run(hides[0])
        assertEquals("typed on the way out", storedAsItRan)
    }

    @Suppress("DEPRECATION")
    private fun hide() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    }

    private fun idle(millis: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis.toLong()))

    @Test
    fun maintenanceHearsThatTheAppIsShownAgain() {
        Robolectric.buildActivity(Activity::class.java).create()

        verify(maintenance, atLeastOnce()).onShown()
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
