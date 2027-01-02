package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The app downloads every note again once the server no longer knows what it has missed. Text that the server doesn't
 * have then ends up in a note of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FullDownloadUnsentTextTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private val apps = ArrayList<SyncedApp>()
    private val releases = ArrayList<CountDownLatch>()

    /** Runs before each write of a note's row, on the thread that writes it. */
    @Volatile
    private var beforeRowWrite: (Note) -> Unit = {}

    /** Runs as the text of [KEY] is merged, on the thread that does. */
    @Volatile
    private var onMerge: () -> Unit = {}

    /** Runs before a change of a note is stored as queued. */
    @Volatile
    private var queueHook: () -> Unit = {}

    @After
    fun close() {
        releases.forEach { it.countDown() }
        apps.forEach { it.kill() }
        server.stop()
    }

    @Test
    fun everyEditOfManyNotesEndsUpInANote() = assertEveryEditKept(transformsOldChanges = false)

    @Test
    fun everyEditOfManyNotesEndsUpInANoteWhenOldChangesAreTransformed() =
        assertEveryEditKept(transformsOldChanges = true)

    private fun assertEveryEditKept(transformsOldChanges: Boolean) {
        val keys = List(30) { "note-$it" }
        val app = deviceWith(*keys.toTypedArray())
        app.disconnect()
        keys.forEach { app.editOffline("line one\ntyped $it.", it) }
        keys.forEach { editElsewhere("changed elsewhere\nline one", it) }
        server.transformsOldChanges = transformsOldChanges

        app.downloadAgain()

        val others = app.onDevice().filterKeys { it !in keys }.values
        for (key in keys) {
            val copies = others.count { "typed $key." in it }
            assertTrue("$key has ${app.text(key)}", "changed elsewhere" in app.text(key))
            assertTrue("$copies copies of the edit of $key", copies <= 1)
            assertTrue("no note has the edit of $key", copies == 1 || "typed $key." in app.text(key))
        }
    }

    @Test
    fun theEditIsMergedOnceWhenSimperiumsMergeReadsBeforeTheDownloadStores() {
        val app = deviceWithEditChangedElsewhere()
        app.mergeBeforeTheDownloadedCopy()

        app.downloadAgain()

        assertEquals("changed elsewhere\nline one\ntyped", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun theEditIsMergedOnceWhenSimperiumsMergeReadsAfterTheDownloadStores() {
        val app = deviceWithEditChangedElsewhere()
        app.mergeAfterTheDownloadedCopy()

        app.downloadAgain()

        assertEquals("changed elsewhere\nline one\ntyped", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun theTextIsKeptWhenTheProcessDiesBetweenTheMergeAndTheDownloadedCopy() {
        val app = deviceWithEditChangedElsewhere()
        val merged = app.holdTheDownloadedCopy()
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(merged.await(10, TimeUnit.SECONDS))
        app.kill()
        editElsewhere("changed once more\nline one")

        val restarted = newApp()
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertKept(TYPED)
        assertTrue(restarted.copies().toString(), restarted.copies().size <= 1)
    }

    @Test
    fun theTextIsKeptWhenTheLastPagesOfTheIndexBringNothingNew() {
        server.indexPageSize = 5
        val keys = arrayOf(KEY) + List(12) { "other-$it" }
        val app = deviceWith(*keys)
        app.disconnect()
        app.editOffline("line one\ntyped")
        editElsewhere("changed elsewhere\nline one")

        app.downloadAgain()

        app.assertKept("changed elsewhere\nline one\ntyped")
    }

    // As when the server gets no further with the changes of a note, and then needs all notes downloaded again.
    @Test
    fun theTextIsKeptThroughASecondDownloadBeforeItIsSent() {
        val app = deviceWithEditChangedElsewhere()
        server.holdsChanges = true
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the first download is done") { app.notes.changeVersion != TOO_OLD && !app.isWriting() }
        app.waitUntil("its change is sent") { app.sentChanges("note").isNotEmpty() }
        app.disconnect()
        server.loseHeldChanges()
        editElsewhere("changed again\nline one")

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the second download is done") { "changed again" in app.text(KEY) && !app.isWriting() }

        app.waitUntil("the text is in a note") { app.onDevice().values.any { "typed" in it } }
    }

    @Test
    fun aChangeThatTheServerHadIsNotSentAgainAsANewOne() {
        val app = deviceWithAChangeWhoseAnswerIsLost()

        app.downloadAndResend()

        assertEquals("line one\ntyped", server.await { serverData(KEY).getString("content") })
        app.awaitAgreement()
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun aChangeThatTheServerHadAndThatWasChangedElsewhereIsNotAddedTwice() {
        val app = deviceWithAChangeWhoseAnswerIsLost()
        editElsewhere("line one\ntyped, then changed elsewhere")

        app.downloadAndResend()

        val onServer = server.await { serverData(KEY).getString("content") }
        assertEquals("line one\ntyped, then changed elsewhere", onServer)
        app.awaitAgreement()
    }

    @Test
    fun theOtherTextStaysWhenTheProcessDiesBeforeTheRowIsWritten() {
        val app = deviceWithEditChangedElsewhere()
        val never = CountDownLatch(1)
        val reached = CountDownLatch(1)
        beforeRowWrite = {
            if (writer() != null) {
                reached.countDown()
                never.await()
            }
        }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(reached.await(10, TimeUnit.SECONDS))
        app.kill()
        beforeRowWrite = {}

        val restarted = newApp()
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertKept("typed")
        restarted.assertKept("changed elsewhere")
    }

    // Simperium stores a downloaded note twice, and a save can come between the second store's read and its write.
    @Test
    fun aSaveBetweenTheTwoStoresOfANoteIsKept() {
        val app = deviceWithEditChangedElsewhere()
        val downloaded = CountDownLatch(1).also { releases += it }
        val read = CountDownLatch(1)
        val saved = CountDownLatch(1).also { releases += it }
        app.afterTheDownloadedRow { downloaded.countDown() }
        app.onStoreTask("get", null) { downloaded.await(5, TimeUnit.SECONDS) }
        app.notes.addOnNetworkChangeListener { _, type, key ->
            if (type == Bucket.ChangeType.MODIFY && key == KEY && read.count == 1L) {
                read.countDown()
                saved.await(5, TimeUnit.SECONDS)
            }
        }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download's row is written") { "changed elsewhere" in app.text(KEY) }
        app.edit(KEY) { content = "$content\nmore" }
        app.waitUntil("the save is stored") { "more" in app.text(KEY) }
        saved.countDown()
        app.awaitAgreement()

        assertEquals("changed elsewhere\nline one\ntyped\nmore", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun theTextIsKeptWhenTheConnectionIsReplacedBeforeTheDownloadIsStored() {
        val app = deviceWithEditChangedElsewhere()
        val threads = app.holdPool()
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the note waits to be stored") { app.pool.queue.size >= 2 }
        app.disconnect()
        server.holdsMissedChanges = true
        server.requests.clear()
        app.reconnect()
        app.waitUntil("the app asks what it missed") { server.requests.any { TOO_OLD in it } }
        threads.release(100)
        app.waitUntil("the note is stored") { !app.isWriting() }

        server.await {
            server.holdsMissedChanges = false
            server.sendHeldAnswers()
        }
        app.awaitAgreement()

        app.assertKept("typed")
    }

    @Test
    fun textThatIsRemovedWhileTheDownloadGoesOnDoesNotComeBack() {
        val app = deviceWith(KEY, "other")
        app.disconnect()
        app.editOffline("line one\ntyped")
        editElsewhere("changed elsewhere\nline one", KEY, "other")
        val release = CountDownLatch(1).also { releases += it }
        app.onDownloadedCopy { if (it == "other") release.await(10, TimeUnit.SECONDS) }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the note is downloaded") { "changed elsewhere" in app.text(KEY) }

        app.edit(KEY) { content = "changed elsewhere\nline one" }
        app.waitUntil("the line is removed") { "typed" !in app.text(KEY) }
        release.countDown()
        app.awaitAgreement()

        assertEquals(setOf(KEY, "other"), app.onDevice().keys)
    }

    // For these two texts, Simperium's merge of them doesn't have "second".
    @Test
    fun theTextIsCopiedAsItWasWhenTheMergeComesFirst() {
        val app = deviceWith(KEY, content = "line one\nsecond\nthird")
        app.disconnect()
        app.editOffline("line one\nsecond, changed here\nthird")
        editElsewhere("line one\nthird")
        app.mergeBeforeTheDownloadedCopy()

        app.downloadAgain()

        assertEquals("line one\nthird", app.text(KEY))
        assertEquals(listOf("line one\nsecond, changed here\nthird"), app.copies())
    }

    // As above, where Simperium can't merge at all and stores the server's copy itself.
    @Test
    fun theTextIsCopiedAsItWasWhenTheMergeFails() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline("buy bread and butter today")
        editElsewhere("sell eggs tomorrow")
        app.mergeBeforeTheDownloadedCopy()

        app.downloadAgain()

        assertEquals("sell eggs tomorrow", app.text(KEY))
        assertEquals(listOf("buy bread and butter today"), app.copies())
    }

    @Test
    fun aNoteWithoutUnsentTextGetsNoCopy() {
        val keys = arrayOf("plain", "same", "pinned", "tagged", "alone", "emptied")
        val app = deviceWith(*keys)
        app.disconnect()
        app.editOffline("line one\ntyped", "same")
        app.edit("pinned") { isPinned = true }
        app.edit("tagged") { tags = listOf("here") }
        app.editOffline("line one\ntyped", "alone")
        app.editOffline("", "emptied")
        editElsewhere("changed elsewhere\nline one", "plain", "pinned", "tagged", "emptied")
        editElsewhere("line one\ntyped", "same")

        app.downloadAndStore()

        assertEquals(keys.toSet(), app.onDevice().keys)
        assertEquals("line one\ntyped", app.text("alone"))
    }

    @Test
    fun anOrdinaryReconnectMergesAndMakesNoCopy() {
        val app = deviceWithEditChangedElsewhere()

        app.sync()

        assertEquals("changed elsewhere\nline one\ntyped", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun aFirstDownloadAndOneWithNothingUnsentMakeNoNote() {
        val keys = List(20) { "note-$it" }
        keys.forEach { addElsewhere(it, "line one", isComplete = it.endsWith("0")) }
        val app = newApp()

        app.logIn(ACCOUNT)
        app.awaitAgreement()
        keys.forEach { editElsewhere("changed elsewhere\nline one", it) }
        app.disconnect()
        app.downloadAgain()

        assertEquals(keys.toSet(), app.onDevice().keys)
    }

    @Test
    fun withoutRoomForACopyNothingOfTheNoteIsStoredAndBothAreAtALaterStart() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline("buy bread and butter today")
        app.edit(KEY) { tags = listOf("kept") }
        app.waitUntil("the tag is stored") { app.notes.get(KEY).tags == listOf("kept") && !app.isWriting() }
        editElsewhere("sell eggs tomorrow")
        val synced = app.notes.getGhost(KEY).version
        app.downloadWithoutRoomForACopy()

        assertEquals("buy bread and butter today", app.text(KEY))
        assertEquals(synced, app.notes.getGhost(KEY).version)
        assertEquals(setOf(KEY), app.onDevice().keys)
        assertEquals(1, app.droppedWrites)
        app.kill()
        beforeRowWrite = {}
        val restarted = newApp()
        restarted.start()
        restarted.waitUntil("the copy is made") { restarted.copies().size == 1 }
        restarted.awaitAgreement()

        assertEquals("sell eggs tomorrow", restarted.text(KEY))
        restarted.assertKept("buy bread and butter today")
        val copy = restarted.onDevice().keys.single { it != KEY }
        assertEquals(listOf("kept"), restarted.notes.get(copy).tags)
    }

    // The database is kept at the size it has, so that the copy of a long text finds no room.
    @Test
    fun withoutRoomDuringTheDownloadTheUserIsToldAtEveryTryAndItGoesOnOnceThereIs() {
        val typed = "buy bread " + "long ".repeat(100_000)
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline(typed)
        editElsewhere("sell eggs tomorrow")
        val synced = app.notes.getGhost(KEY).version
        app.limitPages(app.pragma("page_count"))
        val attempted = CountDownLatch(1)
        app.onDownloadedCopy { attempted.countDown() }

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download is handled") { attempted.count == 0L && !app.isWriting() }

        assertEquals(typed, app.text(KEY))
        assertEquals(synced, app.notes.getGhost(KEY).version)
        assertEquals(1, app.droppedWrites)
        // The app connects again by itself, and says so again while there is still no room.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        app.waitUntil("the user is told again") { app.droppedWrites == 2 && !app.isWriting() }
        assertEquals(typed, app.text(KEY))

        app.limitPages(1_000_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        app.awaitAgreement()
        app.assertKept(typed)
    }

    @Test
    fun aSaveThatStillWaitsDuringTheDownloadIsKept() {
        val app = deviceWithEditChangedElsewhere()
        val release = CountDownLatch(1).also { releases += it }
        val held = CountDownLatch(1)
        app.onStoreTask("save", null) {
            held.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        app.edit(KEY) { content = "line one\ntyped again" }
        assertTrue(held.await(10, TimeUnit.SECONDS))

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download has written the note") { "changed elsewhere" in app.text(KEY) }
        release.countDown()
        app.awaitAgreement()

        assertEquals("changed elsewhere\nline one\ntyped again", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    // The second of them was made from the first, not from what the download made of the first.
    @Test
    fun savesThatWaitDuringTheDownloadFollowOneAnother() {
        val app = deviceWithEditChangedElsewhere()
        val release = CountDownLatch(1).also { releases += it }
        val held = CountDownLatch(1)
        app.onStoreTask("save", null) {
            held.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        app.edit(KEY) { content = "line one\ntyped again" }
        assertTrue(held.await(10, TimeUnit.SECONDS))
        app.notes.get(KEY).apply { content = "line one\ntyped again and more" }.save()

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download has written the note") { "changed elsewhere" in app.text(KEY) }
        release.countDown()
        app.awaitAgreement()

        assertEquals("changed elsewhere\nline one\ntyped again and more", app.text(KEY))
        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun aSaveThatStillWaitsAndClashesIsCopied() {
        val app = deviceWith(KEY)
        app.disconnect()
        editElsewhere("sell eggs tomorrow")
        val release = CountDownLatch(1).also { releases += it }
        val held = CountDownLatch(1)
        app.onStoreTask("save", null) {
            held.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        app.edit(KEY) { content = "buy bread and butter today" }
        assertTrue(held.await(10, TimeUnit.SECONDS))

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download has written the note") { app.text(KEY) == "sell eggs tomorrow" }
        release.countDown()
        app.awaitAgreement()

        assertEquals("sell eggs tomorrow", app.text(KEY))
        assertEquals(listOf("buy bread and butter today"), app.copies())
    }

    @Test
    fun theClashingTextOfATrashedNoteIsCopiedOutsideTheTrash() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.edit(KEY) { isDeleted = true }
        app.waitUntil("the note is in the trash") { app.notes.get(KEY).isDeleted && !app.isWriting() }
        app.editOffline("buy bread and butter today")
        editElsewhere("sell eggs tomorrow")

        app.downloadAgain()

        val copy = app.onDevice().keys.single { it != KEY }
        assertEquals("buy bread and butter today", app.text(copy))
        assertFalse(app.notes.get(copy).isDeleted)
        assertTrue(app.notes.get(KEY).isDeleted)
    }

    @Test
    fun emptiedAndBlankTextGetsNoCopy() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline(" \n ")
        editElsewhere("changed elsewhere\nline one")

        app.downloadAndStore()

        assertEquals(setOf(KEY), app.onDevice().keys)
    }

    @Test
    fun notesMadeWithoutAnAccountGetNoCopyAtTheFirstLogin() {
        addElsewhere(KEY, "line one")
        val app = newApp()
        app.create("made-here")

        app.logIn(ACCOUNT)
        app.awaitAgreement()

        assertEquals(setOf(KEY, "made-here"), app.onDevice().keys)
    }

    @Test
    fun aChangeBuiltBeforeTheDownloadWritesTheRowLeavesTheServersText() {
        val app = deviceWithEditChangedElsewhere()
        val reached = CountDownLatch(1)
        val taken = CountDownLatch(1).also { releases += it }
        beforeRowWrite = {
            val writer = writer()
            if (writer == "addObject") reached.countDown()
            if (writer != null) taken.await(10, TimeUnit.SECONDS)
        }

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(reached.await(10, TimeUnit.SECONDS))
        app.takeUpQueuedChanges()
        taken.countDown()
        app.waitUntil("the download is done and every change answered") {
            app.notes.changeVersion != TOO_OLD && !app.isWriting() && app.queuedChanges("note").isEmpty() &&
                app.sentChanges("note").isEmpty()
        }

        val onServer = server.await { serverData(KEY).getString("content") }
        assertTrue(onServer, onServer.startsWith("changed elsewhere\nline one"))
        app.awaitAgreement()
        app.assertKept(TYPED)
    }

    @Test
    fun aChangeThatWasSentAndLostDoesNotUndoTheServersText() = assertServersTextStays(transformsOldChanges = false)

    @Test
    fun aChangeThatWasSentAndLostIsTransformedAroundTheServersText() =
        assertServersTextStays(transformsOldChanges = true)

    private fun assertServersTextStays(transformsOldChanges: Boolean) {
        val app = deviceWith(KEY)
        server.transformsOldChanges = transformsOldChanges
        server.holdsChanges = true
        app.edit(KEY) { content = "line one\ntyped" }
        app.waitUntil("the change is sent") { app.sentChanges("note").isNotEmpty() }
        app.disconnect()
        server.loseHeldChanges()
        editElsewhere("changed elsewhere\nline one")

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download is done") { "changed elsewhere" in app.text(KEY) && !app.isWriting() }
        app.resendUnanswered()
        app.awaitAgreement()

        assertTrue(server.await { serverData(KEY).getString("content") }.startsWith("changed elsewhere\nline one"))
        app.assertKept(TYPED)
    }

    @Test
    fun aChangeThatTheServerHadAndThatWasRewordedElsewhereIsNotAddedTwice() {
        val app = deviceWithAChangeWhoseAnswerIsLost()
        editElsewhere("line one\nworded otherwise")

        app.downloadAndResend()

        assertEquals("line one\nworded otherwise", server.await { serverData(KEY).getString("content") })
        assertEquals(listOf("line one\ntyped"), app.copies())
        app.awaitAgreement()
    }

    @Test
    fun aNewNoteWhoseAddHadNoAnswerIsNotDoubled() {
        val app = deviceWith(KEY)
        server.holdsAnswers = true
        app.notes.newObject(NEW_KEY).apply { content = "Shopping\nmilk" }.save()
        app.waitUntil("the server has the note") {
            server.await { server.account(ACCOUNT).entitiesOf("note")[NEW_KEY] } != null
        }
        app.disconnect()
        server.holdsAnswers = false
        editElsewhere("Shopping\nbread\nmilk", NEW_KEY)

        app.downloadAndResend()

        assertEquals("Shopping\nbread\nmilk", server.await { serverData(NEW_KEY).getString("content") })
        assertEquals(listOf("Shopping\nmilk"), app.onDevice().filterKeys { it != KEY && it != NEW_KEY }.values.toList())
        app.awaitAgreement()
    }

    @Test
    fun textTypedOnAfterAChangeWhoseAnswerIsLostIsMergedOnce() {
        val app = deviceWithAChangeWhoseAnswerIsLost()
        app.editOffline("line one\ntyped and more")
        editElsewhere("first\nline one\ntyped")

        app.downloadAndResend()

        assertEquals("first\nline one\ntyped and more", server.await { serverData(KEY).getString("content") })
        assertEquals(setOf(KEY), app.onDevice().keys)
        app.awaitAgreement()
    }

    @Test
    fun aRowThatAKilledProcessLeftBehindIsNotTakenForAnEdit() = assertRowBehindTakesTheServersText(isMarked = true)

    // As after an update from a version that kept no such mark.
    @Test
    fun aRowLeftBehindWithoutAMarkIsNotTakenForAnEdit() = assertRowBehindTakesTheServersText(isMarked = false)

    private fun assertRowBehindTakesTheServersText(isMarked: Boolean) {
        val app = deviceWith(KEY)
        val never = CountDownLatch(1).also { releases += it }
        val reached = CountDownLatch(1)
        beforeRowWrite = {
            if ("elsewhere" in it.content) {
                reached.countDown()
                never.await()
            }
        }
        pushElsewhere("line one\nadded elsewhere")
        assertTrue(reached.await(10, TimeUnit.SECONDS))
        app.kill()
        beforeRowWrite = {}
        editElsewhere("line one\nadded elsewhere\nand more")

        val restarted = newApp()
        if (!isMarked) restarted.execSql("DELETE FROM unwritten_rows")
        restarted.notes.setChangeVersion(TOO_OLD)
        restarted.start()
        restarted.awaitAgreement()

        val onServer = server.await { serverData(KEY).getString("content") }
        assertEquals("line one\nadded elsewhere\nand more", onServer)
        assertEquals(setOf(KEY), restarted.onDevice().keys)
    }

    // The merge is stored, the process dies before its change is, and none was queued before.
    @Test
    fun aMergedTextThatWasNotQueuedIsKeptThroughTheNextDownload() {
        val app = deviceWithEditChangedElsewhere()
        val never = CountDownLatch(1).also { releases += it }
        val reached = CountDownLatch(1)
        queueHook = {
            reached.countDown()
            never.await()
        }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(reached.await(10, TimeUnit.SECONDS))
        app.execSql("DELETE FROM queue WHERE bucket = 'note'")
        app.kill()
        queueHook = {}
        editElsewhere("changed once more\nline one")

        val restarted = newApp()
        restarted.notes.setChangeVersion(TOO_OLD)
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertKept(TYPED)
    }

    @Test
    fun aSaveThatFindsTheDownloadNotStoredYetIsNotStoredOverIt() {
        val app = deviceWith(KEY)
        app.disconnect()
        editElsewhere("changed elsewhere\nline one")
        val saving = CountDownLatch(1).also { releases += it }
        val downloaded = CountDownLatch(1).also { releases += it }
        server.holdsEntities = true
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the note is asked for") { server.requests.any { ":e:$KEY.2" in it } }
        app.notes.addOnNetworkChangeListener { _, type, key ->
            if (type == Bucket.ChangeType.MODIFY && key == KEY) downloaded.countDown()
        }
        val main = Thread.currentThread()
        beforeRowWrite = {
            if (writer() == null && Thread.currentThread() != main && saving.count > 0) {
                saving.countDown()
                downloaded.await(3, TimeUnit.SECONDS)
            }
        }

        app.edit(KEY) { content = "line one\ntyped" }
        assertTrue(saving.await(10, TimeUnit.SECONDS))
        server.sendHeldEntities()
        app.awaitAgreement()

        val onServer = server.await { serverData(KEY).getString("content") }
        assertEquals("changed elsewhere\nline one\ntyped", onServer)
    }

    @Test
    fun aLogoutRightAfterAClashIsStoredLeavesTheNextDownloadToFinish() {
        val app = deviceWith(KEY)
        app.disconnect()
        // A copy for the text, and the tag to be sent on the note itself.
        app.edit(KEY) { tags = listOf("here") }
        app.waitUntil("the tag is stored") { app.notes.get(KEY).tags == listOf("here") && !app.isWriting() }
        app.editOffline("buy bread and butter today")
        editElsewhere("sell eggs tomorrow")
        val reached = CountDownLatch(1)
        val resume = CountDownLatch(1).also { releases += it }
        app.notes.addOnNetworkChangeListener { _, type, _ ->
            if (type == Bucket.ChangeType.INSERT && resume.count > 0) {
                reached.countDown()
                resume.await(10, TimeUnit.SECONDS)
            }
        }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(reached.await(10, TimeUnit.SECONDS))

        app.logOut()
        resume.countDown()
        app.logIn(ACCOUNT)

        app.waitUntil("the notes are downloaded") {
            app.channel("note").haveCompleteIndex() && app.onDevice()[KEY] == "sell eggs tomorrow"
        }
    }

    @Test
    fun whatADownloadReplacedIsForgottenOnceItIsDone() {
        val app = deviceWithEditChangedElsewhere()
        // The indexing at the start reports INDEX too, which must not be what this waits for.
        Thread.getAllStackTraces().keys.filter { it.name == "note-reindexer" }.forEach {
            it.join(10_000)
            assertFalse("the notes are still being indexed", it.isAlive)
        }

        app.downloadAgain()

        val writes = ReflectionHelpers.getField<Any>(app, "backgroundWrites")
        val downloads = ReflectionHelpers.getField<Any>(writes, "downloaded")
        app.waitUntil("nothing is held") {
            ReflectionHelpers.getField<Map<*, *>>(downloads, "replaced").isEmpty()
        }
    }

    // A change of the note arrives after the download was asked for and before its list of notes is made.
    @Test
    fun anEditStaysWhenTheNoteIsAskedForAsTheDownloadListsIt() {
        val app = deviceWithEditChangedElsewhere()
        server.beforeIndex = { bucket ->
            if (bucket == "note") {
                server.beforeIndex = {}
                val account = server.account(ACCOUNT)
                val data = JSONObject(serverData(KEY).toString()).put("content", "changed again\nline one")
                server.socket.push(account, "note", server.change(account, "note", KEY, data))
                server.holdsEntities = true
            }
        }
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("it is asked for twice") { server.requests.count { ":e:$KEY.3" in it } == 2 }

        server.sendHeldEntities()
        app.awaitAgreement()

        app.assertKept(TYPED)
        assertTrue(app.text(KEY), "changed again" in app.text(KEY))
    }

    @Test
    fun aDownloadedRowIsIndexedAndNotLeftToBeIndexedAgain() {
        val app = deviceWithEditChangedElsewhere()

        app.downloadAgain()

        fun count(query: String) = app.database.rawQuery(query, arrayOf(KEY)).use {
            it.moveToFirst()
            it.getInt(0)
        }
        assertEquals(0, count("SELECT COUNT(*) FROM stale_rows WHERE bucket='note' AND key=?"))
        assertTrue(count("SELECT COUNT(*) FROM indexes WHERE bucket='note' AND key=?") > 0)
        assertEquals(1, count("SELECT COUNT(*) FROM note_ft WHERE key=? AND content LIKE '%changed elsewhere%'"))
    }

    @Test
    fun theDatabaseIsFreeWhileTextsAreMergedAndWhatIsWrittenThenIsMergedToo() {
        val app = deviceWithEditChangedElsewhere()
        var wasHeld: Boolean? = null
        onMerge = {
            onMerge = {}
            val other = Thread {
                app.execSql(
                    "UPDATE objects SET data = replace(data, '\"tags\":[]', '\"tags\":[\"meanwhile\"]') " +
                        "WHERE bucket = 'note' AND key = '$KEY'",
                )
            }
            other.start()
            other.join(3_000)
            wasHeld = other.isAlive
        }

        app.downloadAgain()

        assertEquals(false, wasHeld)
        assertEquals("changed elsewhere\nline one\ntyped", app.text(KEY))
        assertEquals(listOf("meanwhile"), app.notes.get(KEY).tags)
    }

    // Only notes are merged, so only their changes wait for a download to end.
    @Test
    fun aTagChangedHereIsSentWhileTheTagsAreDownloaded() {
        server.await {
            listOf("one", "two").forEach {
                val data = JSONObject().put("name", it).put("index", 0)
                server.change(server.account(ACCOUNT), "tag", it, data)
            }
        }
        val app = deviceWith(KEY)
        @Suppress("UNCHECKED_CAST")
        val tags = app.buckets.getValue("tag") as Bucket<Tag>
        fun onServer(key: String) =
            server.await { server.account(ACCOUNT).entitiesOf("tag").getValue(key).data.getString("name") }
        app.waitUntil("the tags are downloaded") { app.channel("tag").haveCompleteIndex() && tags.count() == 2 }
        // So that the tags' change thread runs.
        tags.get("one").apply { name = "first" }.save()
        app.waitUntil("it is sent") { onServer("one") == "first" && app.sentChanges("tag").isEmpty() }
        app.disconnect()
        server.await {
            val data = JSONObject().put("name", "second").put("index", 0)
            server.change(server.account(ACCOUNT), "tag", "two", data)
        }
        server.holdsEntities = true
        tags.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the tag is asked for") { server.requests.any { it.endsWith(":e:two.2") } }

        tags.get("one").apply { name = "renamed" }.save()

        app.waitUntil("the change is sent") { onServer("one") == "renamed" }
        server.sendHeldEntities()
    }

    @Test
    fun aLineRemovedAfterItWasSentStaysRemoved() {
        val app = deviceWithAChangeWhoseAnswerIsLost("line one\ntyped\nmore")
        app.editOffline("line one\ntyped")

        app.downloadAndResend()

        assertEquals("line one\ntyped", server.await { serverData(KEY).getString("content") })
        assertEquals("line one\ntyped", app.text(KEY))
        app.awaitAgreement()
    }

    @Test
    fun whatWasSetSentAndTakenBackStaysTakenBack() {
        val app = deviceWith(KEY)
        server.holdsAnswers = true
        app.edit(KEY) {
            isDeleted = true
            isPinned = true
            isMarkdownEnabled = true
            tags = listOf("here")
        }
        app.waitUntil("the server has the change") { server.await { serverData(KEY).getBoolean("deleted") } }
        app.disconnect()
        server.holdsAnswers = false
        app.edit(KEY) {
            isDeleted = false
            isPinned = false
            isMarkdownEnabled = false
            tags = emptyList()
        }
        app.waitUntil("it is stored and queued") {
            !app.notes.get(KEY).isDeleted && app.queuedChanges("note").any { it.key == KEY } && !app.isWriting()
        }
        server.await {
            val data = JSONObject(serverData(KEY).toString()).put("tags", JSONArray(listOf("here", "there")))
            server.change(server.account(ACCOUNT), "note", KEY, data)
        }

        app.downloadAndResend()

        server.await {
            val data = serverData(KEY)
            assertEquals(false, data.getBoolean("deleted"))
            assertEquals("[]", data.getJSONArray("systemTags").toString())
            assertEquals("[\"there\"]", data.getJSONArray("tags").toString())
        }
        val note = app.notes.get(KEY)
        assertEquals(
            listOf(false, false, false, listOf("there")),
            listOf(note.isDeleted, note.isPinned, note.isMarkdownEnabled, note.tags),
        )
        app.awaitAgreement()
    }

    // Simperium's insert only logs a failure, as this one does that finds no room.
    @Test
    fun aClashCopyWhoseInsertFailsLeavesTheNoteAsItWas() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline("buy bread and butter today")
        editElsewhere("sell eggs tomorrow")
        val synced = app.notes.getGhost(KEY).version
        app.execSql(
            "CREATE TRIGGER no_room BEFORE INSERT ON objects WHEN NEW.bucket = 'note' AND NEW.key != '$KEY' " +
                "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END",
        )

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download is handled") {
            (app.droppedWrites == 1 || app.text(KEY) == "sell eggs tomorrow") && !app.isWriting()
        }

        assertEquals("buy bread and butter today", app.text(KEY))
        assertEquals(synced, app.notes.getGhost(KEY).version)
        app.execSql("DROP TRIGGER no_room")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        app.awaitAgreement()
        app.assertKept("buy bread and butter today")
    }

    /** The method of Bucket that a download or merge writes the row through, or null for a save made here. */
    private fun writer(): String? = writer(Throwable().stackTrace)

    private fun writer(stack: Array<StackTraceElement>): String? = stack.firstOrNull {
        it.className == Bucket::class.java.name &&
            it.methodName in listOf("updateObjectWithGhost", "addObject", "updateObject")
    }?.methodName

    /** Holds the download's own write of [KEY] until Simperium's merge of it has been done. */
    private fun SyncedApp.mergeBeforeTheDownloadedCopy() {
        val merged = onMerge()
        holdGhostWrite { merged.await(5, TimeUnit.SECONDS) }
    }

    /** As [mergeBeforeTheDownloadedCopy], but the download's own write never happens. Returns what the merge ends. */
    private fun SyncedApp.holdTheDownloadedCopy(): CountDownLatch {
        val never = CountDownLatch(1).also { releases += it }
        holdGhostWrite {
            never.await()
            throw IllegalStateException("The process is gone")
        }
        return onMerge()
    }

    private fun SyncedApp.onMerge(): CountDownLatch {
        val merged = CountDownLatch(1).also { releases += it }
        notes.addOnNetworkChangeListener { _, type, key ->
            if (type == Bucket.ChangeType.MODIFY && key == KEY) merged.countDown()
        }
        return merged
    }

    /** Simperium's merge reads the note once the download has stored it. */
    private fun SyncedApp.mergeAfterTheDownloadedCopy() {
        val stored = CountDownLatch(1).also { releases += it }
        afterTheDownloadedRow { stored.countDown() }
        onStoreTask("get", null) { stored.await(5, TimeUnit.SECONDS) }
    }

    /** Runs [action] with the key, before the download stores a note's synced copy. */
    private fun SyncedApp.onDownloadedCopy(action: (String) -> Unit) {
        holdGhostWrite(action)
    }

    private fun SyncedApp.holdGhostWrite(hold: (String) -> Unit) {
        val ghosts = ReflectionHelpers.getField<GhostStorageProvider>(notes, "mGhostStore")
        val proxy = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GhostStorageProvider::class.java)) {
                _, method, args ->
            val stack = Throwable().stackTrace
            val isDownloadedCopy = method.name == "saveGhost" && writer(stack) == null &&
                stack.any { it.className.startsWith(Bucket::class.java.name + "$") }
            if (isDownloadedCopy) {
                hold((args?.get(1) as Ghost).simperiumKey)
            }
            try {
                method.invoke(ghosts, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
        ReflectionHelpers.setField(notes, "mGhostStore", proxy)
    }

    private fun SyncedApp.downloadWithoutRoomForACopy() {
        val refused = CountDownLatch(1)
        beforeRowWrite = {
            if (it.simperiumKey != KEY) {
                refused.countDown()
                throw SQLiteFullException("full")
            }
        }
        notes.setChangeVersion(TOO_OLD)
        reconnect()
        waitUntil("the copy is refused") { refused.count == 0L && !isWriting() }
    }

    private fun SyncedApp.afterTheDownloadedRow(action: () -> Unit) {
        val rows = ReflectionHelpers.getField<BucketStore<Note>>(notes, "mStorage")
        ReflectionHelpers.setField(
            notes,
            "mStorage",
            object : BucketStore<Note> by rows {
                override fun save(item: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                    val writer = writer()
                    rows.save(item, key, json, indexes)
                    if (writer == "addObject") action()
                }
            },
        )
    }

    /**
     * Runs [action] before a call of [method] of a store from a task of the bucket that writes through [task], or from
     * one that has no such method on its stack, as the merge and a save.
     */
    private fun SyncedApp.onStoreTask(method: String, task: String?, action: () -> Unit) {
        val isGhost = method == "saveGhost"
        val name = if (isGhost) "mGhostStore" else "mStorage"
        val type = if (isGhost) GhostStorageProvider::class.java else BucketStore::class.java
        val stored = ReflectionHelpers.getField<Any>(notes, name)
        val proxy = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, called, args ->
            val stack = Throwable().stackTrace
            val isFromTask = if (task == null) {
                stack.any { it.className.startsWith(Bucket::class.java.name + "$") } && writer(stack) == null
            } else {
                writer(stack) == task
            }
            if (called.name == method && isFromTask) action()
            try {
                called.invoke(stored, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
        ReflectionHelpers.setField(notes, name, proxy)
    }

    /** Until nothing waits, without asking that the app and the server agree. */
    private fun SyncedApp.downloadAndResend() {
        buckets.values.forEach { it.setChangeVersion(TOO_OLD) }
        reconnect()
        waitUntil("the download is done") { notes.changeVersion != TOO_OLD && !isWriting() }
        resendUnanswered()
        waitUntil("nothing waits") {
            !isWriting() && queuedChanges("note").isEmpty() && sentChanges("note").isEmpty()
        }
    }

    private fun deviceWithAChangeWhoseAnswerIsLost(typed: String = "line one\ntyped") = deviceWith(KEY).apply {
        server.holdsAnswers = true
        edit(KEY) { content = typed }
        waitUntil("the server has the change") { server.await { serverData(KEY).getString("content") } == typed }
        disconnect()
        server.holdsAnswers = false
    }

    private fun SyncedApp.pragma(name: String): Long = database.rawQuery("PRAGMA $name", null).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun SyncedApp.limitPages(pages: Long) {
        pragma("max_page_count = $pages")
    }

    private fun <T : Syncable> watched(store: BucketStore<T>) = object : BucketStore<T> by store {
        override fun save(item: T, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
            if (item is Note) beforeRowWrite(item)
            store.save(item, key, json, indexes)
        }
    }

    private fun newApp() = SyncedApp(
        context,
        server,
        queueFault = ::watchedQueue,
        storeFault = { watched(it) },
        ghostFault = ::watchedGhosts,
    ).also { apps += it }

    private fun watchedGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            val ghost = ghosts.getGhost(bucket, key)
            return if (key == KEY) Ghost(key, ghost.version, WatchedText(ghost.diffableValue.toString())) else ghost
        }
    }

    private inner class WatchedText(json: String) : JSONObject(json) {
        override fun optString(name: String): String {
            if (Throwable().stackTrace.any { it.methodName.startsWith("merged") }) onMerge()
            return super.optString(name)
        }
    }

    private fun watchedQueue(queue: Channel.Serializer): Channel.Serializer = object : Channel.Serializer by queue {
        override fun onQueueChange(change: Change) {
            if (change.bucketName == "note") queueHook()
            queue.onQueueChange(change)
        }
    }

    /** As [editElsewhere] for [KEY], and sent to the app at once. */
    private fun pushElsewhere(content: String) = server.await {
        val account = server.account(ACCOUNT)
        val data = JSONObject(serverData(KEY).toString()).put("content", content)
        server.socket.push(account, "note", server.change(account, "note", KEY, data))
    }

    private fun addElsewhere(key: String, content: String, isComplete: Boolean = true) = server.await {
        val data = JSONObject()
            .put("content", content)
            .put("tags", JSONArray())
            .put("deleted", false)
            .put("creationDate", 1_700_000_000)
            .put("modificationDate", 1_700_000_000)
        if (isComplete) data.put("systemTags", JSONArray()).put("shareURL", "").put("publishURL", "")
        server.change(server.account(ACCOUNT), "note", key, data)
    }

    private fun serverData(key: String): JSONObject =
        server.account(ACCOUNT).entitiesOf("note").getValue(key).data

    private fun editElsewhere(content: String, vararg keys: String) = server.await {
        keys.ifEmpty { arrayOf(KEY) }.forEach {
            val data = JSONObject(serverData(it).toString()).put("content", content)
            server.change(server.account(ACCOUNT), "note", it, data)
        }
    }

    private fun deviceWith(vararg keys: String, content: String = "line one"): SyncedApp {
        keys.forEach { addElsewhere(it, content) }
        return newApp().apply {
            logIn(ACCOUNT)
            waitUntil("the notes are downloaded") {
                channel("note").haveCompleteIndex() && onDevice().size == keys.size
            }
            awaitSleep("note")
        }
    }

    private fun deviceWithEditChangedElsewhere() = deviceWith(KEY).apply {
        disconnect()
        editOffline("line one\ntyped")
        editElsewhere("changed elsewhere\nline one")
    }

    private val SyncedApp.notes: Bucket<Note>
        @Suppress("UNCHECKED_CAST")
        get() = buckets.getValue("note") as Bucket<Note>

    private fun SyncedApp.text(key: String): String = notes.get(key).content

    private fun SyncedApp.edit(key: String, change: Note.() -> Unit) = notes.get(key).apply(change).save()

    private fun SyncedApp.editOffline(content: String, key: String = KEY) {
        edit(key) { this.content = content }
        waitUntil("the edit of $key is stored and queued") {
            content(notes, key) == content && queuedChanges("note").any { it.key == key }
        }
    }

    private fun SyncedApp.onDevice(): Map<String, String> = notes.allObjects().use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.simperiumKey, cursor.getObject().content) }
    }

    /** The texts of the notes that the app made beside [KEY]. */
    private fun SyncedApp.copies(): List<String> = onDevice().filterKeys { it != KEY }.values.toList()

    /** [typed] is in a note, here and on the server. */
    private fun SyncedApp.assertKept(typed: String) {
        assertTrue("$typed isn't in a note: ${onDevice().values}", onDevice().values.any { typed in it })
        val onServer = server.await {
            server.account(ACCOUNT).entitiesOf("note").values.map { it.data.getString("content") }
        }
        assertTrue("$typed isn't on the server: $onServer", onServer.any { typed in it })
    }

    /** As when the server no longer knows what the app has missed, in any bucket. */
    private fun SyncedApp.downloadAgain() {
        buckets.values.forEach { it.setChangeVersion(TOO_OLD) }
        sync()
    }

    /** As [downloadAgain], without waiting for the app and the server to agree. */
    private fun SyncedApp.downloadAndStore() {
        notes.setChangeVersion(TOO_OLD)
        reconnect()
        waitUntil("the download is stored") {
            notes.changeVersion != TOO_OLD && !isWriting() && queuedChanges("note").isEmpty() &&
                sentChanges("note").isEmpty()
        }
        awaitSleep("note")
    }

    private fun SyncedApp.sync() {
        reconnect()
        awaitAgreement()
    }

    private fun SyncedApp.awaitAgreement() {
        waitUntil("the app and the server agree") {
            val (latest, onServer) = server.await {
                val account = server.account(ACCOUNT)
                account.changeVersion("note") to
                    account.entitiesOf("note").mapValues { it.value.data.getString("content") }
            }
            notes.changeVersion == latest && !isWriting() && queuedChanges("note").isEmpty() &&
                sentChanges("note").isEmpty() && onServer == onDevice()
        }
        awaitSleep("note")
    }

    companion object {
        private const val KEY = "synced-note"
        private const val NEW_KEY = "added-here"
        private const val ACCOUNT = "me"
        private const val TOO_OLD = "too-old"
        private const val TYPED = "typed"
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
    }
}
