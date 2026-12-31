package com.automattic.simplenote

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A choice that still waits for the server is saved again after a download and at a start, also when the row already
 * has it. Over Simperium's own client, channels and database; only the server is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AnalyticsChoiceResendTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val kept = PreferenceManager.getDefaultSharedPreferences(context)
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp
    private lateinit var preferences: Bucket<Preferences>
    private lateinit var repository: SimperiumPreferencesRepository

    // For the test that orders the two tasks in which Simperium stores a downloaded entity
    @Volatile
    private var isOrdering = false
    private val mergeHasReadTheRow = CountDownLatch(1)
    private val changeHasLeftTheQueue = CountDownLatch(1)
    private val mergeHasWrittenTheRow = CountDownLatch(1)

    private lateinit var reindexed: CountDownLatch

    @Before
    fun setUp() {
        kept.edit().clear().commit()
        startApp()
    }

    @After
    fun stopThreads() {
        app.kill()
        server.stop()
    }

    @Test
    fun aChoiceThatTheMergeWritesLastIsSent() {
        assumeTrue("Needs two pool threads", Runtime.getRuntime().availableProcessors() > 2)
        onServer(true)
        app.logOut()
        server.holdsReplies = true
        app.logIn(ACCOUNT)
        repository.setAnalyticsEnabled(false)
        app.waitUntil("the choice waits to be sent") {
            // The row is stored before its change is queued
            app.queuedChanges(Preferences.BUCKET_NAME).size == 1 && !row().analyticsEnabled
        }
        // A second save can still be on its way, and only the download's two tasks are to be ordered
        RobolectricTestSync.awaitQuiet()
        isOrdering = true

        // The main looper stays still, so nothing is saved again before the merge has written the row
        server.releaseReplies(pauseMillis = 20)
        var beats = 0
        while (!changeHasLeftTheQueue.await(500, TimeUnit.MILLISECONDS) && beats++ < 20) {
            server.await { server.socket.receive("h:1") }
        }
        assertTrue("the merge wrote the row last", mergeHasWrittenTheRow.await(10, TimeUnit.SECONDS))
        isOrdering = false
        assertFalse(row().analyticsEnabled)
        assertEquals(true, onServer())

        awaitSent()
    }

    @Test
    fun aChoiceThatOnlyTheRowHasIsSentAtTheNextStart() {
        logInTo(true)
        kept.edit()
            .putBoolean(PrefUtils.PREF_ANALYTICS, false)
            .putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true)
            .commit()
        // As the merge of a download writes the row, with nothing queued
        ReflectionHelpers.callInstanceMethod<Unit>(
            preferences,
            "updateObject",
            ClassParameter.from(Syncable::class.java, row().apply { analyticsEnabled = false }),
        )
        assertEquals(emptyList<Change>(), app.allWaitingChanges())
        assertEquals(true, onServer())

        restartApp()

        awaitSent()
    }

    @Test
    fun aRefusedChoiceIsNotSentOverAndOver() {
        logInTo(true)
        awaitReindex()
        server.maxChangeLength = 0

        repository.setAnalyticsEnabled(false)

        app.waitUntil("the server has refused it") { server.sizeRefusals == 1 }
        settle()
        assertEquals(1, server.sizeRefusals)

        restartApp()

        app.waitUntil("it is sent again after the start") { server.sizeRefusals > 1 }
        awaitReindex()
        settle()
        val refusals = server.sizeRefusals
        settle()
        assertEquals(refusals, server.sizeRefusals)
        // Once for the start itself and once for the download that the reindexer reports after it, at most
        assertTrue("$refusals refusals", refusals <= 3)
    }

    private fun startApp() {
        app = SyncedApp(
            context,
            server,
            queueFault = ::orderedQueue,
            storeFault = ::orderedStore,
            ghostFault = ::orderedGhosts,
        )
        @Suppress("UNCHECKED_CAST")
        preferences = app.buckets.getValue(Preferences.BUCKET_NAME) as Bucket<Preferences>
        val reported = CountDownLatch(1)
        reindexed = reported
        preferences.addOnNetworkChangeListener { _, _, _ ->
            if (Thread.currentThread().name == "preferences-reindexer") reported.countDown()
        }
        repository = SimperiumPreferencesRepository(
            preferences,
            kept,
            Dispatchers.Unconfined,
            Dispatchers.Main.immediate,
        )
    }

    private fun restartApp() {
        app.kill()
        startApp()
        app.start()
    }

    // The change thread is left to run when the choice has left its queue
    private fun orderedQueue(queue: Channel.Serializer) = object : Channel.Serializer by queue {
        override fun onDequeueChange(change: Change) {
            queue.onDequeueChange(change)
            if (isOrdering && change.bucketName == Preferences.BUCKET_NAME &&
                Thread.currentThread().name == "simperium.processor.preferences"
            ) {
                changeHasLeftTheQueue.countDown()
            }
        }
    }

    // The merge is the task that reads the row. It writes it only when the choice has left the queue
    private fun orderedStore(store: BucketStore<*>): BucketStore<*> {
        @Suppress("UNCHECKED_CAST")
        val rows = store as BucketStore<Syncable>
        return object : BucketStore<Syncable> by rows {
            override fun get(key: String?): Syncable = rows.get(key).also {
                if (isInPoolWhileOrdering() && it is Preferences) mergeHasReadTheRow.countDown()
            }

            override fun save(row: Syncable, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                val isMerge = isInPoolWhileOrdering() && row is Preferences &&
                    json?.let { !JSONObject(it).optBoolean("analytics_enabled", true) } == true
                if (isMerge) changeHasLeftTheQueue.await(20, TimeUnit.SECONDS)
                rows.save(row, key, json, indexes)
                if (isMerge) mergeHasWrittenTheRow.countDown()
            }
        }
    }

    // The other task stores the server's copy and row. It waits before both until the merge has read the old ones
    private fun orderedGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            if (isInPoolWhileOrdering() && bucket?.name == Preferences.BUCKET_NAME &&
                Throwable().stackTrace.any { it.methodName == "saveGhost" }
            ) {
                mergeHasReadTheRow.await(20, TimeUnit.SECONDS)
            }
            return ghosts.getGhost(bucket, key)
        }
    }

    private fun isInPoolWhileOrdering() = isOrdering && Thread.currentThread().name.startsWith("pool-")

    private fun logInTo(enabled: Boolean) {
        onServer(enabled)
        app.logIn(ACCOUNT)
        app.waitUntil("the preferences are downloaded") { preferences.hasChangeVersion() }
        // For the second of the download's two tasks
        RobolectricTestSync.awaitQuiet()
        app.awaitChangeThread(Preferences.BUCKET_NAME)
    }

    private fun row(): Preferences = preferences.get(PREFERENCES_OBJECT_KEY)

    // Every listener has heard the report once the reindexer's thread has ended
    private fun awaitReindex() = app.waitUntil("the reindexer has reported") {
        reindexed.count == 0L && Thread.getAllStackTraces().keys.none { it.name == "preferences-reindexer" }
    }

    // A reply to a heartbeat wakes a change thread that slept through being given a change
    private fun settle() {
        RobolectricTestSync.awaitQuiet()
        server.await { server.socket.receive("h:1") }
        RobolectricTestSync.awaitQuiet()
    }

    private fun awaitSent() {
        settle()
        app.waitUntil("the server has the choice") { onServer() == false }
        app.waitUntil("nothing waits for the server") { !kept.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED) }
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    private fun onServer(enabled: Boolean) {
        server.await {
            server.change(
                server.account(ACCOUNT),
                Preferences.BUCKET_NAME,
                PREFERENCES_OBJECT_KEY,
                JSONObject().put("analytics_enabled", enabled),
            )
        }
    }

    private fun onServer(): Boolean? = server.await {
        server.account(ACCOUNT).entitiesOf(Preferences.BUCKET_NAME)[PREFERENCES_OBJECT_KEY]
            ?.data?.takeIf { it.has("analytics_enabled") }?.getBoolean("analytics_enabled")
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
    }
}
