package com.automattic.simplenote.analytics

import android.app.Application
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.TracksClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AnalyticsTrackerNosaraTest {
    // robolectric.properties registers ShadowTracksClient for every unit test, so no test starts the Tracks threads
    // that would hold its application for the rest of the run.
    @Test
    fun unitTestsGetNoTracksClient() {
        assertNull(TracksClient.getClient(ApplicationProvider.getApplicationContext<Context>()))
    }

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

    @Test
    fun trackWithNoUserUsesStoredAnonIdAndAnonType() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val anonId = "stored-anon-id-123"
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString("nosara_tracks_anon_id", anonId)
            .commit()
        val tracksClient: TracksClient = mock()
        mockStatic(TracksClient::class.java).use { tracksClients ->
            tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                .thenReturn(tracksClient)
            val tracker = AnalyticsTrackerNosara(context)

            tracker.track(AnalyticsTracker.Stat.APPLICATION_OPENED, null, null)

            verify(tracksClient).track(
                eq("spandroid_application_opened"),
                eq(anonId),
                eq(TracksClient.NosaraUserType.ANON)
            )
        }
    }

    @Test
    fun trackGeneratesAndPersistsAnonIdWhenNoneStored() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().remove("nosara_tracks_anon_id").commit()
        val tracksClient: TracksClient = mock()
        mockStatic(TracksClient::class.java).use { tracksClients ->
            tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                .thenReturn(tracksClient)
            val tracker = AnalyticsTrackerNosara(context)

            tracker.track(AnalyticsTracker.Stat.APPLICATION_OPENED, null, null)

            val userCaptor = argumentCaptor<String>()
            verify(tracksClient).track(
                eq("spandroid_application_opened"),
                userCaptor.capture(),
                eq(TracksClient.NosaraUserType.ANON)
            )
            val capturedUser = userCaptor.firstValue
            assertEquals(capturedUser, UUID.fromString(capturedUser).toString())
            assertEquals(capturedUser, prefs.getString("nosara_tracks_anon_id", null))
        }
    }

    @Test
    fun refreshMetadataWithUsernameAliasesStoredAnonIdAndClearsIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val anonId = "stored-anon-id-456"
        prefs.edit().putString("nosara_tracks_anon_id", anonId).commit()
        val tracksClient: TracksClient = mock()
        mockStatic(TracksClient::class.java).use { tracksClients ->
            tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                .thenReturn(tracksClient)
            val tracker = AnalyticsTrackerNosara(context)

            tracker.refreshMetadata("person@example.com")

            verify(tracksClient).trackAliasUser(
                "person@example.com",
                anonId,
                TracksClient.NosaraUserType.SIMPLENOTE
            )
            assertFalse(prefs.contains("nosara_tracks_anon_id"))
        }
    }

    @Test
    fun refreshMetadataWithNullUsernameGeneratesAnonId() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().remove("nosara_tracks_anon_id").commit()
        val tracksClient: TracksClient = mock()
        mockStatic(TracksClient::class.java).use { tracksClients ->
            tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                .thenReturn(tracksClient)
            val tracker = AnalyticsTrackerNosara(context)

            tracker.refreshMetadata(null)

            val storedAnonId = prefs.getString("nosara_tracks_anon_id", null)
            assertNotNull(storedAnonId)
            assertEquals(storedAnonId, UUID.fromString(storedAnonId).toString())
        }
    }

    @Test
    fun flushDelegatesToTracksClient() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tracksClient: TracksClient = mock()
        mockStatic(TracksClient::class.java).use { tracksClients ->
            tracksClients.`when`<TracksClient> { TracksClient.getClient(context) }
                .thenReturn(tracksClient)
            val tracker = AnalyticsTrackerNosara(context)

            tracker.flush()

            verify(tracksClient).flush()
        }
    }
}
