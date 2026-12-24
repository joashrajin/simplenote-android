package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The queue of changes outlives the process, so what shows as unsynced has to as well. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncStatusRestartTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()

    @Test
    fun anUnsentEditStillShowsAsUnsyncedAfterARestartAndIsForgottenAtLogout() {
        val first = SyncedApp(context, server)
        first.logIn("someone@example.com")
        server.holdsAnswers = true
        first.write("note-1", "Written just before the app was killed")
        first.kill()

        val second = SyncedApp(context, server)

        assertFalse(second.noteSyncTimes.isSynced("note-1"))

        second.logOut()

        assertTrue(second.noteSyncTimes.getUnsyncedKeys().isEmpty())
        second.kill()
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
