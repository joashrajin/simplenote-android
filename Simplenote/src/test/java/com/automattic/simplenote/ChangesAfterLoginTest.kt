package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.Change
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
import org.robolectric.util.ReflectionHelpers
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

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
        awaitTakenUp(app, "typed")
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
        postponeRetries(sentChanges)

        app.logOut()
        server.requests.clear()
        server.holdsAnswers = false
        logInWithoutAReply(app)
        app.write("same", "new")
        server.releaseReplies(pauseMillis = 5)
        awaitOnServer(app, "same", "new")
        assertEquals("still sent again", emptyList<Change>(), sentChanges.filter { it.timer.cancel() })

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

    // The first login of an installed app comes after a logout, which NotesActivity does before it asks for one.
    @Test
    fun aNoteWrittenAndDeletedDuringTheFirstDownloadIsDeletedOnTheServer() {
        val app = newApp()
        app.logOut()
        logInWithoutAReply(app)
        app.write("typed", "new")
        app.delete("typed")
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List<String?>(BUCKETS.size) { null }, textsOnServer("typed"))
        assertNothingIsWaiting(app)
    }

    @Test
    fun aNoteWrittenAndDeletedDuringTheDownloadOfTheSecondLoginIsDeletedOnTheServer() {
        val app = newAppLoggedOutDuringTheFirstDownload { emptyList() }
        logInWithoutAReply(app)
        app.write("typed", "new")
        app.delete("typed")
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List<String?>(BUCKETS.size) { null }, textsOnServer("typed"))
        assertNothingIsWaiting(app)
    }

    @Test
    fun aNoteWrittenInTwoLoginsThatNeverFinishedDownloadingKeepsItsNewestText() {
        val app = newApp()
        app.logOut()
        assertTheTextOfTheLastOfTwoLoginsIsSent(app)
    }

    @Test
    fun aNoteWrittenInTwoOfThreeLoginsThatNeverFinishedDownloadingKeepsItsNewestText() =
        assertTheTextOfTheLastOfTwoLoginsIsSent(newAppLoggedOutDuringTheFirstDownload { emptyList() })

    private fun assertTheTextOfTheLastOfTwoLoginsIsSent(app: SyncedApp) {
        logInWithoutAReply(app)
        server.await { app.buckets.keys.forEach { server.socket.receive(it, "auth:$OTHER_ACCOUNT") } }
        app.write("typed", "first")
        app.logOut()
        logInWithoutAReply(app)
        app.write("typed", "second")
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List(BUCKETS.size) { "second" }, textsOnServer("typed"))
        assertNothingIsWaiting(app)
    }

    // Tags and the preferences have the same key in both accounts. The old account's change doesn't fit the new entity.
    @Test
    fun aDeleteThatAnOldChangeThrewOutIsStillSent() {
        val key = "$OTHER_ACCOUNT-0"
        val app = newAppLoggedOutDuringTheFirstDownload { listOf(changeOldAccountsAtAnotherVersion(it, key)) }
        logInWithoutAReply(app)
        downloadFirst(app, key)
        app.delete(key)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List<String?>(BUCKETS.size) { null }, textsOnServer(key))
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    @Test
    fun aChangeAndADeleteThatAnOldChangeThrewOutLeaveNothingOnTheServer() {
        val key = "$OTHER_ACCOUNT-0"
        val app = newAppLoggedOutDuringTheFirstDownload { listOf(changeOldAccountsAtAnotherVersion(it, key)) }
        logInWithoutAReply(app)
        downloadFirst(app, key)
        app.write(key, "changed here")
        app.delete(key)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List<String?>(BUCKETS.size) { null }, textsOnServer(key))
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // This one fits, as the entities have the same version and text, so Simperium keeps what waits.
    @Test
    fun whatAnOldChangeLeftInTheQueueIsNotQueuedAgain() {
        val key = "$OTHER_ACCOUNT-0"
        val app = newAppLoggedOutDuringTheFirstDownload { bucket ->
            change(OLD_ACCOUNT, bucket, key, "$OTHER_ACCOUNT 0")
            listOf(change(OLD_ACCOUNT, bucket, key, "old"))
        }
        logInWithoutAReply(app)
        downloadFirst(app, key)
        app.write(key, "changed here")
        app.write("typed", "new")
        // The app looks a note up to index its tags once it has changed. From outside that looks like another change.
        val kept = app.buckets.keys.flatMap { bucket ->
            app.queuedChanges(bucket).filter { it.key == "typed" || bucket != "note" }
        }.ids()
        assertEquals("kept", 2 * app.buckets.size - 1, kept.size)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals(List(BUCKETS.size) { "changed here" }, textsOnServer(key))
        assertEquals("kept and not sent", emptySet<String>(), kept - sentChangeIds())
        assertEquals("sent", 2 * app.buckets.size, sentChangeIds().size)
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // Simperium sends a change that the server refused with one of these again, in place of a newer one of that key.
    @Test
    fun anOldChangeThatTheServerRefusedDoesNotReplaceTheNextLogins() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        server.holdsAnswers = true
        val keys = mapOf("wrong-version" to 405, "wrong-diff" to 440, "changed-elsewhere" to 405)
        keys.keys.forEach { app.write(it, "old") }
        keys.keys.forEach { awaitOnServer(app, it, "old", OLD_ACCOUNT) }
        val oldChanges = app.allWaitingChanges()
        app.logOut()
        // The socket's thread had just taken these when the logout came, see LogoutDuringSyncTest.
        server.await {
            for (bucket in app.buckets.keys) {
                val change = change(OLD_ACCOUNT, bucket, "changed-elsewhere", "there")
                val refusals = app.sentChanges(bucket).map { (key, sent) ->
                    JSONObject().put("clientid", "this-device").put("id", key).put("error", keys.getValue(key))
                        .put("ccids", JSONArray(listOf(sent.changeId)))
                }
                app.channel(bucket).receiveMessage("c:" + JSONArray(listOf(change) + refusals))
            }
        }

        server.requests.clear()
        server.holdsAnswers = false
        logInWithoutAReply(app)
        keys.keys.forEach { app.write(it, "new") }
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        keys.keys.forEach { assertEquals(it, List(BUCKETS.size) { "new" }, textsOnServer(it)) }
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
        assertNotSent(oldChanges)
    }

    @Test
    fun aChangeTakenUpWithoutAConnectionIsForgottenAfterAnotherLogout() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        app.logOut()
        val keys = listOf("same", "changed-elsewhere")
        keys.forEach { app.write(it, "first") }
        app.takeUpQueuedChanges()
        val oldChanges = app.allWaitingChanges()
        assertEquals("taken up", keys.size * app.buckets.size, app.buckets.keys.sumOf { app.sentChanges(it).size })
        // The socket's thread had just taken this when the logout came, see LogoutDuringSyncTest.
        server.await {
            for (bucket in app.buckets.keys) {
                val change = changeOldAccountsAtAnotherVersion(bucket, "changed-elsewhere")
                app.channel(bucket).receiveMessage("c:" + JSONArray(listOf(change)))
            }
        }
        // Only when the test says so.
        val timers = oldChanges.map { it.timer }.onEach { it.cancel() }
        app.logIn(OTHER_ACCOUNT)
        // The marker comes after the download, and the thread queues the change again when it gets there.
        app.waitUntil("every bucket's thread knows of the login") {
            app.buckets.all { (name, bucket) ->
                app.content(bucket, "$OTHER_ACCOUNT-2") != null && app.receivedChanges(name).isEmpty() &&
                    app.queuedChanges(name).isNotEmpty()
            }
        }
        // Whether Simperium dropped this one can't be seen from outside, so it's queued again. The other is left alone.
        assertEquals(
            List(app.buckets.size) { listOf("changed-elsewhere") },
            app.buckets.keys.map { bucket -> app.queuedChanges(bucket).map { it.key } },
        )

        app.logOut()
        server.requests.clear()
        logInWithoutAReply(app)
        keys.forEach { app.write(it, "second") }
        server.holdsAnswers = true
        server.releaseReplies(pauseMillis = 5)
        keys.forEach { awaitOnServer(app, it, "second") }
        // Before the answer, so that an old change still has something to send.
        timers.forEach { it.run() }
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }

        settle(app)
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
        assertNotSent(oldChanges)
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
        val oldChanges = app.allWaitingChanges()
        postponeRetries(app.buckets.keys.flatMap { app.sentChanges(it).values })
        app.logOut()
        assertEquals("after the logout", noChanges(app), app.buckets.keys.associateWith { app.storedChanges(it) })

        logInWithoutAReply(app)
        app.write("same", "new")
        awaitTakenUp(app, "same", oldChanges)
        app.write("same", "new, changed")
        app.write("$OTHER_ACCOUNT-new", "new")
        awaitTakenUp(app, "$OTHER_ACCOUNT-new")
        assertWaitingChangesAreStored(app)
        // Now every bucket's thread knows of the login, and the server gets what was taken up.
        server.releaseReplies(pauseMillis = 5)
        app.waitUntil("everything is downloaded") {
            app.buckets.values.all { app.content(it, "$OTHER_ACCOUNT-2") != null }
        }
        awaitOnServer(app, "same", "new, changed")
        awaitOnServer(app, "$OTHER_ACCOUNT-new", "new")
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

    // As after an installation: NotesActivity logs out before it asks for a login. Nothing old can be in a queue then.
    @Test
    fun theFirstLoginOfAProcessSendsWhatSimperiumDoesByItself() {
        val (expected, actual) = listOf(false, true).map { isGuarded ->
            val server = newServer()
            val app = newApp(server, OwnFiles(context, "guarded-$isGuarded-"), isGuarded)
            app.logOut()
            server.holdsReplies = true
            app.logIn(OTHER_ACCOUNT)
            awaitStart(app, OTHER_ACCOUNT, earlierSockets = 0, server)
            server.await { app.buckets.keys.forEach { server.socket.receive(it, "auth:$OTHER_ACCOUNT") } }
            val received = app.buckets.keys.associateWith { app.receivedChanges(it).size }

            app.write("typed", "new")
            app.write("deleted", "new")
            app.delete("deleted")
            app.write("typed", "new, changed")
            server.releaseReplies(pauseMillis = 5)
            app.assertSyncedWith(OTHER_ACCOUNT)
            // Its thread knows whose changes these are.
            server.await {
                for (bucket in app.buckets.keys) {
                    val account = server.account(OTHER_ACCOUNT)
                    val change = server.change(account, bucket, "$OTHER_ACCOUNT-0", content("there"))
                    server.socket.receive(bucket, "c:" + JSONArray(listOf(change)))
                }
            }
            app.assertSyncedWith(OTHER_ACCOUNT)
            received to server.await { server.requestsByBucket().filterKeys { it in app.buckets } }
        }

        assertEquals("buckets", BUCKETS.size, expected.second.size)
        assertEquals(expected, actual)
    }

    // Nothing in this process has told the threads that these are old.
    @Test
    fun changesOfAnEarlierProcessAreNotSentByTheFirstLoginAfterALogout() {
        val firstApp = newApp().syncedWith(OLD_ACCOUNT)
        server.holdsAnswers = true
        firstApp.write("$OTHER_ACCOUNT-0", "old")
        awaitOnServer(firstApp, "$OTHER_ACCOUNT-0", "old", OLD_ACCOUNT)
        firstApp.write("$OTHER_ACCOUNT-1", "old")
        awaitOnServer(firstApp, "$OTHER_ACCOUNT-1", "old", OLD_ACCOUNT)
        firstApp.delete("$OTHER_ACCOUNT-1")
        firstApp.disconnect()
        firstApp.kill()
        server.holdsAnswers = false

        val app = newApp()
        val oldChanges = app.allWaitingChanges()
        assertEquals("sent and queued in every bucket", 3 * app.buckets.size, oldChanges.size)
        app.logOut()
        server.requests.clear()
        app.logIn(OTHER_ACCOUNT)

        app.assertSyncedWith(OTHER_ACCOUNT)
        settle(app)
        assertEquals("still sent again", emptyList<Change>(), oldChanges.filter { it.timer.cancel() })
        assertNothingIsWaiting(app)
        assertNotSent(oldChanges)
    }

    // The answer to it used to arrive before the download was done, which then set the change version back.
    @Test
    fun textTypedBeforeTheConnectionDoesNotComeBackOverNewerOfflineText() {
        val app = newAppLoggedOutAfterASync()
        app.write("typed", "first")
        logInWithoutAReply(app)
        server.releaseReplies(pauseMillis = 20)

        assertTextTypedOfflineIsKept(app)
    }

    @Test
    fun textTypedDuringTheDownloadDoesNotComeBackOverNewerOfflineText() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        app.write("typed", "first")
        awaitTakenUp(app, "typed")
        server.releaseReplies(pauseMillis = 20)

        assertTextTypedOfflineIsKept(app)
    }

    @Test
    fun aNoteTypedBeforeTheConnectionAndDeletedOfflineStaysDeleted() {
        val app = newAppLoggedOutAfterASync()
        app.write("typed", "first")
        logInWithoutAReply(app)
        server.releaseReplies(pauseMillis = 20)
        settle(app)
        app.assertSyncedWith(OTHER_ACCOUNT)

        app.disconnect()
        app.delete("typed")
        reconnect(app)

        settle(app)
        assertEquals(List<String?>(BUCKETS.size) { null }, textsOnServer("typed"))
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // The download had the older version, and stored it after the change.
    @Test
    fun aNoteChangedElsewhereDuringTheDownloadOfTheSecondLoginHasThatText() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(
            List(app.buckets.size) { "there" },
            app.buckets.values.map { app.content(it, "$OTHER_ACCOUNT-1") },
        )
    }

    // Out of order they don't fit, and Simperium asks for the entity again.
    @Test
    fun whatArrivesDuringTheDownloadOfTheSecondLoginIsAppliedInOrder() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        server.requests.clear()
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        changeElsewhere("$OTHER_ACCOUNT-2", null)
        changeElsewhere("$OTHER_ACCOUNT-1", "there, changed")
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OTHER_ACCOUNT)
        val requests = server.requests.filter { ":e:$OTHER_ACCOUNT-1." in it }
        assertEquals("asked for once, by the download", app.buckets.size, requests.size)
    }

    // With nothing to download the end comes on the socket's thread.
    @Test
    fun aSecondLoginToAnEmptyAccountGetsWhatIsAddedLater() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app, EMPTY_ACCOUNT)
        server.releaseReplies(pauseMillis = 5)

        changeElsewhere("added", "there", EMPTY_ACCOUNT)

        app.assertSyncedWith(EMPTY_ACCOUNT)
    }

    @Test
    fun aDownloadThatLosesItsConnectionStartsAgainAndEndsUpWithTheLatest() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        downloadFirst(app, "$OTHER_ACCOUNT-0")
        // These arrive before the connection is lost. The third change to this doesn't.
        server.await {
            for (bucket in app.buckets.keys) {
                send(bucket, change(OTHER_ACCOUNT, bucket, "$OTHER_ACCOUNT-0", null))
                send(bucket, change(OTHER_ACCOUNT, bucket, "$OTHER_ACCOUNT-1", "there"))
            }
        }
        app.disconnect()
        server.await {
            server.loseReplies()
            app.buckets.keys.forEach { change(OTHER_ACCOUNT, it, "$OTHER_ACCOUNT-1", "there, changed") }
        }
        assertEquals("still downloading", null, app.content(app.buckets.getValue("note"), "$OTHER_ACCOUNT-2"))

        reconnect(app)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertEquals(
            "change versions",
            server.await { app.buckets.keys.map { server.account(OTHER_ACCOUNT).changeVersion(it) } },
            app.buckets.values.map { it.changeVersion },
        )
        // Every bucket's thread knows of the login.
        changeElsewhere("$OTHER_ACCOUNT-2", "later")
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // Tags and the preferences have the same key in both accounts.
    @Test
    fun whatALoginThatEndsDuringItsDownloadReceivedDoesNotReachTheNextOne() {
        server.await {
            for ((account, bucket) in listOf(OLD_ACCOUNT, OTHER_ACCOUNT).flatMap { a -> BUCKETS.map { a to it } }) {
                change(account, bucket, "shared", "in $account")
            }
        }
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        server.await { app.buckets.keys.forEach { send(it, change(OTHER_ACCOUNT, it, "shared", null)) } }
        app.logOut()

        logInWithoutAReply(app, OLD_ACCOUNT)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        app.assertSyncedWith(OLD_ACCOUNT)
    }

    // As in a first login. Simperium tries to send it at once, and again every five seconds.
    @Test
    fun nothingIsSentDuringTheDownloadOfTheSecondLoginAndItIsAfterwards() {
        val app = newAppLoggedOutAfterASync()
        server.requests.clear()
        logInWithoutAReply(app)
        app.write("typed", "new")
        awaitTakenUp(app, "typed")
        downloadFirst(app, "$OTHER_ACCOUNT-0")

        app.buckets.keys.forEach { app.sentChanges(it).getValue("typed").timer.run() }
        assertEquals("sent during the download", emptySet<String>(), server.await { sentChangeIds() })
        server.releaseReplies(pauseMillis = 5)

        awaitOnServer(app, "typed", "new")
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // The new connection downloads again, and would store what the server has over what was typed since.
    @Test
    fun textTypedDuringADownloadThatLosesItsConnectionDoesNotComeBackOverNewerOfflineText() {
        val app = newAppLoggedOutAfterASync()
        logInWithoutAReply(app)
        app.write("typed", "first")
        awaitTakenUp(app, "typed")
        downloadFirst(app, "$OTHER_ACCOUNT-0")
        app.disconnect()
        server.await { server.loseReplies() }
        app.write("typed", "second")

        reconnect(app)
        server.releaseReplies(pauseMillis = 5)

        settle(app)
        assertEquals("here", List(app.buckets.size) { "second" }, app.buckets.values.map { app.content(it, "typed") })
        assertEquals("on the server", List(BUCKETS.size) { "second" }, textsOnServer("typed"))
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

    // Simperium leaves a change in its list of sent ones if a retry finds that there is nothing to send.
    @Test
    fun aChangeThatSimperiumGaveUpOnDoesNotHoldBackTheNextLoginsWithTheSameKey() {
        val app = newApp().syncedWith(OLD_ACCOUNT)
        writeWhileConnected(app, "typed", "first")
        app.assertSyncedWith(OLD_ACCOUNT)
        app.disconnect()
        app.write("typed", "second")
        app.write("typed", "first")
        app.takeUpQueuedChanges()
        val timers = app.buckets.keys.map { app.sentChanges(it).getValue("typed").timer }
        reconnect(app, OLD_ACCOUNT)
        timers.forEach { it.run() }

        app.logOut()
        app.logIn(OTHER_ACCOUNT)
        app.assertSyncedWith(OTHER_ACCOUNT)
        writeWhileConnected(app, "typed", "new")

        awaitOnServer(app, "typed", "new")
        app.assertSyncedWith(OTHER_ACCOUNT)
        assertNothingIsWaiting(app)
    }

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

    // Simperium writes each downloaded entity twice, in two tasks of its pool, and counts only the first towards the
    // end of the download. The second can be the later one.
    @Test
    fun aNoteDeletedElsewhereDuringTheDownloadStaysDeletedWhenItsSecondWriteIsLate() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY)
        logInWithoutAReply(app)
        changeElsewhere(LAST_KEY, null)
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        secondWrite.open()
        app.awaitIdlePool()

        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    @Test
    fun aTaskOfTheOldLoginThatFinishesLateDoesNotEndTheNextDownload() {
        val app = newAppWithAPool()
        // Holds the last write back until the socket's thread is past it, so that the pool ends the download.
        val lastWrite = app.holdFirstWrite("$OLD_ACCOUNT-2")
        app.logIn(OLD_ACCOUNT)
        lastWrite.await()
        server.await {}
        val indexed = app.holdWhenIndexed()
        lastWrite.open()
        indexed.await()
        app.assertSyncedWith(OLD_ACCOUNT)
        app.logOut()
        logInWithoutAReply(app)

        indexed.open()
        app.awaitIdlePool()
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        changeElsewhere(LAST_KEY, null)
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    @Test
    fun aDownloadEndsWhenItsCountedWriteIsTheLastThingItDoes() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val firstWrite = app.holdFirstWrite(LAST_KEY)
        logInWithoutAReply(app)
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        server.releaseReplies(pauseMillis = 5)
        firstWrite.await()
        Thread.sleep(SETTLE_MILLIS)

        firstWrite.open()

        assertDownloadEnded(app)
    }

    // The new connection finds that it has the entity, and the task of the old one stores the change version.
    @Test
    fun aDownloadWithAWriteStillRunningOnANewConnectionEnds() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val firstWrite = app.holdFirstWrite(LAST_KEY)
        logInWithoutAReply(app)
        server.releaseReplies(pauseMillis = 5)
        firstWrite.await()
        app.disconnect()
        server.holdsReplies = true
        reconnect(app)
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        server.releaseReplies(pauseMillis = 5)

        firstWrite.open()

        assertDownloadEnded(app)
    }

    // Simperium goes on with the same index, and asks again for the entities that it doesn't have.
    @Test
    fun aDownloadThatLosesItsConnectionHalfwayEnds() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        logInWithoutAReply(app)
        downloadFirst(app, "$OTHER_ACCOUNT-0")
        app.disconnect()
        server.await { server.loseReplies() }
        server.holdsReplies = true
        reconnect(app)
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        server.releaseReplies(pauseMillis = 5)

        assertDownloadEnded(app)
    }

    @Test
    fun aNewConnectionBeforeTheEndOfADownloadGoesOnHoldingChanges() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY)
        logInWithoutAReply(app)
        changeElsewhere(LAST_KEY, null)
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        app.disconnect()
        reconnect(app)
        Thread.sleep(SETTLE_MILLIS)
        secondWrite.open()
        app.awaitIdlePool()

        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    // The server doesn't send it again: the download of the second connection is from after it.
    @Test
    fun aDeleteFromALostConnectionIsNotForgottenByAnotherNewConnectionBeforeTheEnd() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY)
        logInWithoutAReply(app)
        downloadFirst(app, "$OTHER_ACCOUNT-0")
        server.await { app.buckets.keys.forEach { send(it, change(OTHER_ACCOUNT, it, "$OTHER_ACCOUNT-0", null)) } }
        app.disconnect()
        server.await { server.loseReplies() }
        reconnect(app)
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        app.disconnect()
        reconnect(app)
        secondWrite.open()
        app.awaitIdlePool()

        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    // The server sends both again to the new connection. Behind a delete that went first, the edit would not apply, and
    // Simperium would then ask the server for the note.
    @Test
    fun aNoteEditedAndThenDeletedElsewhereStaysDeletedAcrossANewConnectionBeforeTheEnd() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY)
        logInWithoutAReply(app)
        changeElsewhere("$OTHER_ACCOUNT-0", "there")
        changeElsewhere("$OTHER_ACCOUNT-0", null)
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        app.disconnect()
        reconnect(app)
        Thread.sleep(SETTLE_MILLIS)
        secondWrite.open()

        assertDownloadEnded(app)
        app.awaitIdlePool()
        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    @Test
    fun nothingIsSentWhileAWriteOfTheDownloadIsStillRunning() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY)
        server.requests.clear()
        logInWithoutAReply(app)
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        // The other buckets are done and send it at once. The reply waits, or write() might not see it wait.
        server.holdsReplies = true
        app.write("typed", "new")
        app.waitUntil("Simperium has taken up typed") { "typed" in app.sentChanges("note") }
        val change = app.sentChanges("note").getValue("typed")
        change.timer.run()
        assertFalse("sent during the download", change.changeId in server.await { sentChangeIds() })
        server.releaseReplies(pauseMillis = 5)
        secondWrite.open()
        app.awaitIdlePool()

        awaitOnServer(app, "typed", "new")
        app.assertSyncedWith(OTHER_ACCOUNT)
    }

    @Test
    fun aTaskThatThrowsDoesNotKeepADownloadFromEnding() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite(LAST_KEY, failure = IllegalStateException("thrown by the test"))
        logInWithoutAReply(app)
        changeElsewhere("$OTHER_ACCOUNT-1", "there")
        server.releaseReplies(pauseMillis = 5)
        awaitVersionStored(app, secondWrite)

        secondWrite.open()

        assertDownloadEnded(app)
        assertEquals(listOf("thrown by the test"), crashes.map { it.message })
        crashes.clear()
    }

    @Test
    fun aTaskOfALoginThatEndedDuringItsDownloadDoesNotHoldBackTheNextOne() {
        val app = newAppWithAPoolLoggedOutAfterASync()
        val secondWrite = app.holdSecondWrite("$OTHER_ACCOUNT-0")
        logInWithoutAReply(app)
        server.releaseReplies(pauseMillis = 5)
        secondWrite.await()
        app.logOut()
        logInWithoutAReply(app, OLD_ACCOUNT)
        changeElsewhere("$OLD_ACCOUNT-1", "there", OLD_ACCOUNT)
        server.releaseReplies(pauseMillis = 5)

        app.assertSyncedWith(OLD_ACCOUNT)

        secondWrite.open()
        app.awaitIdlePool()
        app.assertSyncedWith(OLD_ACCOUNT)
    }

    /** Where a test stops one of Simperium's tasks, until it [open]s this. */
    private class Gate(private val failure: RuntimeException? = null) {
        private val reached = CountDownLatch(1)
        private val opened = CountDownLatch(1)

        fun pass() {
            reached.countDown()
            opened.await(GATE_SECONDS, TimeUnit.SECONDS)
            failure?.let { throw it }
        }

        fun await() = assertTrue("The task got there", reached.await(GATE_SECONDS, TimeUnit.SECONDS))

        fun open() = opened.countDown()
    }

    private fun newAppWithAPool() = SyncedApp(context, server, poolThreads = POOL_THREADS).also { apps.add(it) }

    private fun newAppWithAPoolLoggedOutAfterASync() = newAppWithAPool().syncedWith(OLD_ACCOUNT).apply { logOut() }

    /** The task that writes a downloaded [key] of a note and counts towards the end of the download. */
    private fun SyncedApp.holdFirstWrite(key: String) = Gate().also { gate ->
        afterSaveGhost = { bucket, saved ->
            if (bucket == "note" && saved == key && bucketCalls().firstOrNull()?.methodName == "run") gate.pass()
        }
    }

    /** The other one, which looks for the note before it writes it. */
    private fun SyncedApp.holdSecondWrite(key: String, failure: RuntimeException? = null) = Gate(failure).also { gate ->
        beforeGetGhost = { bucket, read ->
            val calls = bucketCalls()
            val isFromATask = calls.firstOrNull()?.methodName == "get" && calls.getOrNull(1)?.methodName == "run"
            if (bucket == "note" && read == key && isFromATask) gate.pass()
        }
    }

    /** The methods of Simperium's buckets on this thread's stack, the innermost first. */
    private fun bucketCalls() =
        Thread.currentThread().stackTrace.filter { it.className.startsWith("com.simperium.client.Bucket") }

    @Suppress("UNCHECKED_CAST")
    private fun SyncedApp.holdWhenIndexed() = Gate().also { gate ->
        (buckets.getValue("note") as Bucket<BucketObject>).addOnNetworkChangeListener { _, type, _ ->
            if (type == Bucket.ChangeType.INDEX) gate.pass()
        }
    }

    /** And a little longer, so that changes that don't wait for [running] are applied by now. */
    private fun awaitVersionStored(app: SyncedApp, running: Gate) {
        running.await()
        app.waitUntil("the change version is stored") { app.buckets.getValue("note").changeVersion.isNotEmpty() }
        Thread.sleep(SETTLE_MILLIS)
    }

    /** What was held is applied, and what is written here is sent. */
    private fun assertDownloadEnded(app: SyncedApp) {
        app.assertSyncedWith(OTHER_ACCOUNT)
        // The reply waits, or write() might not see the change wait for it.
        server.holdsReplies = true
        app.write("typed", "new")
        server.releaseReplies(pauseMillis = 5)
        awaitOnServer(app, "typed", "new")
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

            // A thread still at the second login's marker would take up what is typed without a connection.
            settle(app)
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
                server.beforeAnswer = { app.awaitSleep(it) }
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

    /** Types on without a connection, after a second login that has sent "typed" and downloaded everything. */
    private fun assertTextTypedOfflineIsKept(app: SyncedApp) {
        settle(app)
        app.assertSyncedWith(OTHER_ACCOUNT)
        app.disconnect()
        app.write("typed", "second")
        reconnect(app)

        settle(app)
        assertEquals("here", List(app.buckets.size) { "second" }, app.buckets.values.map { app.content(it, "typed") })
        assertEquals("on the server", List(BUCKETS.size) { "second" }, textsOnServer("typed"))
        assertNothingIsWaiting(app)
    }

    private fun assertNothingIsWaiting(app: SyncedApp) {
        assertEquals("waiting", emptyList<Change>(), app.allWaitingChanges())
        assertEquals("stored", noChanges(app), app.buckets.keys.associateWith { app.storedChanges(it) })
    }

    private fun assertWaitingChangesAreStored(app: SyncedApp) {
        fun waiting() = app.buckets.keys.associateWith {
            app.sentChanges(it).values.ids() to app.queuedChanges(it).ids()
        }
        // While its thread goes through the queue, Simperium has a change that has to wait in neither place.
        app.waitUntil("two changes are sent and one is queued") {
            waiting().values.all { (sent, queued) -> sent.size == 2 && queued.size == 1 }
        }
        assertEquals(waiting(), app.buckets.keys.associateWith { app.storedChanges(it) })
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

    /** Logs in to [account]. The channels have asked for that, but the server's reply takes a while. */
    private fun logInWithoutAReply(app: SyncedApp, account: String = OTHER_ACCOUNT) {
        val socketCount = server.socketCount
        server.holdsReplies = true
        app.logIn(account)
        awaitStart(app, account, socketCount)
    }

    private fun reconnect(app: SyncedApp, account: String = OTHER_ACCOUNT) {
        val socketCount = server.socketCount
        app.reconnect()
        awaitStart(app, account, socketCount)
    }

    /** Its buckets have downloaded the old account, so every one has a thread that stays for the next login. */
    private fun newAppLoggedOutAfterASync() = newApp().syncedWith(OLD_ACCOUNT).apply { logOut() }

    /** Another device changes [key], or deletes it. The app hears of it after what the server has sent before. */
    private fun changeElsewhere(key: String, text: String?, account: String = OTHER_ACCOUNT) = server.await {
        for ((channel, bucket) in server.socket.buckets) {
            server.socket.reply("$channel:c:" + JSONArray(listOf(change(account, bucket, key, text))))
        }
    }

    private fun awaitTakenUp(app: SyncedApp, key: String, earlier: List<Change> = emptyList()) =
        app.waitUntil("Simperium has taken up $key") {
            app.buckets.keys.all { bucket -> app.sentChanges(bucket)[key]?.let { it !in earlier } == true }
        }

    // Their own retries could settle these while a test waits for a download. Stopping one now cancels this instead.
    private fun postponeRetries(changes: List<Change>) = changes.forEach { change ->
        change.timer.cancel()
        val later = object : TimerTask() {
            override fun run() = Unit
        }
        Timer(true).schedule(later, TimeUnit.HOURS.toMillis(1))
        ReflectionHelpers.setField(change, "retryTimer", later)
    }

    /** The server answers only once Simperium has the change, which [SyncedApp.write] has to see. */
    private fun writeWhileConnected(app: SyncedApp, key: String, text: String) {
        server.holdsAnswers = true
        app.write(key, text)
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }
    }

    private fun awaitStart(
        app: SyncedApp,
        account: String,
        earlierSockets: Int,
        server: FakeSimperiumServer = this.server,
    ) =
        app.waitUntil("every channel has started") {
            server.await {
                server.socketCount > earlierSockets && server.socket.buckets.size == app.buckets.size &&
                    server.socket.account === server.account(account)
            }
        }

    /**
     * An app whose buckets were logged in to the old account, but not long enough to download it. So their threads
     * haven't run yet, and won't before the next login has downloaded everything. In their queues are [changes].
     */
    private fun newAppLoggedOutDuringTheFirstDownload(changes: (bucket: String) -> List<JSONObject>): SyncedApp {
        val app = newApp()
        server.holdsReplies = true
        app.logIn(OLD_ACCOUNT)
        awaitStart(app, OLD_ACCOUNT, earlierSockets = 0)
        server.await {
            for (bucket in app.buckets.keys) {
                server.socket.receive(bucket, "auth:$OLD_ACCOUNT")
                server.socket.receive(bucket, "c:" + JSONArray(changes(bucket)))
            }
        }
        app.logOut()
        return app
    }

    /** Another device changes the old account's [key] until it is at a version that the other account's isn't at. */
    private fun changeOldAccountsAtAnotherVersion(bucket: String, key: String): JSONObject {
        repeat(3) { change(OLD_ACCOUNT, bucket, key, "old $it") }
        return change(OLD_ACCOUNT, bucket, key, "old")
    }

    /**
     * Downloads the other account's first entity, [key], in every bucket. A bucket asks for the second one as soon as
     * it has the first. Waiting for the first to be stored instead could let a slow app download them all.
     */
    private fun downloadFirst(app: SyncedApp, key: String) {
        server.releaseReplies(pauseMillis = 20) {
            server.await { server.requests.count { ":e:$OTHER_ACCOUNT-1." in it } == app.buckets.size }
        }
        app.waitUntil("$key is there") { app.buckets.values.all { app.content(it, key) != null } }
    }

    private fun textsOnServer(key: String): List<String?> = server.await {
        BUCKETS.map { server.account(OTHER_ACCOUNT).entitiesOf(it)[key]?.data?.getString("content") }
    }

    /** The ids of the changes that the server got. */
    private fun sentChangeIds(): Set<String> = server.requests
        .map { it.substringAfter(':') }
        .filter { it.startsWith("c:") }
        .mapTo(HashSet()) { JSONObject(it.removePrefix("c:")).getString("ccid") }

    private fun settle(app: SyncedApp) {
        app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() }
        Thread.sleep(1_500)
        app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() }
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
        private const val EMPTY_ACCOUNT = "empty"

        // The last entity that the other account's download brings.
        private const val LAST_KEY = "$OTHER_ACCOUNT-2"
        private const val POOL_THREADS = 4
        private const val GATE_SECONDS = 20L
        private const val SETTLE_MILLIS = 500L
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
