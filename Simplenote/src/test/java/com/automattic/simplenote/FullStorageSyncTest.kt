package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.models.retryFailedSaves
import com.automattic.simplenote.models.unsavedKeys
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A full store under Simperium's own client and channels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FullStorageSyncTest {
    private val server = FakeSimperiumServer()
    private var isQueueFull = false

    // The writes that find no room, by name.
    private val failing = CopyOnWriteArraySet<String>()
    // The writes that have found none.
    private val found = CopyOnWriteArraySet<String>()
    private lateinit var app: SyncedApp

    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

    @Before
    fun recordUncaught() = Thread.setDefaultUncaughtExceptionHandler { _, exception -> uncaught.add(exception) }

    @After
    fun stopThreads() {
        Thread.setDefaultUncaughtExceptionHandler(defaultHandler)
        app.kill()
        server.stop()
    }

    @Test
    fun aSaveThatFailsForRoomIsSentOnceThereIsRoom() {
        startWithSyncedNote()

        app.database.fill()
        save(TOO_MUCH_TEXT)
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }
        assertEquals(TOO_MUCH_TEXT, notes().getNewest(KEY).content)
        assertTrue(notes().hasUnstoredChanges())
        assertEquals(emptyList<Change>(), app.allWaitingChanges())
        assertEquals("synced", serverContent())

        app.database.makeRoom()
        notes().retryFailedSaves()

        app.waitUntil("the text reaches the server") { serverContent() == TOO_MUCH_TEXT }
        assertEquals(emptySet<String>(), notes().unsavedKeys.value)
    }

    @Test
    fun aChangeThatCannotBeQueuedForRoomIsSentOnceThereIsRoom() {
        startWithSyncedNote()
        app.awaitSleep("note")
        app.disconnect()
        save("first")
        app.waitUntil("the first save is queued") { app.queuedChanges("note").size == 1 }

        // The second change takes the place of the first in the queue, which deletes its row.
        isQueueFull = true
        save("second")
        app.waitUntil("queueing fails") { KEY in notes().unsavedKeys.value }

        isQueueFull = false
        notes().retryFailedSaves()
        app.waitUntil("the retry is stored") { notes().unsavedKeys.value.isEmpty() }
        app.reconnect()
        app.waitUntil("the text reaches the server") { serverContent() == "second" }
    }

    @Test
    fun aLogoutWhileASaveHasFailedLeavesNothingToTheNextAccount() {
        startWithSyncedNote()
        app.database.fill()
        save(TOO_MUCH_TEXT)
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }

        app.logOut()
        app.database.makeRoom()
        app.logIn(OTHER_ACCOUNT)
        notes().retryFailedSaves()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(1))
        app.assertSyncedWith(OTHER_ACCOUNT)

        assertEquals(emptySet<String>(), notes().unsavedKeys.value)
        assertNull(app.content(notes(), KEY))
    }

    @Test
    fun theConnectionStaysClosedWhileASaveHasFailed() {
        startWithSyncedNote("one\ntwo\n")
        app.database.fill()
        save("one\ntwo\n$TOO_MUCH_TEXT")
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }
        val sockets = server.socketCount

        changeElsewhere("ONE\ntwo\n")
        // As Simplenote and SyncWorker do, and Simperium by itself.
        app.start()
        app.reconnect()
        app.waitFor(Duration.ofSeconds(8))

        assertEquals(sockets, server.socketCount)
        assertEquals("one\ntwo\n", app.content(notes(), KEY))

        app.database.makeRoom()
        notes().retryFailedSaves()

        app.waitUntil("both edits reach the server") { serverContent() == "ONE\ntwo\n$TOO_MUCH_TEXT" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals(1, notes().count())
    }

    @Test
    fun aClashWithAnotherDeviceAfterwardsMakesExactlyOneExtraNote() {
        val synced = "Title\nbuy milk today"
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)
        startWithSyncedNote(synced)
        app.database.fill()
        save("Title\nbuy bread today\n$TOO_MUCH_TEXT")
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }

        changeElsewhere(rewrite)
        app.database.makeRoom()
        notes().retryFailedSaves()

        app.waitUntil("the clash is kept as two notes") { serverContents().size == 2 }
        app.assertSyncedWith(ACCOUNT)
        assertEquals(listOf(rewrite, "Title\nbuy bread today\n$TOO_MUCH_TEXT").sorted(), serverContents().sorted())
    }

    // A download of the whole index can lose an unsent edit of a note that another device changed too, offline edits
    // as well as these: Simperium's two ways of storing what it downloads run side by side. So the other device changes
    // another note here.
    @Test
    fun theTextGoesOutAfterADownloadOfTheWholeIndex() {
        startWithSyncedNote("one\n")
        createAndSync(OTHER_KEY, "other")
        app.database.fill()
        save("one\n$TOO_MUCH_TEXT")
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }

        changeElsewhere("changed elsewhere", OTHER_KEY)
        // The server no longer knows the version that the app is at.
        server.await { server.account(ACCOUNT).changesOf("note").clear() }
        server.requests.clear()
        app.database.makeRoom()
        notes().retryFailedSaves()

        app.waitUntil("the text reaches the server") { serverContent() == "one\n$TOO_MUCH_TEXT" }
        app.waitUntil("the other note arrives") { app.content(notes(), OTHER_KEY) == "changed elsewhere" }
        app.assertSyncedWith(ACCOUNT)
        assertTrue(server.requestsByBucket().getValue("note").any { it.startsWith("i:") })
    }

    @Test
    fun aChangeThatWasNotAnsweredIsSentAgainAndAppliedOnce() {
        startWithSyncedNote("one\n")
        createAndSync(OTHER_KEY, "other")
        server.holdsReplies = true
        save("one\ntwo\n")
        app.waitUntil("the server has the change") { serverContent() == "one\ntwo\n" }

        app.database.fill()
        notes().getNewest(OTHER_KEY).apply { content = TOO_MUCH_TEXT }.save()
        app.waitUntil("the save fails") { OTHER_KEY in notes().unsavedKeys.value }
        server.loseReplies()
        server.holdsReplies = false
        app.database.makeRoom()
        notes().retryFailedSaves()

        app.assertSyncedWith(ACCOUNT)
        assertEquals("one\ntwo\n", serverContent())
        assertEquals("one\ntwo\n", app.content(notes(), KEY))
        assertEquals(1, changesOf(KEY) - 1)
    }

    @Test
    fun aChangeFromTheServerWithNoRoomIsAskedForAgain() {
        startWithSyncedNote("synced")
        val version = notes().ghostVersion()
        app.database.fill()

        val change = changeElsewhere(TOO_MUCH_TEXT)
        server.push(server.account(ACCOUNT), "note", change)
        app.waitFor(Duration.ofSeconds(1))

        assertEquals("synced", app.content(notes(), KEY))
        assertEquals(version, notes().ghostVersion())

        app.database.makeRoom()
        app.waitFor(Duration.ofSeconds(31))

        app.waitUntil("the change arrives") { app.content(notes(), KEY) == TOO_MUCH_TEXT }
        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun theAnswerToAChangeWithNoRoomDoesNotApplyItTwice() {
        startWithSyncedNote("one\n")
        server.holdsReplies = true
        val typed = "one\n$TOO_MUCH_TEXT\n"
        save(typed)
        app.waitUntil("the server has the change") { serverContent() == typed }

        // The synced copy now needs as much room again as the text.
        app.database.fill()
        server.releaseReplies(100)
        app.waitFor(Duration.ofSeconds(1))
        app.database.makeRoom()
        app.waitFor(Duration.ofSeconds(31))
        save("${typed}more")

        app.waitUntil("the text reaches the server") { serverContent() == "${typed}more" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals("${typed}more", app.content(notes(), KEY))
    }

    @Test
    fun aNewNoteCreatedWithNoRoomAtAllReachesTheServerLater() {
        startWithSyncedNote("synced")
        app.database.fillCompletely()

        notes().newObject(OTHER_KEY).apply { content = TOO_MUCH_TEXT }.save()
        app.waitUntil("the save fails") { OTHER_KEY in notes().unsavedKeys.value }
        app.database.makeRoom()
        notes().retryFailedSaves()

        app.waitUntil("it reaches the server") { serverContent(OTHER_KEY) == TOO_MUCH_TEXT }
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun aNewTagAPreferenceAndADeleteWithNoRoomDoNotEndTheApp() {
        startWithSyncedNote("synced")
        app.database.fill()
        save(TOO_MUCH_TEXT)
        app.waitUntil("the save fails") { KEY in notes().unsavedKeys.value }
        app.database.fillCompletely()

        for (name in listOf("tag", "preferences")) {
            val bucket = app.buckets.getValue(name)
            repeat(20) {
                try {
                    bucket.newObject("$name-$it").apply { setProperty("content", TOO_MUCH_TEXT) }.save()
                } catch (_: SQLiteException) {
                    // Without room not even the new entity can be made.
                }
            }
        }
        app.waitFor(Duration.ofSeconds(1))
        notes().getNewest(KEY).delete()
        app.waitFor(Duration.ofSeconds(1))

        assertEquals(emptyList<Throwable>(), uncaught)
        assertTrue(app.droppedWrites > 0)
    }

    @Test
    fun aChangeFromTheServerWhoseRowHasNoRoomLeavesTheSyncedCopyAsItWas() {
        startWithSyncedNote("synced")
        val version = notes().ghostVersion()
        failing.add("row")

        server.push(server.account(ACCOUNT), "note", changeElsewhere("changed elsewhere"))
        app.waitFor(Duration.ofSeconds(1))

        assertEquals("synced", app.content(notes(), KEY))
        assertEquals(version, notes().ghostVersion())

        failing.clear()
        app.waitFor(Duration.ofSeconds(31))
        app.waitUntil("the change arrives") { app.content(notes(), KEY) == "changed elsewhere" }
        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun aNewNoteWhoseSyncedCopyHadNoRoomReachesTheServerLater() {
        startWithSyncedNote("synced")
        failing.addAll(listOf("ghost", "row"))

        notes().newObject(OTHER_KEY).apply { content = "new" }.save()
        app.waitUntil("the save fails") { OTHER_KEY in notes().unsavedKeys.value }
        failing.clear()
        notes().retryFailedSaves()

        app.waitUntil("it reaches the server") { serverContent(OTHER_KEY) == "new" }
    }

    @Test
    fun anAnswerThatCannotBeTakenOffTheQueueForRoomDoesNotEndTheApp() {
        startWithSyncedNote("synced")
        failing.add("answer")

        save("typed")
        app.waitUntil("the text reaches the server") { serverContent() == "typed" }
        app.waitFor(Duration.ofSeconds(1))
        save("typed more")
        app.waitUntil("the next text reaches the server") { serverContent() == "typed more" }

        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun aDeleteForGoodWithNoRoomDoesNotEndTheAppAndIsSaidSo() {
        startWithSyncedNote("synced")
        failing.add("delete")

        notes().getNewest(KEY).delete()

        assertEquals(emptyList<Throwable>(), uncaught)
        // Simperium queues the deletion before it deletes the row, so the server deletes the note and the row is left.
        app.waitUntil("the deletion reaches the server") { serverContent() == null }
        assertTrue(rowExists(KEY))
        // The note is gone from the server, so nothing says that the change wasn't saved.
        assertEquals(0, app.droppedWrites)
    }

    @Test
    fun aChangeToANoteDeletedForGoodDoesNotEndTheAppWithoutRoom() {
        deleteOfflineAndChangeElsewhereWithoutRoom("synced copy", "row")

        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun aChangeToANoteDeletedForGoodIsNotStoredWhileItsSyncedCopyFindsNoRoom() {
        deleteOfflineAndChangeElsewhereWithoutRoom("synced copy")

        assertFalse(rowExists(KEY))
    }

    // Once saved, Simperium keeps the save's own copy of the note, and applies the change to that.
    private fun deleteOfflineAndChangeElsewhereWithoutRoom(vararg writes: String) {
        startWithSyncedNote("synced")
        save("edited")
        app.assertSyncedWith(ACCOUNT)
        app.disconnect()
        notes().getNewest(KEY).delete()
        app.waitUntil("the row is deleted") { !rowExists(KEY) && !app.isWriting() }
        changeElsewhere("changed elsewhere")
        failing.addAll(writes)

        app.reconnect()
        app.waitUntil("the change arrives") { "synced copy" in found }
        app.awaitSleep("note")
        app.waitFor(Duration.ofSeconds(1))
    }

    @Test
    fun aNoteRestoredAfterADeleteThatFoundNoRoomKeepsWhatIsTyped() {
        deleteOfflineWithNoRoomThenRestoreAndType()
        passTwoRetries()

        app.reconnect()

        assertRestoredAndTyped()
    }

    @Test
    fun aNoteRestoredAfterADeleteThatFoundNoRoomKeepsWhatIsTypedOverARestart() {
        deleteOfflineWithNoRoomThenRestoreAndType()
        passTwoRetries()

        restart()

        assertRestoredAndTyped()
    }

    private fun deleteOfflineWithNoRoomThenRestoreAndType() {
        startWithTrashedNote()
        app.disconnect()
        failing.add("delete")
        deleteForGood()
        app.waitUntil("the delete finds no room") { "delete" in found && !app.isWriting() }

        notes().getNewest(KEY).apply {
            isDeleted = false
            content = "typed since"
        }.save()
        app.waitUntil("the edit is stored") { storedText() == "typed since" && !app.isWriting() }
    }

    // Past the times at which a failed write is tried again, with room for it.
    private fun passTwoRetries() {
        failing.clear()
        repeat(2) { app.waitFor(Duration.ofSeconds(16)) }
    }

    private fun assertRestoredAndTyped() {
        app.waitUntil("the server has the text") { serverContent() == "typed since" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals("typed since", storedText())
    }

    @Test
    fun aSecondDeleteGoesThroughAfterTheFirstFoundNoRoom() {
        deleteWithNoRoomAndHearBack()
        assertTrue(rowExists(KEY))

        failing.clear()
        deleteForGood()

        app.waitUntil("the row is deleted") { !rowExists(KEY) && !app.isWriting() }
        app.assertSyncedWith(ACCOUNT)
        assertNull(serverContent())
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun aSaveAfterADeleteThatFoundNoRoomIsStored() {
        startWithTrashedNote()
        val held = notes().getNewest(KEY)
        deleteWithNoRoomAndHearBack(isStarted = true)
        failing.clear()

        held.apply { content = "typed since" }.save()

        app.waitUntil("the edit is stored") { storedText() == "typed since" && !app.isWriting() }

        deleteForGood()

        app.waitUntil("the row is deleted") { !rowExists(KEY) }
    }

    private fun deleteWithNoRoomAndHearBack(isStarted: Boolean = false) {
        if (!isStarted) startWithTrashedNote()
        failing.add("delete")
        deleteForGood()
        app.waitUntil("the server answers the deletion") {
            serverContent() == null && app.allWaitingChanges().isEmpty() && !app.isWriting()
        }
        app.awaitSleep("note")
    }

    @Test
    fun whatIsTypedInANoteThatComesBackAfterADeletionStaysOverRestarts() {
        deleteOfflineAndChangeElsewhere()

        restart()
        // The note comes back, and then its deletion is sent.
        app.waitUntil("the note is back and the deletion is confirmed") {
            storedText() == "changed elsewhere" && serverContent() == null && app.allWaitingChanges().isEmpty() &&
                !app.isWriting()
        }

        assertTypedTextStaysOverARestart()
    }

    @Ignore("An edit made before the server confirms the deletion is not sent yet")
    @Test
    fun whatIsTypedBeforeTheDeletionIsConfirmedStaysOverRestarts() {
        deleteOfflineAndChangeElsewhere()
        server.holdsAnswers = true
        restart()
        app.waitUntil("the note is back and the server has the deletion") {
            storedText() == "changed elsewhere" && serverContent() == null && !app.isWriting()
        }

        save("typed since")
        app.waitUntil("the edit is stored") { storedText() == "typed since" && !app.isWriting() }
        server.await {
            server.holdsAnswers = false
            server.sendHeldAnswers()
        }

        app.waitUntil("the server has the text") {
            serverContent() == "typed since" && app.allWaitingChanges().isEmpty() && !app.isWriting()
        }
        restart()
        app.waitFor(Duration.ofSeconds(8))

        assertEquals("typed since", storedText())
    }

    private fun deleteOfflineAndChangeElsewhere() {
        startWithSyncedNote("synced")
        app.disconnect()
        notes().getNewest(KEY).delete()
        app.waitUntil("the row is deleted") { !rowExists(KEY) && !app.isWriting() }
        changeElsewhere("changed elsewhere")
    }

    private fun assertTypedTextStaysOverARestart() {
        save("typed since")
        app.waitUntil("the server has the text") {
            serverContent() == "typed since" && app.allWaitingChanges().isEmpty() && !app.isWriting()
        }
        restart()
        app.waitFor(Duration.ofSeconds(8))

        assertEquals("typed since", storedText())
    }

    @Test
    fun aLateSaveDoesNotBringBackANoteWhoseIndexesAloneCouldNotBeDeleted() {
        startWithTrashedNote()
        val held = notes().getNewest(KEY)
        failing.add("unindex")
        deleteForGood()
        app.waitUntil("the server answers the deletion") {
            serverContent() == null && app.allWaitingChanges().isEmpty() && !app.isWriting()
        }
        failing.clear()

        held.apply { content = "typed late" }.save()
        app.waitFor(Duration.ofSeconds(8))

        assertFalse(rowExists(KEY))
        assertNull(serverContent())
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun aSaveAfterTheFirstOfTwoDeletesFoundNoRoomDoesNotBringTheNoteBack() {
        startWithTrashedNote()
        val held = notes().getNewest(KEY)
        val delete = CountDownLatch(1)
        holdDelete = delete
        held.delete()
        held.delete()

        delete.countDown()
        app.waitUntil("the second delete is done") { !rowExists(KEY) && !app.isWriting() }
        held.apply { content = "typed since" }.save()
        app.waitFor(Duration.ofSeconds(8))

        assertFalse(rowExists(KEY))
        assertNull(serverContent())
    }

    private fun startWithTrashedNote() {
        startWithSyncedNote("synced")
        notes().getNewest(KEY).apply { isDeleted = true }.save()
        app.assertSyncedWith(ACCOUNT)
        app.waitUntil("the trashed note is stored") { !app.isWriting() }
    }

    // As "Delete" in the trash does.
    private fun deleteForGood() = runBlocking {
        SimperiumNotesRepository(notes(), SearchQueryBuilder(), Dispatchers.Unconfined).permanentlyDelete(KEY)
    }

    private fun restart() {
        app.kill()
        app = syncedApp()
        app.start()
    }

    private fun storedText(): String? = app.database
        .rawQuery("SELECT data FROM objects WHERE bucket = ? AND key = ?", arrayOf(notes().name, KEY))
        .use { if (it.moveToFirst()) JSONObject(it.getString(0)).getString("content") else null }

    @Test
    fun aClashThatArrivesWithNoRoomMakesOneExtraNote() =
        clashWithNoRoom("Title\nbuy rye bread today") { copy ->
            notes().getNewest(copy).apply { content = "Title\nbuy rye bread today" }.save()
        }

    @Test
    fun aClashCopyDeletedForGoodIsMadeAgainOnce() =
        clashWithNoRoom("Title\nbuy bread today") { copy -> notes().getNewest(copy).delete() }

    @Test
    fun aClashCopyDeletedWhileItsFirstSaveRunsStaysDeleted() {
        val save = CountDownLatch(1)
        holdCopySave = save

        clashWithNoRoom("Title\nbuy bread today") { copy ->
            notes().getNewest(copy).delete()
            save.countDown()
            app.waitUntil("the deleted note has no row") { notes().count() == 1 }
        }
    }

    // [touchCopy] does something with the extra note before there is room for the server's text.
    private fun clashWithNoRoom(kept: String, touchCopy: (String) -> Unit) {
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)
        startWithSyncedNote("Title\nbuy milk today")
        app.awaitSleep("note")
        app.disconnect()
        save("Title\nbuy bread today")
        app.waitUntil("the save is queued") { app.queuedChanges("note").size == 1 }
        changeElsewhere(rewrite)
        failing.addAll(listOf("synced copy", "their row"))

        app.reconnect()
        app.waitUntil("the clash has its note") { notes().count() == 2 }
        val copy = notes().allObjects().use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.simperiumKey else null }.single { it != KEY }
        }
        touchCopy(copy)
        // It is asked for again after each half minute without room.
        repeat(2) {
            app.waitFor(Duration.ofSeconds(31))
            app.waitFor(Duration.ofSeconds(8))
        }

        assertEquals(2, notes().count())
        failing.clear()
        app.waitFor(Duration.ofSeconds(31))
        app.waitUntil("the clash is kept as two notes") { serverContents().size == 2 }
        app.assertSyncedWith(ACCOUNT)
        assertEquals(listOf(rewrite, kept).sorted(), serverContents().sorted())
    }

    @Test
    fun ourOwnChangeIsNotMergedInAgainAfterItsSyncedCopyFoundNoRoom() {
        answerWithNoRoomForTheSyncedCopy("one\n", "one\nmil", "one\nmilk")

        assertOneNoteEverywhere("one\nmilk")
    }

    @Test
    fun textTakenBackStaysSoAfterTheSyncedCopyOfTheAnswerFoundNoRoom() {
        answerWithNoRoomForTheSyncedCopy("one", "one\nmilk", "one")

        assertOneNoteEverywhere("one")
    }

    @Test
    fun aNewNoteKeepsWhatWasTypedWhenItsFirstAnswerFindsNoRoom() {
        startWithSyncedNote("synced")
        server.holdsAnswers = true
        notes().newObject(OTHER_KEY).apply { content = "mil" }.save()
        app.waitUntil("the server has the note") { serverContent(OTHER_KEY) == "mil" }
        notes().getNewest(OTHER_KEY).apply { content = "milk\neggs" }.save()
        app.waitUntil("the next change is queued") { app.queuedChanges("note").size == 1 }

        releaseAnswersWithNoRoom()

        app.waitUntil("the text reaches the server") { serverContent(OTHER_KEY) == "milk\neggs" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals("milk\neggs", app.content(notes(), OTHER_KEY))
    }

    @Test
    fun whatIsRememberedOfAnAnswerGoesWithItsNote() {
        startWithSyncedNote("A")
        save("A2")
        app.assertSyncedWith(ACCOUNT)
        failing.add("synced copy")
        push(OTHER_KEY, "elsewhere")
        app.waitFor(Duration.ofSeconds(1))
        // Deleted for good on another device, and made again there.
        server.await {
            val account = server.account(ACCOUNT)
            server.change(account, "note", KEY, null)
            server.change(account, "note", KEY, JSONObject().put("content", "B1").put("deleted", false))
            server.change(account, "note", KEY, JSONObject().put("content", "B2").put("deleted", false))
        }
        failing.clear()
        app.waitFor(Duration.ofSeconds(31))
        app.waitFor(Duration.ofSeconds(8))

        app.waitUntil("the other note arrives") { app.content(notes(), OTHER_KEY) == "elsewhere" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals("B2", app.content(notes(), KEY))
    }

    @Test
    fun ourOwnChangeOnTopOfAnotherDevicesIsNotMergedInAgain() {
        startWithSyncedNote("Title\n\nList")
        server.transformsOldChanges = true
        server.holdsChanges = true
        server.holdsAnswers = true
        save("Title\n\nList mil")
        app.waitUntil("the save is sent") { server.requests.any { ":c:" in it } }
        // It reaches the app before the answer to its own change does, as the server sends them in order.
        val change = server.await {
            val data = JSONObject().put("content", "Other title\n\nList").put("deleted", false)
            server.change(server.account(ACCOUNT), "note", KEY, data)
        }
        server.push(server.account(ACCOUNT), "note", change)
        app.waitUntil("the app has it") { app.content(notes(), KEY)?.startsWith("Other") == true }
        server.sendHeldChanges()
        app.waitUntil("the server has both") { serverContent() == "Other title\n\nList mil" }
        save("Other title\n\nList milk")
        app.waitUntil("the next change is queued") { app.queuedChanges("note").size == 1 }

        releaseAnswersWithNoRoom()

        assertOneNoteEverywhere("Other title\n\nList milk")
    }

    @Test
    fun aClashCopyIsNotStoredWithoutItsSyncedCopy() {
        startWithSyncedNote("Title\nbuy milk today")
        app.awaitSleep("note")
        app.disconnect()
        save("Title\nbuy bread today")
        app.waitUntil("the save is queued") { app.queuedChanges("note").size == 1 }
        changeElsewhere("Title\n" + "Something else altogether. ".repeat(40))
        failing.add("ghost")

        app.reconnect()
        app.waitUntil("the copy is kept") { notes().unsavedKeys.value.isNotEmpty() }
        app.waitFor(Duration.ofSeconds(1))

        val rows = app.database.rawQuery("SELECT key FROM objects WHERE bucket = 'note'", null).use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        assertEquals(listOf(KEY), rows)
        failing.clear()
        app.waitFor(Duration.ofSeconds(31))
        app.waitUntil("the clash is kept as two notes") { serverContents().size == 2 }
        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun aNewNoteWhoseFirstSaveFailedAfterItsRowWasWrittenIsStillSent() {
        startWithSyncedNote("synced")
        failing.add("ghost")
        val note = notes().newObject(OTHER_KEY)
        failing.clear()
        failing.add("index")

        note.apply { content = "new" }.save()
        app.waitUntil("the save fails") { OTHER_KEY in notes().unsavedKeys.value }
        failing.clear()
        notes().retryFailedSaves()

        app.waitUntil("it reaches the server") { serverContent(OTHER_KEY) == "new" }
        app.assertSyncedWith(ACCOUNT)
        notes().getNewest(OTHER_KEY).apply { content = "new and more" }.save()
        app.waitUntil("so does the next edit") { serverContent(OTHER_KEY) == "new and more" }
    }

    @Test
    fun nothingIsSentAgainstASyncedCopyThatLagsBehindTheServer() {
        startWithSyncedNote("one\n")
        server.transformsOldChanges = true
        server.holdsReplies = true
        save("one\ntwo\n")
        app.waitUntil("the server has the change") { serverContent() == "one\ntwo\n" }
        save("one\ntwo\nthree\n")
        app.waitUntil("the next change is queued") { app.queuedChanges("note").size == 1 }
        // There is no room for the synced copy that the answer brings.
        failing.add("synced copy")
        server.holdsMissedChanges = true
        server.releaseReplies(100)
        app.waitFor(Duration.ofSeconds(1))
        failing.clear()

        app.waitFor(Duration.ofSeconds(31))
        // Simperium sends an unanswered change every five seconds.
        app.waitFor(Duration.ofSeconds(8))
        app.waitFor(Duration.ofSeconds(8))
        server.await {
            server.holdsMissedChanges = false
            server.sendHeldAnswers()
        }
        app.waitUntil("the text reaches the server") { serverContent() == "one\ntwo\nthree\n" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals("one\ntwo\nthree\n", serverContent())
        assertEquals("one\ntwo\nthree\n", app.content(notes(), KEY))
    }

    @Test
    fun aTagThatCannotBeCreatedForRoomLeavesTheRenamedOneAsItWas() {
        startWithSyncedNote("synced")
        val old = tags().newObject("old").apply { name = "old" }
        old.save()
        app.waitUntil("the server has the tag") { server.await { "old" in server.account(ACCOUNT).entitiesOf("tag") } }
        failing.add("ghost")

        assertThrows(SQLiteException::class.java) {
            runBlocking { old.renameTo("old", "new", 0, notes()) }
        }
        assertThrows(SQLiteException::class.java) { app.buckets.getValue("preferences").newObject("any") }
        app.waitFor(Duration.ofSeconds(1))

        assertEquals("old", tags().getObject("old").name)
        assertEquals(setOf("old"), server.await { server.account(ACCOUNT).entitiesOf("tag").keys.toSet() })
    }

    @Test
    fun aRenameKeepsTheOldTagWhenTheNewOnesRowFindsNoRoom() {
        startWithSyncedNote("synced")
        val old = tags().newObject("old").apply { name = "old" }
        old.save()
        app.waitUntil("the server has the tag") { server.await { "old" in server.account(ACCOUNT).entitiesOf("tag") } }
        failing.add("row")

        assertThrows(SQLiteException::class.java) {
            runBlocking { old.renameTo("old", "new", 0, notes()) }
        }
        app.waitFor(Duration.ofSeconds(1))

        assertEquals("old", tags().getObject("old").name)
        assertEquals(setOf("old"), server.await { server.account(ACCOUNT).entitiesOf("tag").keys.toSet() })
    }

    @Test
    fun aReindexThatRunsOutOfRoomLeavesNoTransactionBehind() {
        startWithSyncedNote("synced")
        assertAnotherThreadCan("add the trigger") {
            app.execSql("CREATE TRIGGER no_room BEFORE DELETE ON indexes BEGIN SELECT RAISE(FAIL, 'full'); END")
        }

        @Suppress("UNCHECKED_CAST")
        val store = ReflectionHelpers.getField<BucketStore<Note>>(notes(), "mStorage")
        assertAnotherThreadCan("reindex") { store.prepare(notes()) }
        app.waitFor(Duration.ofSeconds(2))

        assertAnotherThreadCan("read") { app.database.rawQuery("SELECT 1 FROM objects", null).use { it.moveToFirst() } }
    }

    @Test
    fun aRowWhoseIndexesFindRoomOnTheSecondTryLeavesNoTransactionBehind() {
        startWithSyncedNote("synced")
        assertAnotherThreadCan("add the trigger") {
            app.execSql("CREATE TRIGGER no_room BEFORE DELETE ON indexes BEGIN SELECT RAISE(FAIL, 'full'); END")
        }
        val secondTry = CountDownLatch(1)
        indexesWithoutRoomOnce = secondTry

        server.push(server.account(ACCOUNT), "note", changeElsewhere("changed elsewhere"))

        assertTrue(secondTry.await(10, TimeUnit.SECONDS))
        assertAnotherThreadCan("read") { app.database.rawQuery("SELECT 1 FROM objects", null).use { it.moveToFirst() } }
        app.waitUntil("the change is applied") { !app.isWriting() }
        assertEquals("changed elsewhere", storedText())
        app.database.rawQuery("SELECT 1 FROM unwritten_rows", null).use { assertEquals(0, it.count) }
    }

    @Test
    fun aWriteThatFailsForAnotherReasonLeavesNoTransactionBehind() =
        assertNoTransactionAfterAFailedWrite { store, note -> store.save(note, KEY, "{}", emptyList()) }

    @Test
    fun aQueuedSaveThatFailsForAnotherReasonLeavesNoTransactionBehind() =
        assertNoTransactionAfterAFailedWrite { _, note -> storingAtOnce { note.save() } }

    @Test
    fun aFailedWriteInsideATransactionLeavesThatOneOpen() {
        val (store, note) = startWithAnIndexedNoteThatCantBeWritten()
        app.database.beginTransaction()

        assertThrows(SQLiteConstraintException::class.java) { store.save(note, KEY, "{}", emptyList()) }

        val isStillOpen = app.database.inTransaction()
        while (app.database.inTransaction()) app.database.endTransaction()
        assertTrue(isStillOpen)
    }

    private fun startWithAnIndexedNoteThatCantBeWritten(): Pair<BucketStore<Note>, Note> {
        startWithSyncedNote("synced")
        val note = notes().getNewest(KEY)
        app.execSql("CREATE TRIGGER broken BEFORE DELETE ON indexes BEGIN SELECT RAISE(FAIL, 'broken'); END")

        @Suppress("UNCHECKED_CAST")
        val store = ReflectionHelpers.getField<BucketStore<Note>>(notes(), "mStorage")
        return store to note
    }

    private fun assertNoTransactionAfterAFailedWrite(write: (BucketStore<Note>, Note) -> Unit) {
        val (store, note) = startWithAnIndexedNoteThatCantBeWritten()

        assertThrows(SQLiteConstraintException::class.java) { write(store, note) }

        val isOpen = app.database.inTransaction()
        while (app.database.inTransaction()) app.database.endTransaction()
        assertFalse(isOpen)
    }

    // On a thread of its own, so that a connection that is never given back fails the test and doesn't block the run.
    private fun assertAnotherThreadCan(what: String, action: () -> Unit) {
        val thread = thread(isDaemon = true) { action() }
        thread.join(5_000)
        assertFalse("Another thread can't $what", thread.isAlive)
    }

    @Test
    fun aSocketRefusedWhileSyncIsPausedIsAnsweredLater() {
        val backgroundWrites = BackgroundWrites()
        var answers = 0
        val listener = object : ConnectionListener {
            override fun onConnect(connection: Connection) {}
            override fun onError(exception: Exception?) {}
            override fun onDisconnect(exception: Exception?) {
                answers++
            }
            override fun onMessage(message: String) {}
        }
        app = syncedApp()
        backgroundWrites.pauseSync(true)

        // Simperium asks again three seconds after each answer, also once the app is in the background.
        backgroundWrites.guardSockets(server).connect(listener)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(0, answers)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        assertEquals(1, answers)
    }

    @Test
    fun whatHasAlreadyArrivedWhenSyncPausesIsNotApplied() {
        val backgroundWrites = BackgroundWrites()
        val received = mutableListOf<String>()
        var socket: ConnectionListener? = null
        backgroundWrites.guardSockets { socket = it }.connect(object : ConnectionListener {
            override fun onConnect(connection: Connection) {}
            override fun onError(exception: Exception?) {}
            override fun onDisconnect(exception: Exception?) {}
            override fun onMessage(message: String) {
                received.add(message)
            }
        })
        app = syncedApp()

        backgroundWrites.pauseSync(true)
        socket!!.onMessage("h:1")

        assertEquals(emptyList<String>(), received)
    }

    private fun startWithSyncedNote(content: String = "synced") {
        server.await {
            server.change(server.account(ACCOUNT), "note", KEY, JSONObject().put("content", content))
        }
        app = syncedApp()
        app.logIn(ACCOUNT)
        app.assertSyncedWith(ACCOUNT)
        // The download stores the note twice, and the second one can still be on its way. It would undo an edit.
        app.waitUntil("the download is stored") { !app.isWriting() }
    }

    private fun createAndSync(key: String, content: String) {
        notes().newObject(key).apply { this.content = content }.save()
        app.waitUntil("$key reaches the server") { serverContent(key) == content }
        app.assertSyncedWith(ACCOUNT)
    }

    // Another device's new note, which arrives at once.
    private fun push(key: String, content: String) {
        val change = server.await {
            val data = JSONObject().put("content", content).put("deleted", false)
            server.change(server.account(ACCOUNT), "note", key, data)
        }
        server.push(server.account(ACCOUNT), "note", change)
    }

    private fun changeElsewhere(content: String, key: String = KEY) = server.await {
        val account = server.account(ACCOUNT)
        val data = JSONObject(account.entitiesOf("note").getValue(key).data.toString()).put("content", content)
        server.change(account, "note", key, data)
    }

    private fun changesOf(key: String) = server.await {
        server.account(ACCOUNT).changesOf("note").count { it.getString("id") == key }
    }

    private fun serverContents() = server.await {
        server.account(ACCOUNT).entitiesOf("note").values.map { it.data.getString("content") }
    }

    private fun rowExists(key: String) = app.database
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf(notes().name, key))
        .use { it.moveToFirst() }

    private fun Bucket<Note>.ghostVersion() = app.database
        .rawQuery("SELECT version FROM ghosts WHERE bucketName = ? AND simperiumKey = ?", arrayOf(name, KEY))
        .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun SyncedApp.waitFor(duration: Duration) {
        shadowOf(Looper.getMainLooper()).idleFor(duration)
        Thread.sleep(duration.toMillis().coerceAtMost(8_000))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun syncedApp() = SyncedApp(
        ApplicationProvider.getApplicationContext<Application>(),
        server,
        queueFault = ::faultyQueue,
        storeFault = { faultyStore(it) },
        ghostFault = ::faultyGhosts,
    )

    private fun failIf(write: String) {
        if (write in failing) {
            found.add(write)
            throw SQLiteFullException("database or disk is full")
        }
    }

    private fun faultyQueue(queue: Channel.Serializer) = object : Channel.Serializer by queue {
        override fun onDequeueChange(change: Change) {
            if (isQueueFull) throw SQLiteFullException("database or disk is full")
            queue.onDequeueChange(change)
        }

        override fun onAcknowledgeChange(change: Change) {
            failIf("answer")
            queue.onAcknowledgeChange(change)
        }
    }

    private fun <T : Syncable> faultyStore(store: BucketStore<T>) = object : BucketStore<T> by store {
        override fun save(note: T, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
            failIf("row")
            indexesWithoutRoomOnce?.let { latch ->
                return saveWithoutRoomInTheIndexesOnce(latch) { store.save(note, key, json, indexes) }
            }
            if (note is Note && note.simperiumKey == KEY && "altogether" in note.content) failIf("their row")
            store.save(note, key, json, indexes)
            holdCopySave?.takeIf { note is Note && key != KEY }?.let { latch ->
                holdCopySave = null
                latch.await(10, TimeUnit.SECONDS)
            }
            // As when the row fits and its indexes don't.
            failIf("index")
        }

        override fun delete(note: T) {
            // The first delete waits for this, and then finds no room.
            holdDelete?.let { latch ->
                holdDelete = null
                latch.await(10, TimeUnit.SECONDS)
                throw SQLiteFullException("database or disk is full")
            }
            failIf("delete")
            store.delete(note)
            // As when the row is deleted and its indexes can't be.
            failIf("unindex")
        }
    }

    // The next row save finds no room as it deletes the old indexes, and the one after it does. That one counts down.
    @Volatile
    private var indexesWithoutRoomOnce: CountDownLatch? = null

    @Volatile
    private var hasFoundNoRoomInTheIndexes = false

    private fun saveWithoutRoomInTheIndexesOnce(secondTry: CountDownLatch, save: () -> Unit) {
        if (!hasFoundNoRoomInTheIndexes) {
            hasFoundNoRoomInTheIndexes = true
            try {
                save()
            } catch (_: SQLiteConstraintException) {
                // Simperium's indexing has left the transaction it began open.
                throw SQLiteFullException("database or disk is full")
            }
        } else {
            app.execSql("DROP TRIGGER no_room")
            save()
            indexesWithoutRoomOnce = null
            secondTry.countDown()
        }
    }

    // The first save of a note other than [KEY] waits for this once its row is written.
    @Volatile
    private var holdCopySave: CountDownLatch? = null
    private var holdDelete: CountDownLatch? = null

    private fun faultyGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost?) {
            failIf("ghost")
            if ((ghost?.version ?: 0) > 0) failIf("synced copy")
            ghosts.saveGhost(bucket, ghost)
        }
    }

    // [first] is sent, and [then] stored, when the answer arrives.
    private fun answerWithNoRoomForTheSyncedCopy(synced: String, first: String, then: String) {
        startWithSyncedNote(synced)
        server.holdsAnswers = true
        save(first)
        app.waitUntil("the server has the change") { serverContent() == first }
        save(then)
        app.waitUntil("the next change is queued") { app.queuedChanges("note").size == 1 }
        releaseAnswersWithNoRoom()
    }

    private fun releaseAnswersWithNoRoom() {
        failing.add("synced copy")
        server.await {
            server.holdsAnswers = false
            server.sendHeldAnswers()
        }
        app.waitFor(Duration.ofSeconds(1))
        failing.clear()
        app.waitFor(Duration.ofSeconds(31))
        app.waitFor(Duration.ofSeconds(8))
    }

    private fun assertOneNoteEverywhere(content: String) {
        app.waitUntil("the text reaches the server") { serverContent() == content }
        app.waitFor(Duration.ofSeconds(8))
        app.assertSyncedWith(ACCOUNT)
        assertEquals(listOf(content), serverContents())
        assertEquals(content, app.content(notes(), KEY))
    }

    @Suppress("UNCHECKED_CAST")
    private fun tags() = app.buckets.getValue("tag") as Bucket<Tag>

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun save(content: String) {
        notes().getNewest(KEY).apply { this.content = content }.save()
    }

    private fun serverContent(key: String = KEY): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[key]?.data?.getString("content")
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val OTHER_ACCOUNT = "other"
        private const val KEY = "typed"
        private const val OTHER_KEY = "other"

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
