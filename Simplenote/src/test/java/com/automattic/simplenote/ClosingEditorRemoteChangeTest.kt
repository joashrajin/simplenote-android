package com.automattic.simplenote

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.models.unsavedKeys
import com.automattic.simplenote.utils.AuthUtils
import com.simperium.android.PersistentStore
import com.simperium.client.GhostStorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONArray
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger

/**
 * A change from another device can arrive while the last save of an editor that is closing still waits to be stored.
 * Both sides have to stay, in the app and on the server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClosingEditorRemoteChangeTest {
    private val app = SyncedEditor()
    private val heldSaves = mutableListOf<CountDownLatch>()
    private lateinit var unheld: Any
    private lateinit var releaseHeld: () -> Unit

    @After
    fun close() {
        heldSaves.forEach { it.countDown() }
        app.close()
    }

    @Test
    fun aChangeThatArrivesAfterTheEditorHasGoneStaysWithTheWaitingSave() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(MERGED)
        assertNeverUndone("Big title")
    }

    @Test
    fun aChangeThatIsBeingMergedAsTheEditorGoesStaysWithTheWaitingSave() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        val pane = app.pane()

        app.changeElsewhere(editTitle)
        app.waitWithoutTheMainThread("the change waits for the editor") { isChangeThreadWaitingForMain() }
        removeEditor()
        app.idle()
        assertNotNull("the editor's merge never ends", ReflectionHelpers.getField<Any?>(pane, "mMerge"))
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(MERGED)
        assertNeverUndone("Big title")
    }

    @Test
    fun aSecondChangeStaysWhenTheEditorsMergeIsStillOnItsWayToTheStore() {
        app.open(NOTE)
        val releaseMerge = holdSaves()
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.waitUntil("the editor has the change") { app.text().startsWith("Big title") }
        // Holds the save that the editor makes as it goes, which is handed over once the merge's is stored.
        val release = holdSaves()
        app.destroy()
        val stored = CountDownLatch(1)
        app.notes.addOnSaveObjectListener { _, _ -> stored.countDown() }
        releaseMerge()
        app.waitUntil("the merge is stored") { stored.count == 0L }

        app.changeElsewhere(editFirst)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(editFirst(editTitle(NOTE)))
        assertNeverUndone("Opening")
    }

    @Test
    fun theNoteOpenAgainBeforeTheSaveIsStoredShowsBoth() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()
        openAgain()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEquals("in the editor", MERGED, app.text())
        assertEverywhere(MERGED)
        assertNeverUndone("Big title")
    }

    @Test
    fun typingInTheNoteOpenedAgainGoesOnBoth() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()
        openAgain()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.type(" More.")
        release()
        app.settle()

        assertEverywhere("$MERGED More.")
        assertNeverUndone("Big title")
    }

    @Test
    fun anEditorOfTheNoteThatStaysBelowShowsBoth() {
        app.open(NOTE)
        val below = app.controller
        below.pause().stop()
        openAgain()
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        release()
        app.settle()
        app.controller = below.restart().start().resume().visible()
        app.settle()

        assertEquals("in the editor", MERGED, app.text())
        assertEverywhere(MERGED)
        assertNeverUndone("Big title")
    }

    @Test
    fun twoChangesInOneMessageBothStayWithTheWaitingSave() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere(editTitle, editFirst)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(MERGED.replace("First", "Opening"))
        assertNeverUndone("Big title")
        assertNeverUndone("Opening")
    }

    @Test
    fun twoChangesInARowBothStayWithTheWaitingSave() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.changeElsewhere(editFirst)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(MERGED.replace("First", "Opening"))
        assertNeverUndone("Big title")
        assertNeverUndone("Opening")
    }

    @Test
    fun theSameTextTypedOnBothIsThereOnce() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere({ "$it Mine." })
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere("$NOTE Mine.")
    }

    @Test
    fun aPinMadeOnBothSendsNothing() {
        app.open(NOTE)
        app.destroy()
        val release = holdSaves()
        app.notes.get(SyncedEditor.KEY).apply { isPinned = true }.save()
        val changes = changeCount()

        app.changeNoteElsewhere({ it.put("systemTags", JSONArray(listOf("pinned"))) })
        app.waitUntilReceived()
        release()
        app.settle()

        assertEquals("changes", changes + 1, changeCount())
        assertEverywhere(NOTE)
    }

    @Test
    fun nothingIsSentForAChangeWhenNoSaveWaits() {
        app.open(NOTE)
        app.type(" Mine.")
        app.destroy()
        app.settle()
        val changes = changeCount()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        assertEquals("changes", changes + 1, changeCount())
        assertEverywhere(MERGED)
    }

    @Test
    fun tagsAndSettingsOfBothSidesStayWithTheWaitingText() {
        app.open(NOTE, tags = listOf("work", "old"))
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()
        app.notes.getNewest(SyncedEditor.KEY).apply {
            tags = listOf("work", "old", "home")
            isPinned = true
        }.save()

        app.changeNoteElsewhere({
            it.put("tags", JSONArray(listOf("work", "trip")))
            it.put("systemTags", JSONArray(listOf("markdown")))
        })
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere("$NOTE Mine.")
        assertEquals(listOf("work", "trip", "home"), app.serverTags())
        assertEquals(listOf("markdown", "pinned"), serverSystemTags())
        assertEquals(listOf("markdown", "pinned"), systemTags())
    }

    @Test
    fun aNoteTrashedElsewhereStaysTrashedWithTheWaitingText() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeNoteElsewhere({ it.put("deleted", true) })
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere("$NOTE Mine.")
        assertEquals(true, app.isTrashedOnServer())
        assertTrue(app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun aNoteTrashedHereWhileItsSaveWaitsKeepsTheOtherText() {
        app.open(NOTE)
        app.destroy()
        val release = holdSaves()
        app.notes.get(SyncedEditor.KEY).apply { isDeleted = true }.save()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        release()
        app.settle()

        assertEverywhere(NOTE.replace("Title", "Big title"))
        assertEquals(true, app.isTrashedOnServer())
        assertNeverUndone("Big title")
    }

    @Test
    fun theSameWordChangedOnBothKeepsThisOneOnceInANewNote() {
        app.open(NOTE)
        val release = holdSaves()
        val editable = app.editor().text!!
        editable.replace(editable.indexOf("Last"), editable.indexOf("Last") + "Last".length, "Final")
        app.destroy()

        app.changeElsewhere({ it.replace("Last", "Closing") })
        app.waitUntilReceived()
        release()
        app.settle()

        val theirs = NOTE.replace("Last", "Closing")
        assertEquals(theirs, app.storedContent())
        assertEquals(theirs, app.serverContent())
        assertEquals(listOf(NOTE.replace("Last", "Final")), app.otherNotes())
    }

    @Test
    fun aRewriteOverTheWaitingTextKeepsItOnceInANewNote() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.changeElsewhere({ REWRITE })
        app.waitUntilReceived()
        release()
        app.settle()

        assertEquals(REWRITE, app.storedContent())
        assertEquals(REWRITE, app.serverContent())
        assertEquals(listOf("$NOTE Mine."), app.otherNotes())
    }

    @Test
    fun aLogoutWhileTheSaveWaitsStoresAndSendsNothingMore() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        val changes = changeCount()

        AuthUtils.logOut(app.application)
        app.idle()
        release()
        app.waitUntil("the save is discarded") { app.notes.getUnstored(SyncedEditor.KEY) == null }
        app.idle()

        assertEquals("rows", 0, app.notes.count())
        assertNull(app.storedContent())
        assertEquals("changes", changes, changeCount())
        assertEquals(NOTE.replace("Title", "Big title"), app.serverContent())
    }

    @Test
    fun aNoteDeletedElsewhereIsNotSentBackByTheWaitingSave() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(" Mine.")
        app.destroy()

        app.deleteElsewhere()
        app.waitUntilReceived()
        val changes = changeCount()
        release()
        app.settle()

        assertNull(app.serverContent())
        assertNull(app.storedContent())
        assertEquals("changes", changes, changeCount())
    }

    @Test
    fun aSaveThatFindsNoRoomAfterAChangeFoundNoneKeepsBoth() {
        app.open(NOTE)
        val release = holdSaves()
        app.type(TOO_MUCH_TEXT)
        app.destroy()

        database().fill()
        app.changeElsewhere(editTitle)
        app.waitUntil("the change is turned down") { !app.channel().isConnected }
        release()
        app.waitUntil("the save fails") { app.notes.unsavedKeys.value.isNotEmpty() }
        database().makeRoom()
        app.idleFor(Duration.ofSeconds(31))
        app.reconnect()
        app.settle()

        assertEverywhere(NOTE.replace("Title", "Big title") + TOO_MUCH_TEXT)
        assertNeverUndone("Big title")
    }

    @Test
    fun aSaveThatFailsBeforeATurnedDownChangeIsDoneStaysWithIt() {
        failTheSaveBeforeTheChangeIsDone { app.changeElsewhere(editTitle) }
        makeRoomAndCatchUp()

        assertEverywhere(NOTE.replace("Title", "Big title") + TOO_MUCH_TEXT)
        assertEquals("notes on the server", 1, serverNotes())
        assertNeverUndone("Big title")
    }

    @Test
    fun twoChangesOfWhichTheFirstIsTurnedDownBothStayWithTheFailedSave() {
        failTheSaveBeforeTheChangeIsDone { app.changeElsewhere(editTitle, editFirst) }
        makeRoomAndCatchUp()

        assertEverywhere(editFirst(editTitle(NOTE)) + TOO_MUCH_TEXT)
        assertEquals("notes on the server", 1, serverNotes())
        assertNeverUndone("Big title")
    }

    @Test
    fun aTurnedDownChangeThatArrivesTwiceStaysOnceWithTheFailedSave() {
        failTheSaveBeforeTheChangeIsDone { app.changeElsewhereAndSendItTwice(editTitle) }
        makeRoomAndCatchUp()

        assertEverywhere(editTitle(NOTE) + TOO_MUCH_TEXT)
        assertEquals("notes on the server", 1, serverNotes())
        assertNeverUndone("Big title")
    }

    @Test
    fun aTurnedDownPinStaysWithTheFailedSave() {
        failTheSaveBeforeTheChangeIsDone {
            app.changeNoteElsewhere({ it.put("systemTags", JSONArray(listOf("pinned"))) })
        }
        makeRoomAndCatchUp()

        assertEverywhere(NOTE + TOO_MUCH_TEXT)
        assertEquals("notes on the server", 1, serverNotes())
        assertEquals(listOf("pinned"), systemTags())
        assertEquals(listOf("pinned"), serverSystemTags())
    }

    // The synced copy is then ahead of the row, and the failed text stored over it would be sent as undoing the change.
    @Test
    fun aFailedSaveStaysApartWhenTheSyncedCopyCantBePutBack() {
        val before = failNextRestore()
        failTheSaveBeforeTheChangeIsDone { app.changeElsewhere(editTitle) }

        assertEquals("the synced copy", before.get() + 1, syncedVersion())
        database().makeRoom()
        app.idleFor(Duration.ofSeconds(31))
        app.waitUntil("the kept text is stored") { app.otherNotes().isNotEmpty() }
        assertEquals(listOf(NOTE + TOO_MUCH_TEXT), app.otherNotes())
    }

    // The save then has the change that the copy was left with, and the next one is merged into it.
    @Test
    fun aSaveThatTookUpAChangeStaysWhenTheNextOneIsTurnedDown() {
        failNextRestore()
        failTheSaveBeforeTheChangeIsDone(holdAt = 2) { app.changeElsewhere(editTitle, editFirst) }
        makeRoomAndCatchUp()

        assertEverywhere(editFirst(editTitle(NOTE)) + TOO_MUCH_TEXT)
        assertNeverUndone("Big title")
    }

    /**
     * A change from another device finds no room, and the save that waits fails while the change thread is still busy
     * with that change: after it has written for the [holdAt]th time, and before it has told anyone.
     */
    private fun failTheSaveBeforeTheChangeIsDone(holdAt: Int = 1, change: () -> Unit) {
        app.open(NOTE)
        val release = holdSaves()
        app.type(TOO_MUCH_TEXT)
        app.destroy()

        writesToBreak?.invoke()
        database().fill()
        val goOn = CountDownLatch(1)
        heldSaves.add(goOn)
        writesBeforeHold.set(holdAt)
        changeThreadGoesOn = goOn
        change()
        app.waitUntil("the change thread has written") { writesBeforeHold.get() == 0 }
        release()
        app.waitUntil("the save fails") { app.notes.unsavedKeys.value.isNotEmpty() }
        goOn.countDown()
        app.waitUntil("the change is done") { app.isChangeThreadAsleep() }
    }

    private fun makeRoomAndCatchUp() {
        database().makeRoom()
        app.idleFor(Duration.ofSeconds(31))
        app.reconnect()
        app.settle()
    }

    /** Leaves no room to put back the synced copy once. Returns the version of the copy before the change. */
    private fun failNextRestore(): AtomicInteger {
        val before = AtomicInteger()
        writesToBreak = {
            before.set(syncedVersion())
            val accounts = AccountStreams.accountRepository(app.application)
            val writes = ReflectionHelpers.getField<BackgroundWrites>(accounts, "backgroundWrites")
            val ghosts = ReflectionHelpers.getField<GhostStorageProvider>(writes, "ghostStore")
            var isArmed = true
            val interfaces = arrayOf<Class<*>>(GhostStorageProvider::class.java)
            val full = Proxy.newProxyInstance(ghosts.javaClass.classLoader, interfaces) { _, method, args ->
                if (method.name == "saveGhost" && isArmed) {
                    isArmed = false
                    throw SQLiteFullException("database or disk is full")
                }
                try {
                    method.invoke(ghosts, *args.orEmpty())
                } catch (exception: InvocationTargetException) {
                    throw exception.targetException
                }
            }
            ReflectionHelpers.setField(writes, "ghostStore", full)
        }
        return before
    }

    private fun syncedVersion() = app.notes.getGhost(SyncedEditor.KEY).version

    private fun serverNotes() = app.server.await { app.server.account("me").entitiesOf("note").size }

    @Test
    fun anUnsentEditAndAWaitingOneBothStayWithAChangeMadeMeanwhile() {
        leaveAnUnsentEditAndAWaitingSave()

        app.changeWhileDisconnected { it.put("content", editTitle(it.getString("content"))) }
        app.reconnect()
        app.waitUntilReceived()
        releaseHeld()
        app.settle()

        assertEverywhere("$MERGED More.")
        assertNeverUndone("Big title")
    }

    @Test
    fun anUnsentEditAndAWaitingOneStayOnceWhenARewriteCannotBeMerged() {
        leaveAnUnsentEditAndAWaitingSave()

        app.changeWhileDisconnected { it.put("content", REWRITE) }
        app.reconnect()
        app.waitUntilReceived()
        releaseHeld()
        app.settle()

        assertEquals(REWRITE, app.storedContent())
        assertEquals(REWRITE, app.serverContent())
        assertEquals(listOf("$NOTE Mine. More."), app.otherNotes())
        assertNeverUndone("Something else")
    }

    @Test
    fun anUnsentEditAndAWaitingOneThatClashAreKeptOnceInOneNewNote() {
        app.open(NOTE)
        app.disconnect()
        app.editor().text!!.replace(NOTE.indexOf("Last"), NOTE.indexOf("Last") + "Last".length, "Final")
        app.pane().saveNoteNow()
        app.waitUntil("the first save is stored") { app.notes.getUnstored(SyncedEditor.KEY) == null }
        val release = holdSaves()
        app.type(" More.")
        app.destroy()

        app.changeWhileDisconnected { it.put("content", it.getString("content").replace("Last", "Closing")) }
        app.reconnect()
        app.waitUntilReceived()
        release()
        app.settle()

        val theirs = NOTE.replace("Last", "Closing")
        assertEquals(theirs, app.storedContent())
        assertEquals(theirs, app.serverContent())
        assertEquals(listOf("${NOTE.replace("Last", "Final")} More."), app.otherNotes())
    }

    /** Offline, with " Mine." stored and not sent, and " More." typed after it in a save that is held. */
    private fun leaveAnUnsentEditAndAWaitingSave() {
        app.open(NOTE)
        app.disconnect()
        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.waitUntil("the first save is stored") { app.notes.getUnstored(SyncedEditor.KEY) == null }
        releaseHeld = holdSaves()
        app.type(" More.")
        app.destroy()
    }

    private fun openAgain() {
        val intent = Intent(app.application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, SyncedEditor.KEY)
        app.controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        app.waitUntil("the editor shows the note") { app.text() == "$NOTE Mine." || app.text() == NOTE }
    }

    @Volatile
    private var changeThreadGoesOn: CountDownLatch? = null
    private val writesBeforeHold = AtomicInteger()
    private var writesToBreak: (() -> Unit)? = null

    private fun database(): SQLiteDatabase {
        val store = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        // Behind the proxy of holdSaves, the guard's store.
        val guarded = if (Proxy.isProxyClass(store.javaClass)) unheld else store
        val dataStore = ReflectionHelpers.getField<Any>(guarded, "\$\$delegate_0")
        val persistent = ReflectionHelpers.getField<PersistentStore>(dataStore, "this$0")
        return ReflectionHelpers.getField(persistent, "mDatabase")
    }

    private fun changeCount() = app.server.await { app.server.account("me").changesOf("note").size }

    private fun serverSystemTags(): List<String> = app.server.await {
        val data = app.server.account("me").entitiesOf("note").getValue(SyncedEditor.KEY).data
        data.getJSONArray("systemTags").strings()
    }

    private fun systemTags() = app.notes.get(SyncedEditor.KEY).diffableValue.getJSONArray("systemTags").strings()

    private fun JSONArray.strings() = List(length()) { getString(it) }

    private fun removeEditor() {
        app.activity.supportFragmentManager.beginTransaction().remove(app.pane()).commitNowAllowingStateLoss()
    }

    private fun isChangeThreadWaitingForMain(): Boolean {
        val processor = ReflectionHelpers.getField<Any>(app.channel(), "mChangeProcessor")
        val thread = ReflectionHelpers.getField<Thread?>(processor, "mThread") ?: return false
        return thread.state == Thread.State.WAITING &&
            thread.stackTrace.any { it.className == FutureTask::class.java.name }
    }

    /** Keeps the bucket's pool from storing saves, until the returned function runs. */
    private fun holdSaves(): () -> Unit {
        val store = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        unheld = store
        val released = CountDownLatch(1)
        heldSaves.add(released)
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val held = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val isFromQueue = method.name == "save" && (args[0] as Note).isFromWriteQueue
            if (isFromQueue && Looper.myLooper() != Looper.getMainLooper()) released.await()
            try {
                method.invoke(store, *args.orEmpty()).also {
                    val isChange = method.name == "save" && !isFromQueue && Looper.myLooper() != Looper.getMainLooper()
                    val goOn = changeThreadGoesOn
                    if (isChange && goOn != null && writesBeforeHold.decrementAndGet() == 0) goOn.await()
                }
            } catch (exception: InvocationTargetException) {
                throw exception.targetException
            }
        }
        ReflectionHelpers.setField(app.notes, "mStorage", held)
        return { released.countDown() }
    }

    private fun assertEverywhere(content: String) {
        assertEquals("in the app", content, app.storedContent())
        assertEquals("on the server", content, app.serverContent())
        assertEquals("in other notes", emptyList<String>(), app.otherNotes())
    }

    /** Once the server has [words], no later version of the note lacks them. */
    private fun assertNeverUndone(words: String) {
        val versions = app.server.await {
            val all = app.server.account("me").versions
            all.keys.filter { it.first == "note" && it.second == SyncedEditor.KEY }
                .sortedBy { it.third }
                .map { all.getValue(it).getString("content") }
        }
        val since = versions.dropWhile { words !in it }
        assertEquals("versions without \"$words\"", emptyList<String>(), since.filter { words !in it })
    }

    companion object {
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

        const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."
        const val MERGED = "Big title\n\nFirst paragraph.\n\nLast paragraph. Mine."
        val editTitle: (String) -> String = { it.replace("Title", "Big title") }
        val editFirst: (String) -> String = { it.replace("First", "Opening") }
        val REWRITE = "Title\n" + "Something else altogether. ".repeat(40)
    }
}
