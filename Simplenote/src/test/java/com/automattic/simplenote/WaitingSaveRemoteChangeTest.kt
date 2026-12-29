package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.storage.StorageProvider.BucketStore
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
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** Changes from the server while saves of a note that no editor shows wait to be stored. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WaitingSaveRemoteChangeTest {
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp

    private val heldSaves = CopyOnWriteArrayList<CountDownLatch>()

    @Volatile
    private var isHolding = false

    @Volatile
    private var isSyncedCopyFull = false

    @Volatile
    private var syncedCopiesTurnedDown = 0

    @After
    fun close() {
        releaseAll()
        app.kill()
        server.stop()
    }

    @Test
    fun aSecondChangeStaysWhenTheSaveCarriedOverTheFirstIsStillOnItsWay() {
        carryTheFirstChangeAndHoldTheCarriedSave()

        changeElsewhere(::editFirst)
        app.waitUntil("the second change is in") { "Longer first" in storedContent() }
        releaseAll()

        assertEverywhere(editFirst(editTitle(NOTE)) + " Mine.")
        assertNeverUndone("Longer first")
    }

    @Test
    fun aThirdChangeStaysWhenTheSaveCarriedOverTheSecondIsStillOnItsWay() {
        carryTheFirstChangeAndHoldTheCarriedSave()
        changeElsewhere(::editFirst)
        app.waitUntil("the second change is in") { "Longer first" in storedContent() }
        releaseNext()
        waitForHeldSave()

        changeElsewhere(::editLast)
        app.waitUntil("the third change is in") { "Longer last" in storedContent() }
        releaseAll()

        assertEverywhere(editLast(editFirst(editTitle(NOTE))) + " Mine.")
        assertNeverUndone("Longer first")
        assertNeverUndone("Longer last")
    }

    @Test
    fun aPinTakenBackStaysSoWhenTheSyncedCopyOfTheAnswerFoundNoRoom() {
        startWithTheNote("one")

        answerWithNoRoom({ it.isPinned = true }, { it.isPinned = false })

        assertEverywhere("one")
        assertEquals("pinned on the server", false, "pinned" in serverData().getJSONArray("systemTags").toString())
        assertEquals("pinned in the app", false, notes().get(KEY).isPinned)
    }

    @Test
    fun textTakenBackStaysSoWhenTheSyncedCopyOfTheAnswerFoundNoRoom() {
        startWithTheNote("one")

        answerWithNoRoom({ it.content = "one\nmilk" }, { it.content = "one" })

        assertEverywhere("one")
    }

    // The app can't apply the deletion again to a row that has made it, and merges the two sides itself.
    @Test
    fun aLinePutBackStaysWhenTheSyncedCopyOfTheAnswerFoundNoRoom() {
        startWithTheNote("one\nmilk and bread\ntwo")

        answerWithNoRoom({ it.content = "one\ntwo" }, { it.content = "one\nmilk and bread\ntwo" })

        assertEverywhere("one\nmilk and bread\ntwo")
    }

    @Test
    fun aLinePartlyPutBackAndStoredStaysWhenTheSyncedCopyOfTheAnswerFoundNoRoom() {
        startWithTheNote("one\nmilk and bread\ntwo")

        answerWithNoRoom({ it.content = "one\ntwo" }, { it.content = "one\nmilk\ntwo" }, isSaveHeld = false)

        assertEverywhere("one\nmilk\ntwo")
    }

    @Test
    fun aWordChangedAgainMakesNoNewNoteWhenTheSyncedCopyOfTheAnswerFoundNoRoom() {
        startWithTheNote("Title\nbuy milk today")

        answerWithNoRoom(
            { it.content = "Title\nbuy bread today" },
            { it.content = "Title\nbuy eggs today" },
        )

        assertEverywhere("Title\nbuy eggs today")
    }

    // The first save is held, a change arrives and is carried over it, and the save that this makes is held too.
    private fun carryTheFirstChangeAndHoldTheCarriedSave() {
        startWithTheNote(NOTE)
        holdSaves()
        save { it.content = "$NOTE Mine." }
        waitForHeldSave()
        changeElsewhere(::editTitle)
        app.waitUntil("the first change is in") { "Big title" in storedContent() }
        releaseNext()
        waitForHeldSave()
        app.waitUntil("the text reaches the server") { "Mine." in serverData().getString("content") }
    }

    // [first] is sent, and [then] waits to be stored, or is stored unless [isSaveHeld], when the answer to [first]
    // finds no room for its synced copy.
    private fun answerWithNoRoom(first: (Note) -> Unit, then: (Note) -> Unit, isSaveHeld: Boolean = true) {
        server.holdsAnswers = true
        save(first)
        app.waitUntil("the server has the change") { server.await { versions().size } == 2 }
        if (isSaveHeld) holdSaves()
        save(then)
        if (isSaveHeld) {
            waitForHeldSave()
        } else {
            app.waitUntil("the next change is queued") { app.queuedChanges("note").size == 1 }
        }

        isSyncedCopyFull = true
        server.await {
            server.holdsAnswers = false
            server.sendHeldAnswers()
        }
        app.waitUntil("there is no room for the synced copy") { syncedCopiesTurnedDown > 0 }
        waitFor(Duration.ofSeconds(1))
        isSyncedCopyFull = false
        waitFor(Duration.ofSeconds(31))
        app.waitUntil("the change is back") { notes().getGhost(KEY).version >= 2 }
        releaseAll()
    }

    private fun startWithTheNote(content: String) {
        // With every property, as each client stores a note. Without them the app's row differs from a queued save.
        val data = JSONObject()
            .put("content", content)
            .put("tags", JSONArray())
            .put("systemTags", JSONArray())
            .put("deleted", false)
            .put("shareURL", "")
            .put("publishURL", "")
            .put("creationDate", 1_700_000_000)
            .put("modificationDate", 1_700_000_000)
        server.await { server.change(server.account(ACCOUNT), "note", KEY, data) }
        app = SyncedApp(
            ApplicationProvider.getApplicationContext<Application>(),
            server,
            ghostFault = ::faultyGhosts,
        )
        app.logIn(ACCOUNT)
        app.assertSyncedWith(ACCOUNT)
        // The download stores the note twice, and the second one can still be on its way. It would undo an edit.
        app.waitUntil("the download is stored") { !app.isWriting() }
    }

    private fun faultyGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost?) {
            if (isSyncedCopyFull && (ghost?.version ?: 0) > 0) {
                syncedCopiesTurnedDown++
                throw SQLiteFullException("database or disk is full")
            }
            ghosts.saveGhost(bucket, ghost)
        }
    }

    /** Keeps the bucket's pool from storing each save until it is released. */
    private fun holdSaves() {
        isHolding = true
        val store = ReflectionHelpers.getField<Any>(notes(), "mStorage")
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val held = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val isFromQueue = method.name == "save" && (args[0] as Note).isFromWriteQueue
            if (isFromQueue && isHolding && Looper.myLooper() != Looper.getMainLooper()) {
                val released = CountDownLatch(1)
                heldSaves.add(released)
                released.await()
            }
            try {
                method.invoke(store, *args.orEmpty())
            } catch (exception: InvocationTargetException) {
                throw exception.targetException
            }
        }
        ReflectionHelpers.setField(notes(), "mStorage", held)
    }

    private fun waitForHeldSave() = app.waitUntil("a save waits to be stored") { heldSaves.isNotEmpty() }

    private fun releaseNext() = heldSaves.removeAt(0).countDown()

    private fun releaseAll() {
        isHolding = false
        while (heldSaves.isNotEmpty()) releaseNext()
    }

    private fun waitFor(duration: Duration) {
        shadowOf(Looper.getMainLooper()).idleFor(duration)
        Thread.sleep(duration.toMillis().coerceAtMost(8_000))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun save(edit: (Note) -> Unit) = notes().getNewest(KEY).apply(edit).save()

    private fun storedContent() = app.content(notes(), KEY).orEmpty()

    private fun changeElsewhere(edit: (String) -> String) {
        val change = server.await {
            val data = JSONObject(serverData().toString())
            data.put("content", edit(data.getString("content")))
            server.change(server.account(ACCOUNT), "note", KEY, data)
        }
        server.push(server.account(ACCOUNT), "note", change)
    }

    // Only on the server's thread, or once it is quiet.
    private fun serverData() = server.account(ACCOUNT).entitiesOf("note").getValue(KEY).data

    private fun versions() = server.account(ACCOUNT).versions.keys
        .filter { it.first == "note" && it.second == KEY }

    private fun assertEverywhere(content: String) {
        waitFor(Duration.ofSeconds(8))
        app.assertSyncedWith(ACCOUNT)
        assertEquals("on the server", content, server.await { serverData().getString("content") })
        assertEquals("in the app", content, storedContent())
        assertEquals("notes on the server", 1, server.await { server.account(ACCOUNT).entitiesOf("note").size })
        assertEquals("notes in the app", 1, notes().count())
    }

    /** Once the server has [words], no later version of the note lacks them. */
    private fun assertNeverUndone(words: String) {
        val contents = server.await {
            val all = server.account(ACCOUNT).versions
            versions().sortedBy { it.third }.map { all.getValue(it).getString("content") }
        }
        val since = contents.dropWhile { words !in it }
        assertEquals("versions without \"$words\"", emptyList<String>(), since.filter { words !in it })
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "typed"
        private const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."

        private fun editTitle(content: String) = content.replace("Title", "Big title")

        private fun editFirst(content: String) = content.replace("First", "Longer first")

        private fun editLast(content: String) = content.replace("Last", "Longer last")

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
