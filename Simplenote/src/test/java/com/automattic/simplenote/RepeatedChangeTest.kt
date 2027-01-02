package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import com.simperium.util.JSONDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The server can send a change that has been applied already, around a reconnect. Simperium can't apply it again and
 * asks for the version that the change made, which the app has by the time the answer is in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [ShadowHeartbeatTask::class])
class RepeatedChangeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeSimperiumServer().apply { transformsOldChanges = true }
    private val apps = mutableListOf<SyncedApp>()
    private var ghostFault: (GhostStorageProvider) -> GhostStorageProvider = { it }
    private var queueFault: (Channel.Serializer) -> Channel.Serializer = { it }
    private var storeFault: (BucketStore<*>) -> BucketStore<*> = { it }
    private lateinit var app: SyncedApp

    @After
    fun stop() {
        ShadowHeartbeatTask.beforeSchedule = null
        apps.forEach { it.kill() }
        server.stop()
    }

    @Test
    fun sendsAnEditThatWaitedWhileAChangeCameAheadOfTheOnesBeforeIt() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        reconnectWithoutWhatWasMissed()

        push(second)
        waitForRequest("e:$KEY.3")
        assertEquals("sent too early", emptyList<String>(), server.requests.filter { ":c:{" in it })
        push(together(first, second))
        waitUntilApplied(second)
        server.sendHeldEntities()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun syncsAnUnansweredEditWhenTheVersionComesBeforeItsAnswer() = syncsAnUnansweredEdit(isAnsweredFirst = false)

    @Test
    fun syncsAnUnansweredEditWhenItsAnswerComesBeforeTheVersion() = syncsAnUnansweredEdit(isAnsweredFirst = true)

    private fun syncsAnUnansweredEdit(isAnsweredFirst: Boolean) {
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsChanges = true
        edit(START.mine())
        waitForRequest("c:{")
        server.holdsEntities = true

        push(second)
        waitForRequest("e:$KEY.3")
        push(together(first, second))
        waitUntilApplied(second)
        if (isAnsweredFirst) {
            server.sendHeldChanges()
            app.waitUntil("the edit is answered") { copy()?.first == 4 }
            server.sendHeldEntities()
        } else {
            server.sendHeldEntities()
            server.sendHeldChanges()
        }

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun sendsAnEditThatWaitedBehindAnUnansweredOne() {
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsChanges = true
        edit(START.mine())
        waitForRequest("c:{")
        edit(START.mine().replace("line 3", "line 3 later"))
        app.waitUntil("the second edit waits") { app.queuedChanges("note").size == 1 }
        server.holdsEntities = true

        push(second)
        waitForRequest("e:$KEY.3")
        push(together(first, second))
        waitUntilApplied(second)
        server.sendHeldEntities()
        server.sendHeldChanges()

        assertSynced(5, THEIRS_TOO.mine().replace("line 3", "line 3 later"))
        assertStillSyncs()
    }

    @Test
    fun sendsAnEditThatWaitedWhileAChangeCameTwice() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()

        push(first, first)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()

        assertSynced(3, THEIRS.mine())
        assertStillSyncs()
    }

    @Test
    fun sendsADeletionThatWaitedWhileAChangeCameTwice() {
        startWithTheNote()
        app.awaitSleep("note")
        app.disconnect()
        note().get(KEY).delete()
        app.waitUntil("the note is deleted") { app.content(KEY) == null && app.queuedChanges("note").size == 1 }
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()

        push(first, first)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()

        app.waitUntil("the note is deleted on the server") { serverNote() == null }
        app.waitUntil("nothing waits") { isNothingWaiting() }
        assertEquals(null, app.content(KEY))
    }

    @Test
    fun keepsANoteMadeAgainElsewhereWhileItsDeletionWaited() {
        startWithTheNote()
        app.awaitSleep("note")
        app.disconnect()
        note().get(KEY).delete()
        app.waitUntil("the note is deleted") { app.content(KEY) == null && app.queuedChanges("note").size == 1 }
        server.await {
            val account = server.account(ACCOUNT)
            server.change(account, "note", KEY, null)
            server.change(account, "note", KEY, emptyNote().put("content", THEIRS))
        }
        server.requests.clear()

        app.reconnect()
        waitForRequest("e:$KEY.")

        assertSynced(1, THEIRS)
        assertStillSyncs()
    }

    @Test
    fun sendsADeletionMadeWhileADroppedEditWaitedForItsAnswer() {
        startWithTheNote()
        server.holdsChanges = true
        edit(START.mine())
        waitForRequest("c:{")
        edit(START.mine() + "more\n")
        val (first) = elsewhere(THEIRS)
        server.holdsEntities = true
        push(first, first)
        waitForRequest("e:$KEY.2")

        note().get(KEY).delete()
        app.waitUntil("the deletion waits") { app.queuedChanges("note").any { it.isRemoveOperation } }
        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        app.waitUntil("the note is deleted on the server") { serverNote() == null }
        app.waitUntil("nothing waits") { isNothingWaiting() }
    }

    @Test
    fun keepsItsCopyWhenARowFindsNoRoomAfterAnEarlierAnswer() {
        val isFull = AtomicBoolean()
        storeFault = { store ->
            Proxy.newProxyInstance(store.javaClass.classLoader, arrayOf(BucketStore::class.java)) { _, method, args ->
                if (isFull.get() && method.name == "save") throw SQLiteFullException("database or disk is full")
                try {
                    method.invoke(store, *args.orEmpty())
                } catch (exception: InvocationTargetException) {
                    throw exception.targetException
                }
            } as BucketStore<*>
        }
        startWithTheNote()
        app.pool.corePoolSize = 1
        app.pool.maximumPoolSize = 1
        app.disconnect()
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        reconnectWithoutWhatWasMissed()
        push(second)
        waitForRequest("e:$KEY.3")
        server.sendHeldEntities()
        app.waitUntil("the answer is stored") { copy() == 3 to THEIRS_TOO && app.content(KEY) == THEIRS_TOO }
        val (third) = elsewhere(THEIRS_TOO + "third\n")
        push(third)
        waitUntilApplied(third)

        server.holdsChanges = true
        edit(THEIRS_TOO.mine() + "third\n")
        waitForRequest("c:{")
        val (_, fifth) = elsewhere(THEIRS_TOO + "third\nfourth\n", THEIRS_TOO + "third\nfourth\nfifth\n")
        server.holdsEntities = true
        push(fifth)
        waitForRequest("e:$KEY.6")
        isFull.set(true)
        server.sendHeldEntities()
        settle()
        isFull.set(false)

        assertEquals("synced copy", 4, copy()?.first)
    }

    @Test
    fun givesHistoryItsVersionsMeanwhile() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()
        push(first, first)
        waitForRequest("e:$KEY.2")

        val versions = CopyOnWriteArrayList<Int>()
        val isComplete = AtomicBoolean()
        loadHistory(versions, isComplete)
        waitForRequest("e:$KEY.1")
        server.sendHeldEntities()

        app.waitUntil("History has its versions") { isComplete.get() }
        assertEquals(listOf(1), versions.sorted())
        assertSynced(3, THEIRS.mine())
    }

    @Test
    fun syncsAnUnansweredEditWhenHistoryHadTheSameVersionBefore() {
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        push(first, second)
        waitUntilApplied(second)
        val isComplete = AtomicBoolean()
        loadHistory(CopyOnWriteArrayList(), isComplete)
        app.waitUntil("History has its versions") { isComplete.get() }
        server.holdsChanges = true
        edit(THEIRS_TOO.mine())
        waitForRequest("c:{")
        server.holdsEntities = true

        push(first)
        app.waitUntil("the version is asked for again") { server.requests.count { "e:$KEY.2" in it } == 2 }
        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun takesTheVersionWhenTheProcessThatStoredItsCopyIsGone() {
        startWithTheNote()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            betweenCopyAndRow(2) { throw Error("the process ends between the synced copy and the row") }
            val (first) = elsewhere(THEIRS)
            push(first)
            app.waitUntil("the copy is stored") { copy() == 2 to THEIRS }
            app.disconnect()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
        assertEquals(START, app.content(KEY))
        app.kill()
        app = newApp()

        app.start()

        assertSynced(2, THEIRS)
    }

    @Test
    fun takesNoVersionOlderThanItsCopy() {
        answerItsEditBeforeTheOlderVersion()

        server.sendHeldEntities()

        assertSynced(3, THEIRS.mine())
        assertStillSyncs()
    }

    @Test
    fun takesNoOlderVersionWhileALaterEditIsUnanswered() {
        answerItsEditBeforeTheOlderVersion()
        server.holdsChanges = true
        server.requests.clear()
        edit(THEIRS.mine() + "more\n")
        waitForRequest("c:{")

        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        assertSynced(4, THEIRS.mine() + "more\n")
        assertStillSyncs()
    }

    @Test
    fun syncsEachWordOnceOverLaterReconnects() {
        answerItsEditBeforeTheOlderVersion()
        server.sendHeldEntities()
        settle()
        val words = mutableListOf(" mine", " theirs")
        server.holdsMissedChanges = false

        for (round in 1..4) {
            app.disconnect()
            edit(app.content(KEY) + "mine$round.\n")
            elsewhere("theirs$round.\n" + serverNote()!!.second)
            server.requests.clear()
            app.reconnect()
            app.waitUntil("the other text of round $round arrives") { "theirs$round." in app.content(KEY).orEmpty() }
            settle()
            // A later save, as the next key press makes.
            edit(app.content(KEY) + "more$round.\n")
            app.waitUntil("round $round is synced") {
                "more$round." in serverNote()!!.second && isNothingWaiting()
            }
            settle()
            words += listOf("mine$round.", "theirs$round.", "more$round.")
        }

        assertEachOnce(words)
    }

    @Test
    fun takesNoOlderVersionWhenAnEarlierProcessStoredItsCopy() {
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        push(first, second)
        waitUntilApplied(second)
        app.kill()
        app = newApp()
        server.requests.clear()
        app.start()
        waitForRequest("\"name\":\"note\"")
        settle()
        server.holdsEntities = true
        server.requests.clear()

        push(first)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()

        assertSynced(3, THEIRS_TOO)
        assertStillSyncs()
    }

    @Test
    fun keepsAnUnsentEditWhenAnEarlierProcessStoredTheVersionItAsksFor() {
        leaveAnUnsentEditAtTheVersionOfTheCopy(isRecorded = true)
    }

    @Test
    fun keepsAnUnsentEditWhenItsOwnAnsweredChangeComesToALaterProcess() {
        startWithTheNote()
        edit(START.mine())
        assertSynced(2, START.mine())
        val own = server.await { server.account(ACCOUNT).changesOf("note").last() }
        server.holdsChanges = true
        server.requests.clear()
        edit(START.mine() + "more\n")
        waitForRequest("c:{")
        app.kill()
        server.loseHeldChanges()
        app = newApp()
        server.requests.clear()
        app.start()
        waitForRequest("\"name\":\"note\"")
        settle()

        push(own)
        waitForRequest("e:$KEY.2")
        settle()
        assertEquals("row", START.mine() + "more\n", app.content(KEY))
        server.holdsChanges = false
        server.sendHeldChanges()

        assertSynced(3, START.mine() + "more\n")
    }

    @Test
    fun keepsANoteMadeAgainAfterItsQueuedDeletionWasSent() {
        startWithTheNote()
        app.awaitSleep("note")
        app.disconnect()
        note().get(KEY).delete()
        app.waitUntil("the note is deleted") { app.content(KEY) == null && app.queuedChanges("note").size == 1 }
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()
        push(first, first)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()
        app.waitUntil("the note is deleted on the server") { serverNote() == null && isNothingWaiting() }
        server.holdsEntities = false
        server.holdsMissedChanges = false
        settle()

        push(elsewhere(START).single())
        app.waitUntil("the note is made again") { copy() == 1 to START && app.content(KEY) == START }
        val (again) = elsewhere(THEIRS)
        push(again)
        waitUntilApplied(again)
        push(again)
        waitForRequest("e:$KEY.2")
        settle()

        assertEquals("server, row", (2 to THEIRS) to THEIRS, serverNote() to app.content(KEY))
    }

    @Test
    fun takesTheNewerOfTwoAnswersThatAreStoredAtOnce() {
        val isWriting = AtomicBoolean()
        val secondAsked = CountDownLatch(1)
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun getGhostVersion(bucket: Bucket<*>?, key: String?): Int {
                    if (isWriting.get() && bucket?.name == "note") secondAsked.countDown()
                    return ghosts.getGhostVersion(bucket, key)
                }

                override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost) {
                    if (bucket?.name == "note" && ghost.version == 3 && !isWriting.getAndSet(true)) {
                        secondAsked.await(3, TimeUnit.SECONDS)
                    }
                    ghosts.saveGhost(bucket, ghost)
                }
            }
        }
        startWithTheNote()
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        val (_, fourth) = elsewhere(THEIRS_TOO + "five\n", THEIRS_TOO + "five\nsix\n")
        server.holdsEntities = true
        push(second)
        push(fourth)
        waitForRequest("e:$KEY.3")
        waitForRequest("e:$KEY.5")
        server.holdsEntities = false

        server.sendHeldEntities()

        assertSynced(5, THEIRS_TOO + "five\nsix\n")
    }

    @Test
    fun storesNoCopyAheadOfItsRowWhileAChangeIsApplied() {
        val isHeld = AtomicBoolean()
        val release = CountDownLatch(1)
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
                    if (isHeld.get() && bucket?.name == "note") release.await(10, TimeUnit.SECONDS)
                    ghosts.setChangeVersion(bucket, version)
                }
            }
        }
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsEntities = true
        push(second)
        waitForRequest("e:$KEY.3")
        val read = CountDownLatch(1)
        val resume = CountDownLatch(1)
        note().addOnBeforeUpdateObjectListener { _, _ ->
            if (read.count > 0) {
                read.countDown()
                resume.await(10, TimeUnit.SECONDS)
            }
        }
        val indexed = CountDownLatch(1)
        val written = CountDownLatch(1)
        note().schema.addIndex(
            BucketSchema.Indexer<BucketObject> { note ->
                if (note.getProperty("content") == THEIRS_TOO && indexed.count > 0) {
                    indexed.countDown()
                    written.await(5, TimeUnit.SECONDS)
                }
                emptyList()
            },
        )
        push(first)
        assertTrue("the change is being applied", read.await(10, TimeUnit.SECONDS))
        isHeld.set(true)

        server.sendHeldEntities()
        indexed.await(3, TimeUnit.SECONDS)
        resume.countDown()
        settle()
        written.countDown()
        settle()
        release.countDown()

        assertSynced(3, THEIRS_TOO)
    }

    @Test
    fun keepsRunningWhenADroppedEditCannotLeaveTheQueueForLackOfRoom() {
        val isFull = AtomicBoolean()
        queueFault = { queue ->
            object : Channel.Serializer by queue {
                override fun onDequeueChange(change: Change) {
                    if (isFull.get()) throw SQLiteFullException("database or disk is full")
                    queue.onDequeueChange(change)
                }
            }
        }
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()
        push(first, first)
        waitForRequest("e:$KEY.2")
        val failures = CopyOnWriteArrayList<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> failures.add(failure) }
        try {
            isFull.set(true)
            server.sendHeldEntities()
            settle()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }

        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun finishesAReloadThatAsksForAVersionWhichAChangeAlsoAsksFor() {
        startWithTheNote()
        app.disconnect()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.await { server.account(ACCOUNT).changesOf("note").clear() }
        server.holdsEntities = true
        server.requests.clear()
        app.reconnect()
        waitForRequest("e:$KEY.3")
        push(first, second)
        app.waitUntil("the changes are applied") { copy() == 3 to THEIRS_TOO }
        server.requests.clear()
        push(second)
        waitForRequest("e:$KEY.3")
        server.holdsEntities = false

        server.sendHeldEntities()

        app.waitUntil("the reload is finished") { app.channel("note").haveCompleteIndex() }
        assertSynced(3, THEIRS_TOO)
    }

    // As after an update of the app: the version that the row was written for is not on record.
    @Test
    fun keepsAnUnsentEditWhenAnEarlierBuildStoredTheVersionItAsksFor() {
        leaveAnUnsentEditAtTheVersionOfTheCopy(isRecorded = false)
    }

    @Test
    fun sendsAnEditWhoseAnswerWasLostWithTheConnection() {
        missAChange()

        app.disconnect()
        server.holdsMissedChanges = false
        server.holdsEntities = false
        app.reconnect()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun sendsAnEditWhenTheVersionThatAChangeAskedForIsUnknown() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.await { server.account(ACCOUNT).versions.remove(Triple("note", KEY, 3)) }
        reconnectWithoutWhatWasMissed()
        push(second)
        waitForRequest("e:$KEY.3")
        server.holdsEntities = false

        server.sendHeldEntities()

        assertSynced(4, THEIRS_TOO.mine())
    }

    @Test
    fun sendsAnAnsweredEditOnceWhenAnUnknownVersionAnswersFirst() {
        askForTwoVersionsAroundTheAnswerToAnEdit(isFirstKnown = false)

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun sendsAnAnsweredEditOnceWhenAnOlderVersionAnswersFirst() {
        askForTwoVersionsAroundTheAnswerToAnEdit(isFirstKnown = true)

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun sendsAnEditMadeBeforeTheAnswerToAnEarlierOneOnce() {
        askForTwoVersionsAroundTheAnswerToAnEdit(isFirstKnown = false) {
            edit(START.mine() + "more\n")
            settle()
        }

        assertSynced(5, THEIRS_TOO.mine() + "more\n")
        assertStillSyncs()
    }

    /**
     * An edit reaches the server after two changes that the app hasn't had, so the app can apply neither the second of
     * those nor the answer to the edit, and asks for versions 3 and 4. Until version 4 is there, only the server has the
     * edit.
     */
    private fun askForTwoVersionsAroundTheAnswerToAnEdit(isFirstKnown: Boolean, meanwhile: () -> Unit = {}) {
        startWithTheNote()
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        if (!isFirstKnown) server.await { server.account(ACCOUNT).versions.remove(Triple("note", KEY, 3)) }
        server.holdsEntities = true
        server.holdsAnswers = true
        edit(START.mine())
        waitForRequest("c:{")
        meanwhile()
        push(second)
        waitForRequest("e:$KEY.3")
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }
        waitForRequest("e:$KEY.4")

        server.sendOldestHeldEntity()
        // Time for what the app does about that answer alone.
        settle()
        server.holdsEntities = false
        server.sendHeldEntities()
    }

    @Test
    fun sendsAnEditThatTakesBackOneWhoseAnswerWasLost() {
        editTwiceAroundAChangeThatDoesNotFit(secondEdit = START)

        app.disconnect()
        reconnectBeforeTheThreadTakesUpWhatWasMissed("note")

        assertSynced(5, THEIRS_TOO)
        assertStillSyncs()
        assertNothingStored("note")
    }

    @Test
    fun sendsASecondChangeOfATagWhenTheAnswerToItsFirstWasLost() {
        startWithTheNote()
        app.waitUntil("the tags' index is in") { tags().hasChangeVersion() }
        app.awaitSleep("tag")
        val first = changeTagElsewhere("work", index = 0)
        server.await { server.socket.receive("tag", "c:[$first]") }
        app.waitUntil("the tag arrives") { tag() == "work" }
        val (_, third) = listOf(1, 2).map { changeTagElsewhere("work", it) }
        server.holdsEntities = true
        server.holdsAnswers = true
        renameTag("job")
        waitForRequest("c:{")
        renameTag("post")
        app.waitUntil("the second change waits") { app.queuedChanges("tag").isNotEmpty() }
        server.await { server.socket.receive("tag", "c:[$third]") }
        waitForRequest("e:$TAG.3")
        server.holdsAnswers = false

        app.disconnect()
        reconnectBeforeTheThreadTakesUpWhatWasMissed("tag")

        fun state() = listOf(tagOnServer(), tag())
        app.waitUntil("the tag is synced") {
            state() == listOf("post", "post") && app.sentChanges("tag").isEmpty() && app.queuedChanges("tag").isEmpty()
        }
        assertNothingStored("tag")
    }

    @Test
    fun sendsALaterEditWhenAnAnswerIsHandledOffline() {
        editTwiceAroundAChangeThatDoesNotFit(secondEdit = START.mine() + "more\n")
        val wake = holdChangeThread("note")
        server.await { server.sendHeldAnswers() }
        app.waitUntil("the answer to the first edit waits") { app.receivedChanges("note").isNotEmpty() }
        app.disconnect()
        wake()
        app.waitUntil("the answer is handled") { app.sentChanges("note").isEmpty() }

        reconnectBeforeTheThreadTakesUpWhatWasMissed("note")

        assertSynced(5, THEIRS_TOO.mine() + "more\n")
        assertStillSyncs()
        assertNothingStored("note")
    }

    @Test
    fun sendsAnEditThatTakesBackOneWhoseAnswerHasOnlyArrived() {
        editTwiceAroundAChangeThatDoesNotFit(secondEdit = START)
        val wake = holdChangeThread("note")
        server.await { server.sendHeldAnswers() }
        app.waitUntil("the answer to the first edit waits") { app.receivedChanges("note").isNotEmpty() }
        server.sendHeldEntities()
        app.waitUntil("version 3 is stored") { copy()?.first == 3 }
        // Time for what follows the store.
        settle()

        wake()

        assertSynced(5, THEIRS_TOO)
        assertStillSyncs()
        assertNothingStored("note")
    }

    @Test
    fun sendsALaterEditOnceWhenTheConnectionGoesAsItsLastAnswerIsHandled() = sendsALaterEditOnceWithoutAnAnswer {
        var isHandled = false
        ShadowHeartbeatTask.beforeSchedule = {
            isHandled = true
            it.disconnect()
        }
        server.sendHeldEntities()
        assertTrue("the answer is handled", isHandled)
    }

    @Test
    fun sendsALaterEditOnceWhenItsLastAnswerIsLost() = sendsALaterEditOnceWithoutAnAnswer {
        app.disconnect()
        server.holdsEntities = false
    }

    // The answer for version 3 is stored and that for version 4 never is. A change of another note moves the change
    // version on, so no connection brings the changes of this note again.
    private fun sendsALaterEditOnceWithoutAnAnswer(loseTheAnswer: () -> Unit) {
        val text = START.mine() + "more\n"
        editTwiceAroundAChangeThatDoesNotFit(secondEdit = text)
        server.await { server.sendHeldAnswers() }
        waitForRequest("e:$KEY.4")
        server.sendOldestHeldEntity()
        app.waitUntil("version 3 is stored") { copy()?.first == 3 }
        // Time for what follows the store.
        settle()
        val other = server.await {
            server.change(server.account(ACCOUNT), "note", "other", emptyNote().put("content", "other"))
        }
        push(other)
        waitUntilApplied(other)

        loseTheAnswer()
        app.reconnect()

        assertSynced(5, THEIRS_TOO.mine() + "more\n")
        assertStillSyncs()
        assertNothingStored("note")
    }

    /**
     * Two edits of the note, the second waiting behind the first, which reaches the server after two changes that the
     * app hasn't had. The app gets the second of those alone and asks for version 3. The answers to the first edit and
     * for the version are held.
     */
    private fun editTwiceAroundAChangeThatDoesNotFit(secondEdit: String) {
        startWithTheNote()
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsEntities = true
        server.holdsAnswers = true
        edit(START.mine())
        waitForRequest("c:{")
        edit(secondEdit)
        app.waitUntil("the second edit waits") { app.queuedChanges("note").isNotEmpty() }
        push(second)
        waitForRequest("e:$KEY.3")
        server.holdsAnswers = false
    }

    // The bucket's thread sleeps through what arrives until it is woken, as when it misses Simperium's notify.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun holdChangeThread(bucket: String): () -> Unit {
        app.awaitSleep(bucket)
        val processor = ReflectionHelpers.getField<Any>(app.channel(bucket), "mChangeProcessor")
        val asleep = ReflectionHelpers.getField<Any>(processor, "mRunLock")
        ReflectionHelpers.setField(processor, "mRunLock", Any())

        return { synchronized(asleep) { (asleep as java.lang.Object).notify() } }
    }

    // The next connection brings the missed changes, and the socket's thread is done with them before the bucket's
    // thread wakes.
    private fun reconnectBeforeTheThreadTakesUpWhatWasMissed(bucket: String) {
        val wake = holdChangeThread(bucket)
        server.holdsEntities = false
        app.reconnect()
        app.waitUntil("what was missed arrives") { app.receivedChanges(bucket).isNotEmpty() }
        server.await {}
        wake()
    }

    @Suppress("UNCHECKED_CAST")
    private fun tags() = app.buckets.getValue("tag") as Bucket<BucketObject>

    private fun tag(): String? = runCatching { tags().get(TAG).properties.getString("name") }.getOrNull()

    private fun renameTag(name: String) {
        tags().get(TAG).apply { setProperty("name", name) }.save()
        app.waitUntil("the tag's name is stored") { tag() == name }
    }

    private fun changeTagElsewhere(name: String, index: Int): JSONObject = server.await {
        val data = JSONObject().put("name", name).put("index", index)
        server.change(server.account(ACCOUNT), "tag", TAG, data)
    }

    private fun tagOnServer(): String? = server.await {
        server.account(ACCOUNT).entitiesOf("tag")[TAG]?.data?.getString("name")
    }

    @Test
    fun syncsALaterEditWhenItsOwnAnsweredChangeComesAgain() {
        startWithTheNote()
        edit(START.mine())
        assertSynced(2, START.mine())
        val own = server.await { server.account(ACCOUNT).changesOf("note").last() }
        server.holdsChanges = true
        server.requests.clear()
        edit(START.mine() + "more\n")
        waitForRequest("c:{")
        server.holdsEntities = true

        push(own)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        assertSynced(3, START.mine() + "more\n")
        assertStillSyncs()
    }

    @Test
    fun takesNeitherAnswerWhenOneVersionIsAskedForTwice() {
        startWithTheNote()
        val (first) = elsewhere(THEIRS)
        push(first)
        waitUntilApplied(first)
        server.holdsChanges = true
        edit(THEIRS.mine())
        waitForRequest("c:{")
        server.holdsEntities = true

        push(first, first)
        app.waitUntil("the version is asked for twice") { server.requests.count { "e:$KEY.2" in it } == 2 }
        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        assertSynced(3, THEIRS.mine())
        assertStillSyncs()
    }

    @Test
    fun takesNoOlderVersionThatHistoryAsksForAtTheSameTime() {
        startWithTheNote()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        push(first, second)
        waitUntilApplied(second)
        server.holdsChanges = true
        edit(THEIRS_TOO.mine())
        waitForRequest("c:{")
        server.holdsEntities = true
        val isComplete = AtomicBoolean()
        loadHistory(CopyOnWriteArrayList(), isComplete)
        waitForRequest("e:$KEY.2")

        push(first)
        app.waitUntil("the version is asked for twice") { server.requests.count { "e:$KEY.2" in it } == 2 }
        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        app.waitUntil("History has its versions") { isComplete.get() }
        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun takesNoVersionWhileItsChangeIsStillBeingApplied() {
        val release = CountDownLatch(1)
        val isHeld = AtomicBoolean()
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
                    if (isHeld.get() && bucket?.name == "note") release.await(10, TimeUnit.SECONDS)
                    ghosts.setChangeVersion(bucket, version)
                }
            }
        }
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        reconnectWithoutWhatWasMissed()
        push(second)
        waitForRequest("e:$KEY.3")
        isHeld.set(true)

        push(together(first, second))
        app.waitUntil("the copy is stored") { copy()?.first == 3 }
        server.sendHeldEntities()
        settle()
        isHeld.set(false)
        release.countDown()

        assertSynced(4, THEIRS_TOO.mine())
    }

    @Test
    fun takesNoVersionThatAChangeBroughtTheCopyToBeforeItsTask() {
        val (release, first, second) = holdTheTaskOfANewerVersion {
            server.holdsChanges = true
            edit(START.mine())
            waitForRequest("c:{")
        }
        push(together(first, second))
        waitUntilApplied(second)

        release()
        settle()
        server.sendHeldChanges()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun takesNoVersionThatChangesBroughtTheCopyPastBeforeItsTask() {
        val (release, first, second) = holdTheTaskOfANewerVersion()
        val (third) = elsewhere(THEIRS_TOO + "third\n")
        push(together(first, second), third)
        waitUntilApplied(third)

        release()

        assertSynced(4, THEIRS_TOO + "third\n")
        assertStillSyncs()
    }

    @Test
    fun takesNoVersionWhenAChangeIsAppliedWhileItsTaskReadsTheNote() {
        val resume = CountDownLatch(1)
        val isHeld = AtomicBoolean()
        val isReading = AtomicBoolean()
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
                    val ghost = ghosts.getGhost(bucket, key)
                    if (isHeld.compareAndSet(true, false)) {
                        isReading.set(true)
                        resume.await(10, TimeUnit.SECONDS)
                    }
                    return ghost
                }
            }
        }
        val (release, first, second) = holdTheTaskOfANewerVersion()
        val (third) = elsewhere(THEIRS_TOO + "third\n")
        isHeld.set(true)
        release()
        app.waitUntil("the task reads the note") { isReading.get() }

        push(together(first, second), third)
        waitUntilApplied(third)
        resume.countDown()

        assertSynced(4, THEIRS_TOO + "third\n")
        assertStillSyncs()
    }

    @Test
    fun takesNoVersionWhileAChangeHasStoredItsCopyAndNotItsRow() {
        val resume = CountDownLatch(1)
        val isBetween = AtomicBoolean()
        val (release, first, second) = holdTheTaskOfANewerVersion()
        betweenCopyAndRow(3) {
            isBetween.set(true)
            resume.await(10, TimeUnit.SECONDS)
        }
        push(together(first, second))
        app.waitUntil("the copy is stored") { isBetween.get() }

        release()
        settle()
        assertEquals("the row is written before the change writes it", START, app.content(KEY))
        resume.countDown()

        assertSynced(3, THEIRS_TOO)
        assertStillSyncs()
    }

    @Test
    fun keepsANewerCopyWhenAChangeReadBeforeItIsStored() {
        val resume = CountDownLatch(1)
        val isHeld = AtomicBoolean()
        val isRead = AtomicBoolean()
        val (release, first) = holdTheTaskOfANewerVersion()
        note().addOnBeforeUpdateObjectListener { _, _ ->
            if (isHeld.compareAndSet(true, false)) {
                isRead.set(true)
                resume.await(10, TimeUnit.SECONDS)
            }
        }
        isHeld.set(true)
        push(first)
        app.waitUntil("the change is read") { isRead.get() }

        release()
        settle()
        assertEquals("stored while a change is applied", 1, copy()?.first)
        resume.countDown()

        assertSynced(3, THEIRS_TOO)
        assertStillSyncs()
    }

    @Test
    fun repairsARowThatAProcessLeftBehindItsSyncedCopy() {
        val stored = CountDownLatch(1)
        val end = CountDownLatch(1)
        startWithTheNote()
        betweenCopyAndRow(2) {
            stored.countDown()
            end.await(30, TimeUnit.SECONDS)
        }
        val (first) = elsewhere(THEIRS)
        push(first)
        assertTrue("the copy is stored", stored.await(10, TimeUnit.SECONDS))
        killWithItsChangeThread()
        assertEquals("the row is behind", (2 to THEIRS) to START, copy() to app.content(KEY))

        app = newApp()
        app.start()

        assertSynced(2, THEIRS)
        assertStillSyncs()
    }

    @Test
    fun keepsAnEditTypedAfterAProcessEndedOverItsOwnAcknowledgedChange() {
        val isArmed = AtomicBoolean()
        val stored = CountDownLatch(1)
        val end = CountDownLatch(1)
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
                    if (bucket?.name == "note" && isArmed.compareAndSet(true, false)) {
                        stored.countDown()
                        end.await(30, TimeUnit.SECONDS)
                    }
                    ghosts.setChangeVersion(bucket, version)
                }
            }
        }
        startWithTheNote()
        isArmed.set(true)
        edit(START.mine())
        assertTrue("the answer is being stored", stored.await(10, TimeUnit.SECONDS))
        killWithItsChangeThread()
        assertEquals("synced copy, row", (2 to START.mine()) to START.mine(), copy() to app.content(KEY))

        server.holdsMissedChanges = true
        server.holdsChanges = true
        server.requests.clear()
        app = newApp()
        app.start()
        waitForRequest("\"name\":\"note\"")
        edit(START.mine() + "more\n")
        server.holdsMissedChanges = false
        server.sendHeldAnswers()
        waitForRequest("e:$KEY.2")
        settle()
        assertEquals("row", START.mine() + "more\n", app.content(KEY))
        server.holdsChanges = false
        server.sendHeldChanges()

        assertSynced(3, START.mine() + "more\n")
        assertStillSyncs()
    }

    @Test
    fun keepsAnUnsentEditWhenAMarkOfAnEarlierVersionIsLeft() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        server.holdsChanges = true
        app.reconnect()
        app.waitUntil("the change is merged into the edit") {
            copy() == 2 to THEIRS && app.content(KEY) == THEIRS.mine()
        }
        app.kill()
        server.loseHeldChanges()
        mark(1)
        app = newApp()
        server.requests.clear()
        app.start()
        waitForRequest("\"name\":\"note\"")
        settle()

        push(first)
        waitForRequest("e:$KEY.2")
        settle()

        assertEquals("row", THEIRS.mine(), app.content(KEY))
        assertSynced(3, THEIRS.mine())
    }

    // As 2.40 after a step back from a later version.
    @Test
    fun leavesTheRecordAloneForTheLibraryByItself() {
        startWithTheNote()
        val (first) = elsewhere(THEIRS)
        push(first)
        waitUntilApplied(first)
        mark(2)
        app.kill()
        server.requests.clear()
        app = SyncedApp(context, server, isGuarded = false).also { apps.add(it) }
        app.start()
        waitForRequest("\"name\":\"note\"")

        val (second) = elsewhere(THEIRS_TOO)
        push(second)

        app.waitUntil("the change is stored") { copy() == 3 to THEIRS_TOO && app.content(KEY) == THEIRS_TOO }
        assertEquals("the record", listOf("note $KEY 2"), marks())
    }

    @Test
    fun keepsNoRecordOfRowsThroughALogout() {
        startWithTheNote()
        mark(1)

        app.logOut()

        assertEquals("the record", emptyList<String>(), marks())
    }

    @Test
    fun syncsWhenTheRecordOfUnwrittenRowsCantBeUsed() {
        startWithTheNote()
        app.execSql("DROP TABLE IF EXISTS unwritten_rows")
        app.execSql("CREATE TABLE unwritten_rows (other TEXT)")
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()

        push(first, first)
        waitForRequest("e:$KEY.2")
        server.sendHeldEntities()

        assertSynced(3, THEIRS.mine())
        assertStillSyncs()
    }

    @Test
    fun letsTheMainThreadGoOnWhileAnAnswerWaitsForTheChangeLock() {
        val long = "x".repeat(450_000) + "\n"
        startWithTheNote()
        val (first) = elsewhere(long)
        push(first)
        waitUntilApplied(first)
        app.disconnect()
        edit(long.mine())
        val (second) = elsewhere(long + "theirs\n")
        reconnectWithoutWhatWasMissed()
        push(second, second)
        waitForRequest("e:$KEY.3")
        val processor = ReflectionHelpers.getField<Any>(app.channel("note"), "mChangeProcessor")
        val lock = ReflectionHelpers.getField<Any>(processor, "mLock")
        val isHeld = AtomicBoolean()
        val held = CountDownLatch(1)
        val done = CountDownLatch(1)
        val holder = thread {
            synchronized(lock) {
                isHeld.set(true)
                held.countDown()
                done.await(20, TimeUnit.SECONDS)
                isHeld.set(false)
            }
        }
        assertTrue("the lock is taken", held.await(10, TimeUnit.SECONDS))
        server.sendHeldEntities()
        app.waitUntil("the answer waits for the lock") {
            Thread.getAllStackTraces().keys.any { it.state == Thread.State.BLOCKED }
        }

        val note = note().get(KEY)
        note.setProperty("content", long.mine() + "typed\n")
        note.save()
        note().get(KEY).apply { setProperty("deleted", true) }.save()
        app.disconnect()
        app.start()
        note().get(KEY).delete()
        app.logOut()

        val didNotWait = isHeld.get()
        done.countDown()
        holder.join()
        assertTrue("the main thread waited for the lock", didNotWait)
    }

    @Test
    fun keepsAnUnsentEditThroughAnAddThatComesAgainOnReconnect() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        note().setChangeVersion("$ACCOUNT-0")

        app.reconnect()

        assertSynced(2, START.mine())
        assertStillSyncs()
    }

    @Test
    fun storesARepeatedAddWithItsRow() {
        val add = addAndChangeTwice()

        push(add)
        app.waitUntil("the add is applied again") { copy()?.first == 1 }
        settle()

        assertEquals("synced copy, row", 1 to START, copy())
        assertEquals("synced copy, row", START, app.content(KEY))
        // Not through edit, as the answer can change the row again at once.
        note().get(KEY).apply { setProperty("content", START + "more\n") }.save()
        app.waitUntil("only what was typed is sent") { serverNote()?.second == THEIRS_TOO + "more\n" }
    }

    @Test
    fun syncsAnUnansweredEditThroughARepeatedAdd() {
        val add = addAndChangeTwice()
        server.holdsChanges = true
        edit(THEIRS_TOO.mine())
        waitForRequest("c:{")

        push(add)
        settle()
        assertEquals("synced copy, row", (3 to THEIRS_TOO) to THEIRS_TOO.mine(), copy() to app.content(KEY))
        server.sendHeldChanges()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun storesANoteThatIsMadeAgainAfterItsDeletion() {
        addAndChangeTwice()
        app.awaitSleep("note")
        push(server.await { server.change(server.account(ACCOUNT), "note", KEY, null) })
        // The synced copy goes first. A row that is deleted later would take the note that is made again with it.
        app.waitUntil("the note is deleted") { !hasRow() }
        app.awaitSleep("note")

        push(elsewhere(START).single())
        app.waitUntil("the note is made again") { copy() == 1 to START && app.content(KEY) == START }
        app.awaitSleep("note")
        push(elsewhere(THEIRS).single())

        assertSynced(2, THEIRS)
    }

    @Test
    fun storesANoteThatIsMadeAgainWhenItsDeletionWasMissed() {
        addAndChangeTwice()
        server.await { server.change(server.account(ACCOUNT), "note", KEY, null) }

        push(elsewhere(START).single())
        app.waitUntil("the note is made again") { copy() == 1 to START && app.content(KEY) == START }
        push(elsewhere(THEIRS).single())

        assertSynced(2, THEIRS)
    }

    @Test
    fun storesOlderDataThatAReloadOfTheBucketBrings() {
        addAndChangeTwice()
        app.disconnect()
        server.await {
            val account = server.account(ACCOUNT)
            val restored = account.versions.getValue(Triple("note", KEY, 2))
            account.entitiesOf("note")[KEY] = FakeSimperiumServer.Entity(2, JSONObject(restored.toString()))
            account.changesOf("note").clear()
        }

        app.reconnect()

        app.waitUntil("the older version is stored") { copy() == 2 to THEIRS && app.content(KEY) == THEIRS }
        assertStillSyncs()
    }

    // Returns the change that added the note.
    private fun addAndChangeTwice(): JSONObject {
        startWithTheNote()
        val add = server.await { JSONObject(server.account(ACCOUNT).changesOf("note").first().toString()) }
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        app.awaitSleep("note")
        push(first, second)
        waitUntilApplied(second)

        return add
    }

    // The copy is at version 1, the server at 3, and the answer with 3 waits for Simperium's pool. Returns what lets
    // the pool go on, and the two changes that the app was not told of.
    private fun holdTheTaskOfANewerVersion(before: () -> Unit = {}): Triple<() -> Unit, JSONObject, JSONObject> {
        startWithTheNote()
        before()
        val (first, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsEntities = true
        push(second)
        waitForRequest("e:$KEY.3")
        val latches = List(app.pool.corePoolSize) { CountDownLatch(1) }
        latches.forEach { latch -> app.pool.execute { latch.await(20, TimeUnit.SECONDS) } }
        server.sendHeldEntities()
        app.waitUntil("its task waits") { app.pool.queue.size == 1 }

        return Triple({ latches.forEach { it.countDown() } }, first, second)
    }

    @Test
    fun storesANewerVersionThatItMergesIntoAnEditedRow() {
        missAChange()

        server.sendHeldEntities()

        // With nothing more typed, the edit that waited is sent.
        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun syncsAnEditThatTheServerAppliesAfterTheNewerVersion() {
        startWithTheNote()
        server.holdsChanges = true
        edit(START.mine())
        waitForRequest("c:{")
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        server.holdsEntities = true
        push(second)
        waitForRequest("e:$KEY.3")

        server.sendHeldEntities()
        settle()
        server.sendHeldChanges()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun syncsAnEditOnceThatTheNewerVersionAlreadyHas() {
        startWithTheNote()
        server.holdsAnswers = true
        edit(START.mine())
        app.waitUntil("the server has the edit") { serverNote() == 2 to START.mine() }
        val (first) = elsewhere(THEIRS.mine())
        server.holdsEntities = true
        push(first)
        waitForRequest("e:$KEY.3")

        server.sendHeldEntities()
        settle()
        server.holdsAnswers = false
        server.sendHeldAnswers()

        assertSynced(3, THEIRS.mine())
        assertStillSyncs()
    }

    @Test
    fun syncsEachWordOnceOverLaterMissedChanges() {
        startWithTheNote()
        val words = mutableListOf<String>()

        for (round in 1..3) {
            app.disconnect()
            edit(app.content(KEY) + "mine$round.\n")
            val (_, second) = elsewhere(
                "missed$round.\n" + serverNote()!!.second,
                "theirs$round.\nmissed$round.\n" + serverNote()!!.second,
            )
            reconnectWithoutWhatWasMissed()
            push(second)
            waitForRequest("e:$KEY.${second.getInt("ev")}")
            server.sendHeldEntities()
            app.waitUntil("the text of round $round arrives") { "theirs$round." in app.content(KEY).orEmpty() }
            settle()
            server.holdsMissedChanges = false
            edit(app.content(KEY) + "more$round.\n")
            app.waitUntil("round $round is synced") {
                "more$round." in serverNote()!!.second && isNothingWaiting()
            }
            settle()
            words += listOf("mine$round.", "missed$round.", "theirs$round.", "more$round.")
        }

        assertEachOnce(words)
    }

    // A change that the app was never told of, then one it can't apply, with an edit that waits.
    private fun missAChange() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (_, second) = elsewhere(THEIRS, THEIRS_TOO)
        reconnectWithoutWhatWasMissed()
        push(second)
        waitForRequest("e:$KEY.3")
    }

    // The row has an edit that the server doesn't, and the copy is at the version that the answer is for.
    private fun leaveAnUnsentEditAtTheVersionOfTheCopy(isRecorded: Boolean) {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        server.holdsChanges = true
        app.reconnect()
        app.waitUntil("the change is merged into the edit") {
            copy() == 2 to THEIRS && app.content(KEY) == THEIRS.mine()
        }
        app.kill()
        server.loseHeldChanges()
        if (!isRecorded) app.execSql("DROP TABLE IF EXISTS unwritten_rows")
        app = newApp()
        server.requests.clear()
        app.start()
        waitForRequest("\"name\":\"note\"")
        settle()

        push(first)
        waitForRequest("e:$KEY.2")
        settle()
        assertEquals("row", THEIRS.mine(), app.content(KEY))
        server.holdsChanges = false
        server.sendHeldChanges()

        assertSynced(3, THEIRS.mine())
    }

    private fun assertEachOnce(words: List<String>) {
        fun counts(text: String?) = words.associateWith { word -> text.orEmpty().split(word).size - 1 }
        val once = words.associateWith { 1 }
        assertEquals("server, row", listOf(once, once), listOf(counts(serverNote()!!.second), counts(app.content(KEY))))
        assertEquals("synced copy", serverNote(), copy())
    }

    // The order measured against the server: a change, the same again, then the answer to the edit made meanwhile.
    private fun answerItsEditBeforeTheOlderVersion() {
        startWithTheNote()
        app.disconnect()
        edit(START.mine())
        val (first) = elsewhere(THEIRS)
        reconnectWithoutWhatWasMissed()
        server.holdsChanges = true
        push(first)
        waitForRequest("c:{")
        push(first)
        waitForRequest("e:$KEY.2")
        server.sendHeldChanges()
        app.waitUntil("the edit is answered") { copy() == 3 to THEIRS.mine() && isNothingWaiting() }
    }

    private fun loadHistory(versions: MutableList<Int>, isComplete: AtomicBoolean) = note().getRevisions(
        KEY,
        5,
        object : Bucket.RevisionsRequestCallbacks<BucketObject> {
            override fun onComplete(revisions: MutableMap<Int, BucketObject>) = isComplete.set(true)

            override fun onRevision(key: String, version: Int, data: JSONObject) {
                versions.add(version)
            }

            override fun onError(exception: Throwable) = throw AssertionError(exception)
        },
    )

    @Test
    fun storesTheCopyAndRowWhenTheirRecordCannotBeWritten() = storesAChangeWhenItsRecordIsRefused("INSERT")

    @Test
    fun storesTheRowWhenItsRecordCannotBeRemoved() = storesAChangeWhenItsRecordIsRefused("DELETE")

    // The refusal rolls back the transaction that it is in, as a full disk can.
    private fun storesAChangeWhenItsRecordIsRefused(write: String) {
        startWithTheNote()
        createRecord()
        app.execSql("CREATE TRIGGER t BEFORE $write ON unwritten_rows BEGIN SELECT RAISE(ROLLBACK, 'refused'); END")
        val (first) = elsewhere(THEIRS)

        push(first)
        waitUntilApplied(first)

        assertEquals("synced copy, row", (2 to THEIRS) to THEIRS, copy() to app.content(KEY))
    }

    private fun startWithTheNote() {
        app = newApp()
        app.logIn(ACCOUNT)
        waitForRequest("\"name\":\"note\"")
        app.waitUntil("the index is in") { note().hasChangeVersion() }
        val (first) = elsewhere(START)
        app.awaitSleep("note")
        push(first)
        app.waitUntil("the note arrives") { copy() == 1 to START && app.content(KEY) == START }
        server.requests.clear()
    }

    // Simperium looks in this map for the note that it hands to the app, once the synced copy at [version] is stored
    // and before it writes the row. A transaction is open during either write, which every other read would wait for.
    @Suppress("UNCHECKED_CAST")
    private fun betweenCopyAndRow(version: Int, action: () -> Unit) {
        val bucket = note()
        val backups = ReflectionHelpers.getField<MutableMap<String, Any>>(bucket, "mBackupStore")
        val isArmed = AtomicBoolean(true)
        val watched = object : MutableMap<String, Any> by backups {
            override fun get(key: String): Any? {
                val isChangeThread = Thread.currentThread().name == "simperium.processor.note"
                if (isChangeThread && copy()?.first == version && isArmed.compareAndSet(true, false)) action()

                return backups[key]
            }
        }
        ReflectionHelpers.setField(bucket, "mBackupStore", watched)
    }

    // The interrupted wait of a change thread that a test holds ends the thread where it stands, as a process would.
    private fun killWithItsChangeThread() {
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            app.kill()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    private fun createRecord() = app.execSql(
        "CREATE TABLE IF NOT EXISTS unwritten_rows " +
            "(bucket TEXT NOT NULL, key TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY (bucket, key))",
    )

    private fun mark(version: Int) {
        createRecord()
        app.execSql("INSERT OR REPLACE INTO unwritten_rows VALUES ('note', '$KEY', $version)")
    }

    private fun marks(): List<String> = runCatching {
        app.database.rawQuery("SELECT bucket, key, version FROM unwritten_rows", null).use { rows ->
            generateSequence { rows.takeIf { it.moveToNext() } }
                .map { "${it.getString(0)} ${it.getString(1)} ${it.getInt(2)}" }
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun newApp() =
        SyncedApp(context, server, queueFault = queueFault, storeFault = storeFault, ghostFault = ghostFault)
            .also { apps.add(it) }

    @Suppress("UNCHECKED_CAST")
    private fun note() = app.buckets.getValue("note") as Bucket<BucketObject>

    private fun edit(text: String) {
        note().get(KEY).apply { setProperty("content", text) }.save()
        app.waitUntil("the edit is stored") { app.content(KEY) == text }
    }

    /** Another device stores each of [texts] in the note. Returns the changes, which the app isn't told of. */
    private fun elsewhere(vararg texts: String): List<JSONObject> = server.await {
        texts.map { text ->
            val account = server.account(ACCOUNT)
            val data = account.entitiesOf("note")[KEY]?.data?.let { JSONObject(it.toString()) } ?: emptyNote()
            server.change(account, "note", KEY, data.put("content", text))
        }
    }

    // With every property, as each client stores a note. Without them the app's row differs from its synced copy.
    private fun emptyNote() = JSONObject()
        .put("tags", JSONArray())
        .put("systemTags", JSONArray())
        .put("deleted", false)
        .put("shareURL", "")
        .put("publishURL", "")
        .put("creationDate", 1_700_000_000)
        .put("modificationDate", 1_700_000_000)

    /** As the server sends what was missed: one change for all of them, with the change version of the last. */
    private fun together(first: JSONObject, last: JSONObject): JSONObject = server.await {
        val versions = server.account(ACCOUNT).versions
        val from = versions.getValue(Triple("note", KEY, first.getInt("sv")))
        val to = versions.getValue(Triple("note", KEY, last.getInt("ev")))

        JSONObject(last.toString())
            .put("sv", first.getInt("sv"))
            .put("v", JSONDiff.diff(from, to).getJSONObject("v"))
    }

    private fun push(vararg changes: JSONObject) = server.await {
        server.socket.receive("note", "c:" + JSONArray(changes.toList()))
    }

    private fun reconnectWithoutWhatWasMissed() {
        server.holdsMissedChanges = true
        server.holdsEntities = true
        server.requests.clear()
        app.reconnect()
        waitForRequest("\"name\":\"note\"")
    }

    private fun waitForRequest(part: String) =
        app.waitUntil("the app sends $part") { server.requests.any { part in it } }

    // The change version is stored once the row is, which is after the synced copy.
    private fun waitUntilApplied(change: JSONObject) =
        app.waitUntil("the change is applied") { note().changeVersion == change.getString("cv") }

    private fun hasRow(): Boolean = app.database
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf("note", KEY))
        .use { it.moveToFirst() }

    private fun serverNote(): Pair<Int, String>? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.let { it.version to it.data.getString("content") }
    }

    private fun copy(): Pair<Int, String>? = runCatching {
        ReflectionHelpers.callInstanceMethod<Ghost>(note(), "getGhost", ClassParameter.from(String::class.java, KEY))
    }.getOrNull()?.let { it.version to it.diffableValue.optString("content") }

    private fun isNothingWaiting() = app.sentChanges("note").isEmpty() && app.queuedChanges("note").isEmpty()

    /** The server, the synced copy and the row end at [text], and nothing waits to be sent. */
    private fun assertSynced(version: Int, text: String) {
        fun state() = listOf(serverNote(), copy(), app.content(KEY))
        val expected = listOf(version to text, version to text, text)

        runCatching { app.waitUntil("the note is synced") { state() == expected && isNothingWaiting() } }
        // Time for an answer that is still on its way.
        settle()
        assertEquals("server, synced copy, row", expected, state())
        assertEquals("rows left to write", emptyList<String>(), marks())
    }

    private fun assertStillSyncs() {
        val text = app.content(KEY) + "typed later\n"
        val version = serverNote()!!.first
        edit(text)
        assertSynced(version + 1, text)
    }

    // What an earlier request had dropped goes too, not only what the last one had.
    private fun assertNothingStored(bucket: String) =
        assertEquals("stored changes", emptySet<String>() to emptySet<String>(), app.storedChanges(bucket))

    private fun settle() {
        val end = System.currentTimeMillis() + SETTLE_MILLIS
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun String.mine() = replace("line 4", "line 4 mine")

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "n"
        private const val TAG = "work"
        private const val START = "line 1\nline 2\nline 3\nline 4\n"
        private const val THEIRS = "line 1 theirs\nline 2\nline 3\nline 4\n"
        private const val THEIRS_TOO = "line 1 theirs\nline 2 theirs\nline 3\nline 4\n"
        private const val SETTLE_MILLIS = 1_500L

        @JvmStatic
        @BeforeClass
        fun allowTrustStore() = ChangesAfterLoginTest.allowSimperiumTrustStore()

        @JvmStatic
        @AfterClass
        fun restoreTrustStore() = ChangesAfterLoginTest.restoreTrustStoreDefault()
    }
}
