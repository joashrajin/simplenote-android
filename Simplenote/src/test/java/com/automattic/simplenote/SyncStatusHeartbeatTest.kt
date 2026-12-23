package com.automattic.simplenote

import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.SyncStatusRepository
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Online means the phone has a network. A quiet socket is no sign of the opposite, so the app's heartbeat has no say.
 * The production application runs here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncStatusHeartbeatTest {
    @Test
    fun heartbeatsAreNotToldToTheSyncStatus() {
        val app = ApplicationProvider.getApplicationContext<Simplenote>()
        val syncStatus = mock<SyncStatusRepository>()
        app.syncStatusRepository = syncStatus

        app.onBeat()

        verifyNoInteractions(syncStatus)
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
