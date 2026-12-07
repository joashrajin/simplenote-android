package com.automattic.simplenote.analytics

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.TracksClient
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AnalyticsTrackerNosaraTest {
    @Test
    fun trackUsesLocaleIndependentEventName() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tracksClient: TracksClient = mock()
            mockStatic(TracksClient::class.java).use { tracksClients ->
                tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                    .thenReturn(tracksClient)
                val tracker = AnalyticsTrackerNosara(context)
                tracker.refreshMetadata("person@example.com")

                tracker.track(AnalyticsTracker.Stat.USER_SIGNED_IN, null, null)

                verify(tracksClient).track(
                    eq("spandroid_user_signed_in"),
                    eq("person@example.com"),
                    eq(TracksClient.NosaraUserType.SIMPLENOTE)
                )
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun trackWithPropertiesUsesLocaleIndependentEventName() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tracksClient: TracksClient = mock()
            mockStatic(TracksClient::class.java).use { tracksClients ->
                tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                    .thenReturn(tracksClient)
                val tracker = AnalyticsTrackerNosara(context)
                tracker.refreshMetadata("person@example.com")

                tracker.track(
                    AnalyticsTracker.Stat.USER_SIGNED_IN,
                    null,
                    null,
                    mapOf("source" to "test")
                )

                verify(tracksClient).track(
                    eq("spandroid_user_signed_in"),
                    any<JSONObject>(),
                    eq("person@example.com"),
                    eq(TracksClient.NosaraUserType.SIMPLENOTE)
                )
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
