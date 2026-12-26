package com.automattic.simplenote

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A choice made on this device counts until the server has acknowledged it. Over Simperium's own client, channels and
 * database; only the server is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AnalyticsChoiceSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val kept = PreferenceManager.getDefaultSharedPreferences(context)
    private val server = FakeSimperiumServer()
    private val app by lazy { SyncedApp(context, server) }
    private lateinit var preferences: Bucket<Preferences>
    private lateinit var repository: SimperiumPreferencesRepository

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        kept.edit().clear().commit()
        preferences = app.buckets.getValue(Preferences.BUCKET_NAME) as Bucket<Preferences>
        repository = SimperiumPreferencesRepository(
            preferences,
            kept,
            Dispatchers.Unconfined,
            Dispatchers.Main.immediate,
        )
    }

    @After
    fun stopThreads() {
        app.kill()
        server.stop()
    }

    @Test
    fun offChosenWhileLoggedOutReachesAnAccountThatSaysOn() {
        onServer(ACCOUNT, true)
        app.logOut()
        repository.setAnalyticsEnabled(false)
        // The login screen logs out again, which empties the bucket.
        app.logOut()

        app.logIn(ACCOUNT)

        awaitAcknowledged(ACCOUNT, false)
    }

    @Test
    fun offChosenDuringTheDownloadReachesAnAccountThatSaysOn() {
        onServer(ACCOUNT, true)
        app.logOut()
        server.holdsReplies = true
        app.logIn(ACCOUNT)
        repository.setAnalyticsEnabled(false)

        server.releaseReplies(pauseMillis = 20)

        awaitAcknowledged(ACCOUNT, false)
    }

    @Test
    fun offThenOnWhileLoggedOutLeavesAnAccountThatSaysOffOff() {
        onServer(ACCOUNT, false)
        app.logOut()
        repository.setAnalyticsEnabled(false)
        repository.setAnalyticsEnabled(true)
        assertTrue(repository.analyticsEnabledSnapshot())

        app.logIn(ACCOUNT)

        app.waitUntil("the account's off counts") { !repository.analyticsEnabledSnapshot() }
        app.waitUntil("nothing waits to be sent") { app.allWaitingChanges().isEmpty() }
        assertEquals(false, onServer(ACCOUNT))
        assertFalse(kept.getBoolean(PrefUtils.PREF_ANALYTICS, true))
    }

    @Test
    fun offThenOnWhileLoggedOutLeavesAnAccountWithoutAnObjectOn() {
        app.logOut()
        repository.setAnalyticsEnabled(false)
        repository.setAnalyticsEnabled(true)

        app.logIn(ACCOUNT)

        app.waitUntil("the account is downloaded") {
            preferences.hasChangeVersion() && app.allWaitingChanges().isEmpty()
        }
        assertTrue(repository.analyticsEnabledSnapshot())
        assertTrue(kept.getBoolean(PrefUtils.PREF_ANALYTICS, false))
        assertEquals(null, onServer(ACCOUNT))
    }

    @Test
    fun onChosenDuringTheDownloadLeavesAnAccountThatSaysOffOff() {
        onServer(ACCOUNT, false)
        app.logOut()
        server.holdsReplies = true
        app.logIn(ACCOUNT)
        repository.setAnalyticsEnabled(true)

        server.releaseReplies(pauseMillis = 20)

        app.waitUntil("the account's off counts") { !repository.analyticsEnabledSnapshot() }
        app.waitUntil("nothing waits to be sent") { app.allWaitingChanges().isEmpty() }
        assertEquals(false, onServer(ACCOUNT))
    }

    @Test
    fun aChangeFromAnotherDeviceAfterTheAnswerWins() {
        logInTo(ACCOUNT, true)
        repository.setAnalyticsEnabled(false)
        awaitAcknowledged(ACCOUNT, false)

        changeElsewhere(ACCOUNT, true)

        app.waitUntil("the other device's on counts") { repository.analyticsEnabledSnapshot() }
        app.waitUntil("and is kept") { kept.getBoolean(PrefUtils.PREF_ANALYTICS, false) }
        assertEquals(true, onServer(ACCOUNT))
    }

    @Test
    fun aChoiceTheServerAlreadyHasDoesNotWaitForAnAnswer() {
        logInTo(ACCOUNT, false)

        repository.setAnalyticsEnabled(true)
        repository.setAnalyticsEnabled(false)
        awaitAcknowledged(ACCOUNT, false)
        changeElsewhere(ACCOUNT, true)

        app.waitUntil("the other device's on counts") { repository.analyticsEnabledSnapshot() }
        assertEquals(true, onServer(ACCOUNT))
    }

    @Test
    fun aLogoutLeavesTheNextAccountItsOwnChoice() {
        onServer(OTHER_ACCOUNT, true)
        logInTo(ACCOUNT, true)
        server.holdsChanges = true
        repository.setAnalyticsEnabled(false)

        app.logOut()
        server.loseHeldChanges()
        app.logIn(OTHER_ACCOUNT)

        app.waitUntil("the other account's on counts") {
            repository.analyticsEnabledSnapshot() && kept.getBoolean(PrefUtils.PREF_ANALYTICS, false)
        }
        assertEquals(true, onServer(OTHER_ACCOUNT))
    }

    private fun logInTo(account: String, enabled: Boolean) {
        onServer(account, enabled)
        app.logIn(account)
        app.waitUntil("the preferences are downloaded") { preferences.containsKey(PREFERENCES_OBJECT_KEY) }
    }

    private fun onServer(account: String, enabled: Boolean) {
        server.await { change(account, enabled) }
    }

    private fun changeElsewhere(account: String, enabled: Boolean) =
        server.push(server.account(account), Preferences.BUCKET_NAME, server.await { change(account, enabled) })

    private fun change(account: String, enabled: Boolean) = server.change(
        server.account(account),
        Preferences.BUCKET_NAME,
        PREFERENCES_OBJECT_KEY,
        JSONObject().put("analytics_enabled", enabled),
    )

    private fun onServer(account: String): Boolean? = server.await {
        server.account(account).entitiesOf(Preferences.BUCKET_NAME)[PREFERENCES_OBJECT_KEY]
            ?.data?.getBoolean("analytics_enabled")
    }

    private fun awaitAcknowledged(account: String, enabled: Boolean) {
        app.waitUntil("the server has the choice") { onServer(account) == enabled }
        app.waitUntil("nothing waits for the server") { !kept.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED) }
        assertEquals(enabled, repository.analyticsEnabledSnapshot())
    }

    companion object {
        // As ChangesAfterLoginTest does, for Simperium's trust store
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

        private const val ACCOUNT = "old"
        private const val OTHER_ACCOUNT = "other"
    }
}
