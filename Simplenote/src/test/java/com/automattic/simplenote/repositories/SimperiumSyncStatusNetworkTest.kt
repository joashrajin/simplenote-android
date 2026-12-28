package com.automattic.simplenote.repositories

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.models.Note
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient
import com.simperium.client.Bucket
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimperiumSyncStatusNetworkTest {
    @Test
    fun losingTheDefaultNetworkIsOfflineThoughTheSystemStillNamesIt() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork!!
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities)
        // Without an account there is no status to show, offline or not.
        AndroidClient.sharedPreferences(context).edit()
            .putString(AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE, "test-token")
            .commit()
        val repository = SimperiumSyncStatusRepository(context, SyncTimes<Note>(emptyMap()), mock<Bucket<Note>>())
        try {
            assertTrue(repository.syncState.value.isOnline)

            shadowOf(connectivity).networkCallbacks.single().onLost(network)

            val deadline = System.currentTimeMillis() + 10_000
            while (repository.syncState.value.isOnline) {
                assertTrue("Still online", System.currentTimeMillis() < deadline)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                Thread.sleep(50)
            }
        } finally {
            repository.close()
        }
    }
}
