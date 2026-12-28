package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Saves of the preferences object are stored in the order in which they are made, though Simperium writes them on a
 * pool of threads. A write is held here, so that a later one could overtake it. Over Simperium's own client, channels
 * and database; only the server is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PreferencesSaveOrderTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val kept = PreferenceManager.getDefaultSharedPreferences(context)
    private val server = FakeSimperiumServer()
    private val failsNextWrite = AtomicBoolean()
    private val reachedTheDatabase = CopyOnWriteArrayList<String>()
    private val app by lazy { SyncedApp(context, server, storeFault = ::failingOnDemand) }
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null
    private var held: HeldWrite? = null
    private lateinit var preferences: Bucket<Preferences>
    private lateinit var repository: SimperiumPreferencesRepository

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        defaultCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, crash -> crashes.add(crash) }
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
        held?.release()
        // Stopping the threads makes more.
        val crashesInTest = crashes.toList()
        app.kill()
        server.stop()
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        assertEquals(emptyList<Throwable>(), crashesInTest)
    }

    @Test
    fun offThenOnWhileLoggedOutIsStoredAsOn() {
        app.logOut()

        tapOffThenOnWhileTheFirstWriteIsHeld()

        assertEquals(null, stored()?.opt(ANALYTICS))
        app.logIn(ACCOUNT)
        awaitSynced()
        assertEquals(null, onServer()?.opt(ANALYTICS))
        assertTrue(readBack())
    }

    @Test
    fun offThenOnAfterADownloadIsStoredAsOn() {
        logInToAnObject()

        tapOffThenOnWhileTheFirstWriteIsHeld()

        awaitSynced()
        assertEquals(true, stored()?.opt(ANALYTICS))
        assertEquals(true, onServer()?.opt(ANALYTICS))
        assertTrue(readBack())
    }

    @Test
    fun offThenOnBeforeTheDownloadIsStoredAsOn() {
        logInWithoutADownload()

        tapOffThenOnWhileTheFirstWriteIsHeld()

        assertEquals(null, stored()?.opt(ANALYTICS))
        server.releaseReplies(pauseMillis = 5)
        awaitSynced()
        assertEquals(null, onServer()?.opt(ANALYTICS))
        assertTrue(readBack())
    }

    @Test
    fun aSecondSearchWhileLoggedOutIsStoredAfterTheFirst() {
        app.logOut()

        searchTwiceWhileTheFirstWriteIsHeld()

        assertEquals(listOf("second", "first"), searches(stored()))
    }

    // The second search is read before the first is stored, so it lacks the first. What counts here is which is last.
    @Test
    fun aSecondSearchAfterADownloadIsStoredAfterTheFirst() {
        logInToAnObject()

        searchTwiceWhileTheFirstWriteIsHeld()

        awaitSynced()
        assertEquals("second", searches(stored()).first())
        assertEquals("second", searches(onServer()).first())
    }

    @Test
    fun aSecondSearchBeforeTheDownloadIsStoredAfterTheFirst() {
        logInWithoutADownload()

        searchTwiceWhileTheFirstWriteIsHeld()

        assertEquals(listOf("second", "first"), searches(stored()))
        server.releaseReplies(pauseMillis = 5)
        awaitSynced()
        assertEquals(listOf("second", "first"), searches(onServer()))
    }

    @Test
    fun aSaveAfterOneThatFoundNoRoomIsStored() {
        app.logOut()
        val write = holdTheNextWrite()
        repository.setAnalyticsEnabled(false)
        write.awaitThread()
        failsNextWrite.set(true)
        write.release()
        RobolectricTestSync.awaitQuiet()

        runBlocking { repository.addRecentSearch("after", 0) }
        RobolectricTestSync.awaitQuiet()

        assertEquals(listOf("after"), searches(stored()))
    }

    @Test
    fun aLogoutDropsTheSavesThatWait() {
        app.logOut()
        val write = holdTheNextWrite()
        repository.setAnalyticsEnabled(false)
        write.awaitThread()
        runBlocking { repository.addRecentSearch("waiting", 0) }

        app.logOut()
        reachedTheDatabase.clear()
        write.release()
        RobolectricTestSync.awaitQuiet()

        // The app saves the "off" again, as the device's choice. Nothing of the saves that waited may be stored.
        assertEquals(emptyList<String>(), reachedTheDatabase.filter { "waiting" in it })
        assertEquals(emptyList<String>(), searches(stored()))
    }

    // Simperium's code is not the only one that can throw in a write
    @Test
    fun aSaveAfterOneThatThrewIsStored() {
        app.logOut()
        val write = holdTheNextWrite()
        repository.setAnalyticsEnabled(false)
        write.awaitThread()
        runBlocking { repository.addRecentSearch("after", 0) }
        write.failure = IllegalStateException(BUG)
        write.release()
        RobolectricTestSync.awaitQuiet()

        assertEquals(listOf("after"), searches(stored()))
        assertEquals(listOf(BUG), crashes.map { it.message })
        crashes.clear()
    }

    @Test
    fun aShutDownPoolDropsTheSavesThatWaitAndTakesNoMore() {
        app.logOut()
        val write = holdTheNextWrite()
        repository.setAnalyticsEnabled(false)
        write.awaitThread()
        runBlocking { repository.addRecentSearch("waiting", 0) }
        app.pool.shutdown()
        write.release()
        RobolectricTestSync.awaitQuiet()

        assertEquals(emptyList<String>(), searches(stored()))
        assertThrows(RejectedExecutionException::class.java) { repository.setAnalyticsEnabled(true) }
    }

    // A download writes over a new object without merging, so a save must not pass one that waits for the pool
    @Test
    fun aSaveDoesNotPassADownloadThatWaits() {
        server.await {
            server.change(
                server.account(ACCOUNT),
                Preferences.BUCKET_NAME,
                PREFERENCES_OBJECT_KEY,
                JSONObject().put(ANALYTICS, true),
            )
        }
        logInWithoutADownload()
        val threads = List(app.pool.corePoolSize) { CountDownLatch(1) }
        threads.forEach { thread -> app.pool.execute { thread.await() } }
        server.releaseReplies(pauseMillis = 5)
        app.waitUntil("the download waits") { app.pool.queue.isNotEmpty() }
        RobolectricTestSync.awaitQuiet()

        runBlocking { repository.addRecentSearch("mine", 0) }
        RobolectricTestSync.awaitQuiet()
        threads.first().countDown()
        RobolectricTestSync.awaitQuiet()
        threads.forEach { it.countDown() }

        awaitSynced()
        assertEquals(listOf("mine"), searches(stored()))
        assertEquals(listOf("mine"), searches(onServer()))
    }

    private fun logInToAnObject() {
        server.await {
            server.change(
                server.account(ACCOUNT),
                Preferences.BUCKET_NAME,
                PREFERENCES_OBJECT_KEY,
                JSONObject().put(ANALYTICS, true),
            )
        }
        app.logIn(ACCOUNT)
        app.waitUntil("the preferences are downloaded") { preferences.containsKey(PREFERENCES_OBJECT_KEY) }
        app.awaitChangeThread(Preferences.BUCKET_NAME)
        RobolectricTestSync.awaitQuiet()
    }

    private fun logInWithoutADownload() {
        app.logOut()
        server.holdsReplies = true
        app.logIn(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
    }

    private fun tapOffThenOnWhileTheFirstWriteIsHeld() = twiceWhileTheFirstWriteIsHeld(
        { repository.setAnalyticsEnabled(false) },
        { repository.setAnalyticsEnabled(true) },
    )

    private fun searchTwiceWhileTheFirstWriteIsHeld() = twiceWhileTheFirstWriteIsHeld(
        { runBlocking { repository.addRecentSearch("first", 0) } },
        { runBlocking { repository.addRecentSearch("second", 0) } },
    )

    private fun twiceWhileTheFirstWriteIsHeld(first: () -> Unit, second: () -> Unit) {
        val write = holdTheNextWrite()
        first()
        write.awaitThread()
        second()
        // Without an order, the second is stored by now.
        RobolectricTestSync.awaitQuiet()
        write.release()
        RobolectricTestSync.awaitQuiet()
    }

    /** Below the guard, as a full database is. */
    @Suppress("UNCHECKED_CAST")
    private fun failingOnDemand(store: BucketStore<*>): BucketStore<*> {
        val real = store as BucketStore<Syncable>
        return object : BucketStore<Syncable> by real {
            override fun save(note: Syncable, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                if (failsNextWrite.getAndSet(false)) throw SQLiteFullException("No room")
                json?.let(reachedTheDatabase::add)
                real.save(note, key, json, indexes)
            }
        }
    }

    private fun holdTheNextWrite(): HeldWrite {
        val store = ReflectionHelpers.getField<BucketStore<Preferences>>(preferences, "mStorage")
        return HeldWrite(store).also {
            held = it
            ReflectionHelpers.setField(preferences, "mStorage", it)
        }
    }

    private fun awaitSynced() {
        app.waitUntil("everything is synced") {
            preferences.hasChangeVersion() && app.allWaitingChanges().isEmpty()
        }
        RobolectricTestSync.awaitQuiet()
    }

    private fun stored(): JSONObject? = try {
        preferences.get(PREFERENCES_OBJECT_KEY).diffableValue
    } catch (missing: BucketObjectMissingException) {
        null
    }

    private fun onServer(): JSONObject? = server.await {
        server.account(ACCOUNT).entitiesOf(Preferences.BUCKET_NAME)[PREFERENCES_OBJECT_KEY]?.data
    }

    private fun readBack() = runBlocking { repository.isAnalyticsEnabled() }

    private fun searches(properties: JSONObject?): List<String> {
        val searches = properties?.optJSONArray("recent_searches") ?: JSONArray()
        return List(searches.length()) { searches.getString(it) }
    }

    /** Keeps the first write from starting until [release]. */
    private class HeldWrite(private val store: BucketStore<Preferences>) : BucketStore<Preferences> by store {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        @Volatile
        private var isFirst = true

        /** What the held write throws instead of storing. */
        @Volatile
        var failure: RuntimeException? = null

        override fun save(
            note: Preferences,
            key: String?,
            json: String?,
            indexes: List<BucketSchema.Index>?,
        ) {
            if (isFirst) {
                isFirst = false
                reached.countDown()
                released.await()
                failure?.let { throw it }
            }

            store.save(note, key, json, indexes)
        }

        fun awaitThread() = assertTrue("The write didn't start", reached.await(5, TimeUnit.SECONDS))

        fun release() = released.countDown()
    }

    companion object {
        private const val ACCOUNT = "owner"
        private const val ANALYTICS = "analytics_enabled"
        private const val BUG = "A bug in a write"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // Simperium's client loads a key store of a version that Robolectric's Bouncy Castle refuses by default.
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
