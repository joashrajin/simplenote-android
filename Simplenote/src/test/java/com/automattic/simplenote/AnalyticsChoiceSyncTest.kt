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
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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

    // iOS stores a Boolean as 0 or 1
    @Test
    fun aChoiceTheServerHoldsAsANumberIsAcknowledged() {
        server.await { change(ACCOUNT, 0) }
        kept.edit()
            .putBoolean(PrefUtils.PREF_ANALYTICS, false)
            .putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true)
            .commit()

        app.logIn(ACCOUNT)

        app.waitUntil("nothing waits for the server") { !kept.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED) }
        changeElsewhere(ACCOUNT, 1)
        app.waitUntil("the other device's on counts") { repository.analyticsEnabledSnapshot() }
        app.waitUntil("nothing waits to be sent") { app.allWaitingChanges().isEmpty() }
        assertEquals(1, numberOnServer(ACCOUNT))
    }

    @Test
    fun offThenOnWhileOfflineLeavesALaterOffFromAnotherDevice() {
        logInTo(ACCOUNT, true)
        app.disconnect()
        repository.setAnalyticsEnabled(false)
        repository.setAnalyticsEnabled(true)
        onServer(ACCOUNT, false)

        app.reconnect()

        app.waitUntil("the other device's off counts") { !repository.analyticsEnabledSnapshot() }
        app.waitUntil("nothing waits to be sent") { app.allWaitingChanges().isEmpty() }
        assertEquals(false, onServer(ACCOUNT))
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun onTappedBeforeTheOffIsAnsweredEndsUpOnEverywhere() {
        logInTo(ACCOUNT, true)

        turnOffAndOnBeforeTheAnswer()

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun onTappedBeforeTheOffIsAnsweredEndsUpOnForAnObjectWithoutAChoice() {
        server.await {
            server.change(
                server.account(ACCOUNT),
                Preferences.BUCKET_NAME,
                PREFERENCES_OBJECT_KEY,
                JSONObject().put("recent_searches", JSONArray()),
            )
        }
        app.logIn(ACCOUNT)
        app.waitUntil("the preferences are downloaded") { preferences.containsKey(PREFERENCES_OBJECT_KEY) }
        app.awaitChangeThread(Preferences.BUCKET_NAME)

        turnOffAndOnBeforeTheAnswer()

        // Said, and not only left out again: a device that got the off in between would keep it
        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun onTappedBeforeTheOffIsAnsweredEndsUpOnForAnAccountWithoutAnObject() {
        app.logIn(ACCOUNT)
        app.waitUntil("the account is downloaded") { preferences.hasChangeVersion() }
        app.awaitChangeThread(Preferences.BUCKET_NAME)

        turnOffAndOnBeforeTheAnswer()

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun offChosenWhileLoggedOutReachesAnAccountWithoutAnObject() {
        app.logOut()
        repository.setAnalyticsEnabled(false)
        app.logOut()

        app.logIn(ACCOUNT)

        awaitAcknowledged(ACCOUNT, false)
    }

    @Test
    fun offTappedBeforeTheOnIsAnsweredEndsUpOffEverywhere() {
        logInTo(ACCOUNT, false)
        server.holdsAnswers = true
        repository.setAnalyticsEnabled(true)
        app.waitUntil("the server has the on") { onServer(ACCOUNT) == true }
        repository.setAnalyticsEnabled(false)
        awaitWaitingItsTurn(false)

        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }

        app.waitUntil("the server has off") { onServer(ACCOUNT) == false }
        app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() }
        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(kept.getBoolean(PrefUtils.PREF_ANALYTICS, true))
    }

    // Simperium's retry, five seconds after the first try, then finds nothing to send.
    @Test
    fun onTappedDuringASlowAnswerToAnOffEndsUpOnEverywhere() {
        offSentAndOnWaiting()
        retryTheOff()

        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun onTappedLongBeforeTheConnectionDropsEndsUpOnEverywhere() {
        offSentAndOnWaiting()
        retryTheOff()

        app.disconnect()
        server.holdsAnswers = false
        app.reconnect()

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun onTappedBeforeASlowReconnectEndsUpOnEverywhere() {
        offSentAndOnWaiting()
        app.disconnect()
        server.holdsAnswers = false
        server.holdsReplies = true
        app.reconnect()
        app.waitUntil("the channels have started again") { server.socket.buckets.size == app.buckets.size }

        retryTheOff()
        server.releaseReplies(0)

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    private fun offSentAndOnWaiting() {
        logInTo(ACCOUNT, true)
        // The object is there before the copy of the server's, which a change made now would be compared with
        app.waitUntil("the account is downloaded") { preferences.hasChangeVersion() }
        server.holdsAnswers = true
        repository.setAnalyticsEnabled(false)
        app.waitUntil("the server has the off") { onServer(ACCOUNT) == false }
        repository.setAnalyticsEnabled(true)
        awaitWaitingItsTurn(true)
    }

    private fun awaitWaitingItsTurn(enabled: Boolean) {
        // A queued change alone can be a second save of the choice before
        app.waitUntil("the choice is stored and waits its turn") {
            preferences.get(PREFERENCES_OBJECT_KEY).analyticsEnabled == enabled &&
                app.queuedChanges(Preferences.BUCKET_NAME).isNotEmpty()
        }
        app.awaitChangeThread(Preferences.BUCKET_NAME)
    }

    // And what Simperium does with it, before anything else happens.
    private fun retryTheOff() {
        app.sentChanges(Preferences.BUCKET_NAME).getValue(PREFERENCES_OBJECT_KEY).timer.run()
        app.waitUntil("the retry is dealt with") { app.receivedChanges(Preferences.BUCKET_NAME).isEmpty() }
        app.awaitSleep(Preferences.BUCKET_NAME)
    }

    @Test
    fun onTappedAfterAnOffWhoseAnswerIsLostEndsUpOnEverywhere() {
        logInTo(ACCOUNT, true)
        server.holdsAnswers = true
        repository.setAnalyticsEnabled(false)
        app.waitUntil("the server has the off") { onServer(ACCOUNT) == false }
        repository.setAnalyticsEnabled(true)
        awaitWaitingItsTurn(true)

        app.disconnect()
        server.holdsAnswers = false
        app.reconnect()

        app.waitUntil("the server has on") { onServer(ACCOUNT) == true }
        assertOnHere()
    }

    @Test
    fun offChosenWhileLoggedOutKeepsTheRecentSearchesOfTheAccount() {
        server.await {
            server.change(
                server.account(ACCOUNT),
                Preferences.BUCKET_NAME,
                PREFERENCES_OBJECT_KEY,
                JSONObject().put("recent_searches", JSONArray().put("query")),
            )
        }
        app.logOut()
        repository.setAnalyticsEnabled(false)

        app.logIn(ACCOUNT)

        awaitAcknowledged(ACCOUNT, false)
        assertEquals(listOf("query"), runBlocking { repository.recentSearches() })
    }

    private fun turnOffAndOnBeforeTheAnswer() {
        server.holdsAnswers = true
        repository.setAnalyticsEnabled(false)
        app.waitUntil("the server has the off") { onServer(ACCOUNT) == false }
        repository.setAnalyticsEnabled(true)
        awaitWaitingItsTurn(true)
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }
    }

    private fun assertOnHere() {
        app.waitUntil("nothing waits") {
            app.allWaitingChanges().isEmpty() && !kept.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED)
        }
        assertTrue(repository.analyticsEnabledSnapshot())
        assertTrue(kept.getBoolean(PrefUtils.PREF_ANALYTICS, false))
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
        app.awaitChangeThread(Preferences.BUCKET_NAME)
    }

    private fun onServer(account: String, enabled: Boolean) {
        server.await { change(account, enabled) }
    }

    private fun changeElsewhere(account: String, enabled: Any) {
        // This device's own changes first. Simperium's pool may not have saved them yet, and the server can have the
        // first of two while the second still waits for the first one's answer.
        RobolectricTestSync.awaitQuiet()
        app.waitUntil("the server has every change") { app.allWaitingChanges().isEmpty() }
        app.awaitChangeThread(Preferences.BUCKET_NAME)
        server.push(server.account(account), Preferences.BUCKET_NAME, server.await { change(account, enabled) })
    }

    private fun change(account: String, enabled: Any) = server.change(
        server.account(account),
        Preferences.BUCKET_NAME,
        PREFERENCES_OBJECT_KEY,
        JSONObject().put("analytics_enabled", enabled),
    )

    private fun onServer(account: String): Boolean? = server.await {
        server.account(account).entitiesOf(Preferences.BUCKET_NAME)[PREFERENCES_OBJECT_KEY]
            ?.data?.takeIf { it.has("analytics_enabled") }?.getBoolean("analytics_enabled")
    }

    private fun numberOnServer(account: String): Any? = server.await {
        server.account(account).entitiesOf(Preferences.BUCKET_NAME)[PREFERENCES_OBJECT_KEY]
            ?.data?.get("analytics_enabled")
    }

    private fun awaitAcknowledged(account: String, enabled: Boolean) {
        // A change thread can sleep through being given a change. The real server's reply to a heartbeat wakes it.
        RobolectricTestSync.awaitQuiet()
        server.await { server.socket.receive("h:1") }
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
