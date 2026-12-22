package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Change
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimerTask
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.RejectedExecutionException

/**
 * What is typed here reaches the server once, and only in the login it was typed in. Every test covers the app's four
 * buckets, over Simperium's own client, sockets, channels and database. Only the server is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChangesAfterLoginTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null
    private val servers = ArrayList<FakeSimperiumServer>()
    private val apps = ArrayList<SyncedApp>()
    private val server = newServer()

    @Before
    fun collectCrashes() {
        defaultCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, crash ->
            // A thread left from an earlier test can find that test's pool stopped.
            if (crash !is RejectedExecutionException) {
                crashes.add(crash)
            }
        }
    }

    @After
    fun stopThreads() {
        // Stopping the threads makes more.
        val crashesInTest = crashes.toList()
        apps.forEach { it.kill() }
        servers.forEach { it.stop() }
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        assertEquals(emptyList<Throwable>(), crashesInTest)
    }

    @Test
    fun aNoteSavedTwiceBeforeTheServerAcceptsTheNextLoginKeepsItsNewestText() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        app.logOut()
        logInWithoutAReply(app)

        app.write("typed", "first")
        awaitOnServer(app, "typed", "first")
        app.write("typed", "second")
        server.releaseReplies(pauseMillis = 20)

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(List(app.buckets.size) { "second" }, app.buckets.values.map { app.content(it, "typed") })
        assertNothingIsWaiting(app)
    }

    // The preferences have the same key in every account, and tags with the same name do.
    @Test
    fun changesTheServerNeverAnsweredAreForgottenAndDoNotHoldBackTheNextLoginsWithTheSameKey() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        server.holdsAnswers = true
        app.write("same", "old")
        app.write("deleted", "old")
        awaitOnServer(app, "deleted", "old", OLD_ACCOUNT)
        app.write("same", "old, changed")
        app.delete("deleted")
        val oldChanges = app.allWaitingChanges()
        val sentChanges = app.buckets.keys.flatMap { app.sentChanges(it).values }
        assertEquals("two sent and two waiting in every bucket", 4 * app.buckets.size, oldChanges.size)

        app.logOut()
        server.requests.clear()
        server.holdsAnswers = false
        logInWithoutAReply(app)
        app.write("same", "new")
        awaitOnServer(app, "same", "new")
        assertEquals("still sent again", emptyList<Change>(), sentChanges.filter { it.timer.cancel() })
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
        assertNotSent(oldChanges)
    }

    // As with a tag of the same name in both accounts.
    @Test
    fun aDeleteThatIsOnlyTakenUpAfterTheLogoutDoesNotReachTheNextAccount() {
        server.await {
            for ((account, bucket) in listOf(OLD_ACCOUNT, OTHER_ACCOUNT).flatMap { a -> BUCKETS.map { a to it } }) {
                change(account, bucket, "shared", "in $account")
            }
        }
        val app = newApp().syncedWith(OLD_ACCOUNT)
        app.disconnect()
        app.delete("shared")
        app.logOut()
        app.takeUpQueuedChanges()
        val oldChanges = app.buckets.keys.flatMap { app.sentChanges(it).values }
        assertEquals(List(app.buckets.size) { "shared" }, oldChanges.map { it.key })
        val timers = oldChanges.map { it.timer }

        server.requests.clear()
        app.logIn(OTHER_ACCOUNT)
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals("still sent again", emptyList<TimerTask>(), timers.filter { it.cancel() })
        // As if they had just gone off when they were stopped.
        timers.forEach { it.run() }

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(List(app.buckets.size) { "in other" }, app.buckets.values.map { app.content(it, "shared") })
        assertNothingIsWaiting(app)
        assertNotSent(oldChanges)
    }

    @Test
    fun changesLeftInTheQueueDoNotThrowOutWhatTheNextLoginIsAboutToSend() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        server.holdsAnswers = true
        app.write("same", "old")
        awaitOnServer(app, "same", "old", OLD_ACCOUNT)
        app.logOut()
        // The socket's thread had just taken these when the logout came, see LogoutDuringSyncTest.
        server.await {
            for (bucket in app.buckets.keys) {
                val change = change(OLD_ACCOUNT, bucket, "same", "changed elsewhere")
                app.channel(bucket).receiveMessage("c:" + JSONArray(listOf(change)))
            }
        }

        server.requests.clear()
        server.holdsAnswers = false
        logInWithoutAReply(app)
        app.write("same", "new")
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(List(app.buckets.size) { "new" }, app.buckets.values.map { app.content(it, "same") })
        assertNothingIsWaiting(app)
        assertEquals("asked for the old account's", emptyList<String>(), server.requests.filter { ":e:same." in it })
    }

    // Its bucket's thread can still be busy with what came before the logout. Simperium tries again five seconds later.
    @Test
    fun aChangeThatSimperiumTookUpBeforeThereWasAConnectionIsStillSent() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        app.logOut()
        app.write("typed", "new")
        app.takeUpQueuedChanges()
        assertEquals(List(app.buckets.size) { setOf("typed") }, app.buckets.keys.map { app.sentChanges(it).keys })

        app.logIn(OTHER_ACCOUNT)

        awaitOnServer(app, "typed", "new")
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    @Test
    fun onlyTheNextLoginsChangesAreLeftWhenTheProcessIsKilled() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        server.holdsAnswers = true
        app.write("same", "old")
        app.write("$OLD_ACCOUNT-0", "old, changed")
        awaitOnServer(app, "$OLD_ACCOUNT-0", "old, changed", OLD_ACCOUNT)
        app.write("same", "old, changed")
        app.logOut()
        assertEquals("after the logout", noChanges(app), app.buckets.keys.associateWith { app.storedChanges(it) })

        logInWithoutAReply(app)
        app.write("same", "new")
        awaitOnServer(app, "same", "new")
        app.write("same", "new, changed")
        app.write("$OTHER_ACCOUNT-new", "new")
        awaitOnServer(app, "$OTHER_ACCOUNT-new", "new")
        assertWaitingChangesAreStored(app)
        // Now every bucket's thread knows of the login.
        server.releaseReplies(pauseMillis = 5)
        app.waitUntil("everything is downloaded") {
            app.buckets.values.all { app.content(it, "$OTHER_ACCOUNT-2") != null }
        }
        assertWaitingChangesAreStored(app)

        app.disconnect()
        app.kill()
        server.holdsAnswers = false
        val nextApp = newApp()
        nextApp.start()

        nextApp.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(
            List(app.buckets.size) { "new, changed" },
            nextApp.buckets.values.map { nextApp.content(it, "same") }
        )
        assertEquals("after the restart", noChanges(app), app.buckets.keys.associateWith { nextApp.storedChanges(it) })
    }

    @Test
    fun aStartWithAStoredLoginSendsWhatSimperiumDoesByItself() =
        assertSendsWhatSimperiumDoesByItself(isRestarted = true, hasLoggedOut = false)

    @Test
    fun aNewConnectionSendsWhatSimperiumDoesByItself() =
        assertSendsWhatSimperiumDoesByItself(isRestarted = false, hasLoggedOut = false)

    @Test
    fun aNewConnectionAfterTheSecondLoginSendsWhatSimperiumDoesByItself() =
        assertSendsWhatSimperiumDoesByItself(isRestarted = false, hasLoggedOut = true)

    @Test
    fun aKeyThatLooksLikeAMarkersDoesNotStopTheSync() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        app.logOut()
        app.logIn(OTHER_ACCOUNT)
        app.assertSyncedWith(OTHER_ACCOUNT)

        server.await {
            val keys = listOf("login/", "login/x", "login/99999999999", "login/-1", "login/0", "login/1", "login/7")
            for (bucket in app.buckets.keys) {
                for (key in keys) {
                    send(bucket, change(OTHER_ACCOUNT, bucket, key, null))
                }
                send(bucket, change(OTHER_ACCOUNT, bucket, "later", "arrives"))
            }
        }

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(List(app.buckets.size) { "arrives" }, app.buckets.values.map { app.content(it, "later") })
    }

    /**
     * Changes entities offline while another device does, and compares what the app then sends with what it does
     * without [BackgroundWrites]: first it asks for the missed changes, and only after those come its own.
     */
    private fun assertSendsWhatSimperiumDoesByItself(isRestarted: Boolean, hasLoggedOut: Boolean) {
        val (expected, actual) = listOf(false, true).map { isGuarded ->
            val server = newServer()
            val files = OwnFiles(context, "guarded-$isGuarded-")
            var app = newApp(server, files, isGuarded).syncedWith(OLD_ACCOUNT)
            val account = if (hasLoggedOut) OTHER_ACCOUNT else OLD_ACCOUNT

            if (hasLoggedOut) {
                app.logOut()
                app.logIn(account)
                app.assertSyncedWith(account)
            }

            app.disconnect()
            app.write("$account-0", "$account here")
            app.write("offline", "new")
            // Simperium itself loses one of these with the process.
            if (!isRestarted) app.delete("$account-2")
            server.await {
                for (bucket in app.buckets.keys) {
                    server.change(server.account(account), bucket, "$account-0", content("$account there"))
                    server.change(server.account(account), bucket, "$account-1", content("changed there"))
                }
                server.lookupMillis = LOOKUP_MILLIS
                server.requests.clear()
            }

            if (isRestarted) {
                app.kill()
                app = newApp(server, files, isGuarded)
                app.start()
            } else {
                app.reconnect()
            }

            app.assertSyncedWith(account)
            val requests = server.await { server.requestsByBucket().filterKeys { it in app.buckets } }
            // Simperium reads the changes from its database in no particular order.
            if (isRestarted) requests.mapValues { (_, sent) -> sent.take(1) + sent.drop(1).sorted() } else requests
        }

        assertEquals("buckets", 4, expected.size)
        assertEquals(expected, actual)
    }

    private fun assertNothingIsWaiting(app: SyncedApp) {
        assertEquals("waiting", emptyList<Change>(), app.allWaitingChanges())
        assertEquals("stored", noChanges(app), app.buckets.keys.associateWith { app.storedChanges(it) })
    }

    private fun assertWaitingChangesAreStored(app: SyncedApp) {
        val waiting = app.buckets.keys.associateWith { app.sentChanges(it).values.ids() to app.queuedChanges(it).ids() }
        val counts = waiting.values.map { (sent, queued) -> sent.size to queued.size }
        assertEquals("sent and queued", List(app.buckets.size) { 2 to 1 }, counts)
        assertEquals(waiting, app.buckets.keys.associateWith { app.storedChanges(it) })
    }

    private fun assertNotSent(changes: List<Change>) {
        val sent = server.requests.filter { request -> changes.any { it.changeId in request } }
        assertEquals("sent", emptyList<String>(), sent)
    }

    private fun noChanges(app: SyncedApp) = app.buckets.keys.associateWith { emptySet<String>() to emptySet<String>() }

    private fun newServer() = FakeSimperiumServer().also { server ->
        servers.add(server)
        server.await {
            for (account in listOf(OLD_ACCOUNT, OTHER_ACCOUNT)) {
                for (bucket in BUCKETS) {
                    repeat(3) { number ->
                        server.change(server.account(account), bucket, "$account-$number", content("$account $number"))
                    }
                }
            }
        }
    }

    private fun newApp(
        server: FakeSimperiumServer = this.server,
        files: Context = context,
        isGuarded: Boolean = true,
    ) = SyncedApp(files, server, isGuarded).also { apps.add(it) }

    private fun SyncedApp.syncedWith(account: String) = apply {
        logIn(account)
        assertSyncedWith(account)
    }

    /** Logs in to the other account. The channels have asked for that, but the server's reply takes a while. */
    private fun logInWithoutAReply(app: SyncedApp) {
        server.holdsReplies = true
        app.logIn(OTHER_ACCOUNT)
        app.waitUntil("every channel has started") {
            server.await {
                val socket = server.socket
                socket.buckets.size == app.buckets.size && socket.account === server.account(OTHER_ACCOUNT)
            }
        }
    }

    private fun awaitOnServer(app: SyncedApp, key: String, text: String, account: String = OTHER_ACCOUNT) =
        app.waitUntil("the server has $key") {
            server.await {
                app.buckets.keys.all { server.account(account).entitiesOf(it)[key]?.data?.getString("content") == text }
            }
        }

    private fun change(account: String, bucket: String, key: String, text: String?): JSONObject =
        server.change(server.account(account), bucket, key, text?.let(::content))

    private fun send(bucket: String, change: JSONObject) =
        server.socket.receive(bucket, "c:" + JSONArray(listOf(change)))

    private fun content(text: String): JSONObject = JSONObject().put("content", text)

    /** Keeps what a process stores apart from another's. */
    private class OwnFiles(context: Context, private val prefix: String) : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this

        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
        ): SQLiteDatabase = super.openOrCreateDatabase(prefix + name, mode, factory)

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences(prefix + name, mode)
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val OLD_ACCOUNT = "old"
        private const val OTHER_ACCOUNT = "other"
        private const val LOOKUP_MILLIS = 100L
        private val BUCKETS = listOf("note", "tag", "preferences", "account")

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
