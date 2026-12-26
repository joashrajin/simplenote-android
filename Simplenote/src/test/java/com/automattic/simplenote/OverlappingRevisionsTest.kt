package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/** Loads of note versions that are open at once, as after History was closed and opened again while it was loading. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OverlappingRevisionsTest {
    private val app = SyncedEditor()
    private val crashes = CopyOnWriteArrayList<String>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null

    private class Load : Bucket.RevisionsRequestCallbacks<Note> {
        @Volatile
        var versions: Set<Int>? = null

        override fun onComplete(revisions: MutableMap<Int, Note>) {
            versions = revisions.keys.toSet()
        }

        @Volatile
        var error: Throwable? = null

        override fun onRevision(key: String, version: Int, data: JSONObject) = Unit

        override fun onError(exception: Throwable) {
            error = exception
        }
    }

    @Before
    fun catchCrashes() {
        defaultCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, crash -> crashes.add("${thread.name}: $crash") }
    }

    @After
    fun close() {
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        app.close()
    }

    // Fails when the library's list is gone or renamed.
    @Test
    fun theListOfLoadsIsTheAppsOwn() {
        openNote(1)
        val list = ReflectionHelpers.getField<Any>(app.channel(), "revisionCollectors")

        assertEquals(RevisionRequests::class.java, list.javaClass.enclosingClass)
    }

    @Test
    fun twoLoadsOfANoteBothGetEveryVersion() {
        openNote(4)
        assertLoadsOfTheOpenNote(2)
    }

    @Test
    fun threeLoadsOfANoteAllGetEveryVersion() {
        openNote(4)
        assertLoadsOfTheOpenNote(3)
    }

    @Test
    fun loadsOfTwoNotesBothGetEveryVersion() {
        openNote(4)
        val other = createOtherNote()

        val (first, second) = loadAtOnce(SyncedEditor.KEY, other)

        assertVersions(setOf(1, 2, 3), first)
        assertVersions(setOf(1), second)
        assertUnchanged("Version 4", 4)
    }

    @Test
    fun aLoadWhoseConnectionWasLostDoesNotGetInTheWayOfTheNext() {
        openNote(4)
        app.server.holdsReplies = true
        val lost = load(SyncedEditor.KEY)
        waitForLoads(1)
        app.server.await { app.server.loseReplies() }
        app.disconnect()
        app.server.holdsReplies = false
        app.reconnect()
        app.settle()

        val next = load(SyncedEditor.KEY)

        assertVersions(setOf(1, 2, 3), next)
        assertVersions(setOf(1, 2, 3), lost)
        assertUnchanged("Version 4", 4)
    }

    @Test
    fun simperiumsOwnRequestForAVersionThatALoadAsksForIsAnswered() {
        openNote(4)
        app.server.holdsReplies = true
        val load = load(SyncedEditor.KEY)
        waitForLoads(1)
        // As after a change that can't be applied, on a thread that isn't starting a load.
        ReflectionHelpers.callInstanceMethod<Unit>(
            app.channel(),
            "sendObjectVersionRequest",
            ClassParameter.from(String::class.java, SyncedEditor.KEY),
            ClassParameter.from(Int::class.javaPrimitiveType, 3),
        )

        app.server.releaseReplies(0)

        assertVersions(setOf(1, 2, 3), load)
        // The bucket stores what it asked for, here an older version.
        app.waitUntil("the bucket has its answer") { ghost().version == 3 }
    }

    @Test
    fun aChangeFromAnotherDeviceArrivesWhileLoadsOverlap() {
        openNote(4)
        app.server.holdsReplies = true
        val loads = List(2) { load(SyncedEditor.KEY) }
        waitForLoads(2)
        app.changeElsewhere({ "Version 5" })

        app.server.releaseReplies(0)
        app.waitUntilReceived()

        loads.forEach { assertVersions(setOf(1, 2, 3), it) }
        assertUnchanged("Version 5", 5)
    }

    // An answer that the server doesn't have a version lowers what every open load waits for, so this one ends early.
    @Test
    fun aVersionThatAnotherNoteLacksLeavesTheOpenNoteAsItIs() {
        openNote(4)
        val other = createOtherNote()
        forget(other, 1)

        val (_, open) = loadAtOnce(other, SyncedEditor.KEY)

        app.waitUntil("the load of the open note ends") { open.versions != null }
        assertUnchanged("Version 4", 4)
    }

    @Test
    fun twoLoadsOfANoteThatLacksAVersionBothEnd() {
        openNote(4)
        forget(SyncedEditor.KEY, 1)

        val loads = loadAtOnce(SyncedEditor.KEY, SyncedEditor.KEY)

        loads.forEach { assertVersions(setOf(2, 3), it) }
        assertUnchanged("Version 4", 4)
    }

    // Simperium empties its list when it refuses a load, without taking the loads out one by one.
    @Test
    fun loadsAfterARefusedOneLeaveANoteOfTwoVersionsAsItIs() = assertLoadsAfterARefusedOne(2)

    @Test
    fun loadsAfterARefusedOneLeaveANoteOfFiveVersionsAsItIs() = assertLoadsAfterARefusedOne(5)

    @Test
    fun nothingIsKeptOfARefusedLoad() {
        openNote(2)
        app.disconnect()
        val refused = refusedLoad()

        app.waitUntil("the refused load can be collected") {
            System.gc()
            refused.get() == null
        }
    }

    @Test
    fun whatALoadThrowsItselfIsStillThrown() {
        openNote(4)
        app.notes.getRevisions(
            app.notes.get(SyncedEditor.KEY),
            30,
            object : Bucket.RevisionsRequestCallbacks<Note> by Load() {
                override fun onComplete(revisions: MutableMap<Int, Note>) =
                    throw ConcurrentModificationException("from the load")
            },
        )

        app.waitUntil("it is thrown") { crashes.isNotEmpty() }
        assertEquals(true, crashes.single().endsWith("from the load"))
        crashes.clear()
    }

    private fun assertLoadsOfTheOpenNote(count: Int) {
        val loads = loadAtOnce(*Array(count) { SyncedEditor.KEY })

        loads.forEach { assertVersions(setOf(1, 2, 3), it) }
        assertUnchanged("Version 4", 4)
    }

    private fun openNote(version: Int) {
        app.open("Version 1")
        (2..version).forEach { next ->
            app.changeElsewhere({ "Version $next" })
            app.waitUntilReceived()
            app.settle()
        }
    }

    private fun assertLoadsAfterARefusedOne(version: Int) {
        openNote(version)
        app.disconnect()
        refusedLoad()
        app.reconnect()
        app.settle()

        val loads = loadAtOnce(SyncedEditor.KEY, SyncedEditor.KEY)

        loads.forEach { assertVersions((1 until version).toSet(), it) }
        assertUnchanged("Version $version", version)
    }

    private fun refusedLoad(): WeakReference<Load> {
        val load = load(SyncedEditor.KEY)
        app.waitUntil("the load is refused") { load.error != null }

        return WeakReference(load)
    }

    private fun load(key: String) = Load().also { app.notes.getRevisions(app.notes.get(key), 30, it) }

    /** Starts a load of each of [keys] before the server answers any of them. */
    private fun loadAtOnce(vararg keys: String): List<Load> {
        app.server.holdsReplies = true
        val loads = keys.mapIndexed { index, key -> load(key).also { waitForLoads(index + 1) } }
        app.server.releaseReplies(0)

        return loads
    }

    private fun waitForLoads(count: Int) = app.waitUntil("$count loads are open") {
        ReflectionHelpers.getField<List<Any>>(app.channel(), "revisionCollectors").size == count
    }

    private fun assertVersions(versions: Set<Int>, load: Load) {
        runCatching { app.waitUntil("a load ends") { load.versions != null } }.onFailure {
            assertEquals("thrown", emptyList<String>(), crashes.toList())
            throw it
        }
        assertEquals(versions, load.versions)
    }

    private fun ghost(): Ghost = ReflectionHelpers.callInstanceMethod(
        app.notes,
        "getGhost",
        ClassParameter.from(String::class.java, SyncedEditor.KEY),
    )

    /** The open note has [text] in the store, in the copy of the server's and in the editor, and nothing was thrown. */
    private fun assertUnchanged(text: String, version: Int) {
        app.settle()
        assertEquals("thrown", emptyList<String>(), crashes.toList())
        assertEquals("stored", text, app.storedContent())
        assertEquals("ghost", text to version, ghost().diffableValue.getString("content") to ghost().version)
        assertEquals("editor", text, app.editor().text.toString())
    }

    private fun createOtherNote(): String {
        val note = app.notes.newObject()
        note.content = "Other"
        note.save()
        app.settle()
        note.content = "Other, edited"
        note.save()
        app.settle()

        return note.simperiumKey
    }

    private fun forget(key: String, version: Int) = app.server.await {
        app.server.account("me").versions.keys.removeAll { it.second == key && it.third == version }
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun setUp() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
