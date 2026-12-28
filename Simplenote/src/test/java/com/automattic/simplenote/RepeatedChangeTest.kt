package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.util.JSONDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The server can send a change that has been applied already, around a reconnect. Simperium can't apply it again and
 * asks for the version that the change made, which the app has by the time the answer is in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RepeatedChangeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeSimperiumServer().apply { transformsOldChanges = true }
    private val apps = mutableListOf<SyncedApp>()
    private var ghostFault: (GhostStorageProvider) -> GhostStorageProvider = { it }
    private lateinit var app: SyncedApp

    @After
    fun stop() {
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
        var isFatal = false
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost) {
                    ghosts.saveGhost(bucket, ghost)
                    if (isFatal && bucket?.name == "note") {
                        isFatal = false
                        throw Error("the process ends between the synced copy and the row")
                    }
                }
            }
        }
        startWithTheNote()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            isFatal = true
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

        fun counts(text: String?) = words.associateWith { word -> text.orEmpty().split(word).size - 1 }
        val once = words.associateWith { 1 }
        assertEquals("server, row", listOf(once, once), listOf(counts(serverNote()!!.second), counts(app.content(KEY))))
        assertEquals("synced copy", serverNote(), copy())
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

    // The row has an edit that the server doesn't, and the copy is at the version that the answer is for.
    @Test
    fun keepsAnUnsentEditWhenAnEarlierProcessStoredTheVersionItAsksFor() {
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
        val isHeld = AtomicBoolean()
        val isBetween = AtomicBoolean()
        ghostFault = { ghosts ->
            object : GhostStorageProvider by ghosts {
                override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost) {
                    ghosts.saveGhost(bucket, ghost)
                    if (isHeld.compareAndSet(true, false)) {
                        isBetween.set(true)
                        resume.await(10, TimeUnit.SECONDS)
                    }
                }
            }
        }
        val (release, first, second) = holdTheTaskOfANewerVersion()
        isHeld.set(true)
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
        app.waitUntil("the newer version is stored") { copy() == 3 to THEIRS_TOO }
        resume.countDown()

        assertSynced(3, THEIRS_TOO)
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
        app.waitUntil("the add is applied again") { copy()?.first == 1 }
        server.sendHeldChanges()

        assertSynced(4, THEIRS_TOO.mine())
        assertStillSyncs()
    }

    @Test
    fun storesANoteThatIsMadeAgainAfterItsDeletion() {
        addAndChangeTwice()
        push(server.await { server.change(server.account(ACCOUNT), "note", KEY, null) })
        app.waitUntil("the note is deleted") { app.content(KEY) == null }

        push(elsewhere(START).single())
        app.waitUntil("the note is made again") { copy() == 1 to START && app.content(KEY) == START }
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

    private fun startWithTheNote() {
        app = newApp()
        app.logIn(ACCOUNT)
        waitForRequest("\"name\":\"note\"")
        app.waitUntil("the index is in") { note().hasChangeVersion() }
        val (first) = elsewhere(START)
        push(first)
        app.waitUntil("the note arrives") { copy() == 1 to START && app.content(KEY) == START }
        server.requests.clear()
    }

    private fun newApp() = SyncedApp(context, server, ghostFault = ghostFault).also { apps.add(it) }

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
    }

    private fun assertStillSyncs() {
        val text = app.content(KEY) + "typed later\n"
        val version = serverNote()!!.first
        edit(text)
        assertSynced(version + 1, text)
    }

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
