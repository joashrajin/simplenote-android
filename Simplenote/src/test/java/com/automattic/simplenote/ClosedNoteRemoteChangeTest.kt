package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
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
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * A note that isn't open in any editor is edited here without a connection and on another device too. Both sides'
 * words, tags and settings have to stay when the app connects again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ClosedNoteRemoteChangeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private val apps = ArrayList<SyncedApp>()

    @After
    fun close() {
        apps.forEach { it.kill() }
        server.stop()
    }

    @Test
    fun theSameWordChangedOnBothKeepsTheOtherVersionInANewNote() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        editElsewhere("Shopping\nbuy eggs today")
        app.sync()

        app.assertNotes("Shopping\nbuy eggs today", "Shopping\nbuy bread today")
    }

    @Test
    fun editsOnNeighbouringLinesAreMergedWithoutANewNote() {
        val app = deviceWithNote("milk\neggs\nbread")

        app.editOffline("milk 2l\neggs 12\nbread")
        editElsewhere("milk\nfresh eggs\nbread")
        app.sync()

        app.assertNotes("milk 2l\nfresh eggs 12\nbread")
    }

    @Test
    fun differentWordsOfOneLineAreMergedWithoutANewNote() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        editElsewhere("Shopping\nget milk today")
        app.sync()

        app.assertNotes("Shopping\nget bread today")
    }

    @Test
    fun theSameEditOnBothIsMadeOnce() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today\nand jam")
        editElsewhere("Shopping\nbuy bread today\nand jam")
        app.sync()

        app.assertNotes("Shopping\nbuy bread today\nand jam")
    }

    @Test
    fun aRewriteElsewhereAboveAnEditIsNotUndone() {
        val app = deviceWithNote("Title\nfirst draft\nbuy milk today")
        val rewrite = "Title\n" + "A much longer second draft. ".repeat(40) + "\nbuy milk today"

        app.editOffline("Title\nfirst draft\nbuy bread today")
        editElsewhere(rewrite)
        app.sync()

        app.assertNotes(rewrite.replace("milk", "bread"))
    }

    @Test
    fun aClashThatSimperiumCannotMergeKeepsBoth() {
        val app = deviceWithNote("Title\nbuy milk today")
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)

        app.editOffline("Title\nbuy bread today")
        editElsewhere(rewrite)
        app.sync()

        app.assertNotes(rewrite, "Title\nbuy bread today")
    }

    @Test
    fun aNoteTrashedAndEditedElsewhereKeepsThisEditOutsideTheTrash() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        changeElsewhere { it.put("content", "Shopping\nbuy eggs today").put("deleted", true) }
        app.sync()

        app.assertNotes("Shopping\nbuy eggs today", "Shopping\nbuy bread today")
        assertTrue(app.note(KEY).isDeleted)
        assertFalse(app.otherNotes().single().isDeleted)
    }

    @Test
    fun aNoteOnlyTrashedElsewhereKeepsThisEditInTheTrash() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        changeElsewhere { it.put("deleted", true) }
        app.sync()

        app.assertNotes("Shopping\nbuy bread today")
        assertTrue(app.note(KEY).isDeleted)
    }

    @Test
    fun aNoteDeletedForGoodElsewhereStaysDeleted() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        server.await { server.change(server.account(ACCOUNT), "note", KEY, null) }
        app.reconnect()
        app.waitForNoteThread("the removal is received") { app.content(app.notes, KEY) == null }
        app.awaitSleep("note")

        // The merge has no part in a removal, and must not bring the note back.
        assertEquals(null, app.content(app.notes, KEY))
    }

    @Test
    fun theNewNoteKeepsTheTagsAndMarkdownOfTheOldOne() {
        val app = deviceWithNote(
            "buy milk today",
            tags = listOf("home", "friend@example.com"),
            systemTags = listOf("markdown"),
        )

        app.editOffline("buy bread today")
        editElsewhere("buy eggs today")
        app.sync()

        val kept = app.otherNotes().single()
        assertEquals(listOf("home"), kept.tags)
        assertTrue(kept.isMarkdownEnabled)
    }

    @Test
    fun twoClashesInARowMakeOneNewNoteEach() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        app.editOffline("Shopping\nbuy bread today")
        editElsewhere("Shopping\nbuy eggs today")
        app.sync()
        app.disconnect()
        app.editOffline("Shopping\nbuy rice today")
        editElsewhere("Shopping\nbuy beans today")
        app.sync()

        app.assertNotes("Shopping\nbuy beans today", "Shopping\nbuy bread today", "Shopping\nbuy rice today")
    }

    @Test
    fun aSecondChangeInTheSameBatchKeepsAClashThatSimperiumCannotMerge() {
        val app = deviceWithNote("Title\nbuy milk today")
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)

        app.editOffline("Title\nbuy bread today")
        editElsewhere(rewrite)
        editElsewhere("$rewrite\nand jam")
        app.sync()

        app.assertNotes("$rewrite\nand jam", "Title\nbuy bread today")
    }

    @Test
    fun thisDevicesTextIsStoredInItsNewNoteBeforeTheNoteIsReplaced() {
        val app = deviceWithNote("Shopping\nbuy milk today")
        app.editOffline("Shopping\nbuy bread today")
        editElsewhere("Shopping\nbuy eggs today")

        // The process dies when the merged note is about to be stored.
        var keptThen = emptyList<String>()
        var hasDied = false
        app.beforeStoringMergedNote {
            keptThen = app.otherNotes().map { it.content }
            hasDied = true
            throw ProcessDeath()
        }
        app.reconnect()
        app.waitUntil("the app dies") { hasDied }
        app.kill()
        assertEquals(listOf("Shopping\nbuy bread today"), keptThen)

        // What the note then shows depends on what Simperium does first: it has stored the server's copy already.
        val restarted = newApp(context)
        restarted.start()
        // If the old change was already sent before process death, it is restored without its message and waits up to
        // a minute for an answer; advance that wait once Simperium hands it over.
        restarted.sync(resendUnanswered = true)

        assertEquals(listOf("Shopping\nbuy bread today"), restarted.otherNotes().map { it.content })
    }

    @Test
    fun twoDevicesThatEditTheSameWordStopAtOneNewNote() {
        val first = deviceWithNote("Shopping\nbuy milk today")
        first.disconnect()
        val second = newApp(SecondDevice(context)).apply { logIn(ACCOUNT) }
        second.waitForNote("Shopping\nbuy milk today")
        second.disconnect()

        first.editOffline("Shopping\nbuy bread today")
        second.editOffline("Shopping\nbuy eggs today")
        first.sync()
        first.disconnect()
        second.sync()
        second.disconnect()
        first.sync()
        first.disconnect()
        val changes = changeCount()
        second.sync()

        assertEquals(changes, changeCount())
        second.assertNotes("Shopping\nbuy bread today", "Shopping\nbuy eggs today")
        assertEquals("Shopping\nbuy bread today", first.note(KEY).content)
        assertEquals(listOf("Shopping\nbuy eggs today"), first.otherNotes().map { it.content })
    }

    @Test
    fun aTagAddedHereAndOneAddedElsewhereBothStay() = assertListsMerged(
        tags = listOf("work"),
        here = { tags = listOf("work", "home") },
        elsewhere = { it.put("tags", JSONArray(listOf("work", "trip"))) },
        expectedTags = listOf("work", "trip", "home"),
    )

    @Test
    fun aTagRemovedHereStaysRemovedBesideOneAddedElsewhere() = assertListsMerged(
        tags = listOf("work", "home"),
        here = { tags = listOf("home") },
        elsewhere = { it.put("tags", JSONArray(listOf("work", "home", "trip"))) },
        expectedTags = listOf("home", "trip"),
    )

    @Test
    fun theSameTagAddedOnBothIsThereOnceAndNothingIsSent() = assertListsMerged(
        here = { tags = listOf("home") },
        elsewhere = { it.put("tags", JSONArray(listOf("home"))) },
        expectedTags = listOf("home"),
        sent = 0,
    )

    @Test
    fun theSameTagAddedInAnotherCaseIsThereOnce() = assertListsMerged(
        here = { tags = listOf("Home") },
        elsewhere = { it.put("tags", JSONArray(listOf("home"))) },
        expectedTags = listOf("home"),
        sent = 0,
    )

    @Test
    fun aPinHereAndMarkdownElsewhereBothStay() = assertListsMerged(
        here = { isPinned = true },
        elsewhere = { it.put("systemTags", JSONArray(listOf("markdown"))) },
        expectedSystemTags = listOf("markdown", "pinned"),
    )

    @Test
    fun previewTurnedOnHereDoesNotUndoAPinMadeElsewhere() = assertListsMerged(
        systemTags = listOf("markdown"),
        here = { isPreviewEnabled = true },
        elsewhere = { it.put("systemTags", JSONArray(listOf("markdown", "pinned"))) },
        expectedSystemTags = listOf("markdown", "pinned", "preview"),
    )

    @Test
    fun aTagAddedHereStaysWithTextChangedElsewhere() = assertListsMerged(
        here = { tags = listOf("home") },
        elsewhere = { it.put("content", "buy eggs today") },
        expectedTags = listOf("home"),
        expectedContent = "buy eggs today",
    )

    @Test
    fun listsChangedOnlyElsewhereAreTakenAndNothingIsSent() = assertListsMerged(
        tags = listOf("work", "home"),
        systemTags = listOf("pinned"),
        here = null,
        elsewhere = { it.put("tags", JSONArray(listOf("home"))).put("systemTags", JSONArray()) },
        expectedTags = listOf("home"),
        expectedSystemTags = emptyList(),
        sent = 0,
    )

    @Test
    fun listsStayMergedWhenSimperiumCannotMergeTheText() {
        val app = deviceWithNote("Title\nbuy milk today")
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)

        app.changeOffline {
            content = "Title\nbuy bread today"
            tags = listOf("home")
        }
        changeElsewhere { it.put("content", rewrite).put("systemTags", JSONArray(listOf("pinned"))) }
        app.sync()

        app.assertLists(listOf("home"), listOf("pinned"))
        app.assertNotes(rewrite, "Title\nbuy bread today")
    }

    @Test
    fun twoDevicesThatChangeTagsAndSettingsStopSending() {
        val first = deviceWithNote("buy milk today", tags = listOf("work"))
        first.disconnect()
        val second = newApp(SecondDevice(context)).apply { logIn(ACCOUNT) }
        second.waitForNote("buy milk today")
        second.disconnect()

        first.changeOffline {
            tags = listOf("work", "home")
            isPinned = true
        }
        second.changeOffline {
            tags = listOf("trip")
            isPreviewEnabled = true
        }
        first.sync()
        first.disconnect()
        second.sync()
        second.disconnect()
        first.sync()
        first.disconnect()
        val changes = changeCount()
        second.sync()
        second.disconnect()
        first.sync()

        assertEquals(changes, changeCount())
        first.assertLists(listOf("home", "trip"), listOf("pinned", "preview"))
        second.assertLists(listOf("home", "trip"), listOf("pinned", "preview"))
    }

    /** A change [here] without a connection, then one [elsewhere]; [sent] is how many changes this device sends. */
    private fun assertListsMerged(
        tags: List<String> = emptyList(),
        systemTags: List<String> = emptyList(),
        here: (Note.() -> Unit)?,
        elsewhere: (JSONObject) -> Unit,
        expectedTags: List<String> = tags,
        expectedSystemTags: List<String> = systemTags,
        expectedContent: String = "buy milk today",
        sent: Int = 1,
    ) {
        val app = deviceWithNote("buy milk today", tags = tags, systemTags = systemTags)

        if (here == null) app.disconnect() else app.changeOffline(here)
        changeElsewhere(elsewhere)
        val changes = changeCount()
        app.sync()

        app.assertLists(expectedTags, expectedSystemTags)
        app.assertNotes(expectedContent)
        assertEquals(changes + sent, changeCount())
    }

    /** The note has these lists, here and on the server. */
    private fun SyncedApp.assertLists(tags: List<String>, systemTags: List<String>) {
        val onServer = server.await {
            server.account(ACCOUNT).entitiesOf("note").getValue(KEY).data.toString()
        }
        for (properties in listOf(JSONObject(onServer), note(KEY).diffableValue)) {
            assertEquals(tags, properties.getJSONArray("tags").strings())
            assertEquals(systemTags, properties.getJSONArray("systemTags").strings())
        }
    }

    private fun JSONArray.strings() = List(length()) { getString(it) }

    @Test
    fun aWordChangedOnBothAtOnceEndsTheSameOnBothDevices() =
        assertArrivingAtOnce(SHOPPING, BREAD, EGGS, BREAD, EGGS)

    @Test
    fun aWordChangedOnBothAtOnceEndsTheSameInTheOtherOrder() =
        assertArrivingAtOnce(SHOPPING, EGGS, BREAD, EGGS, BREAD)

    @Test
    fun differentLinesChangedOnBothAtOnceAreMergedOnBothDevices() =
        assertArrivingAtOnce(LIST, "milk 2l\neggs\nbread", "milk\neggs\nbread, sliced", "milk 2l\neggs\nbread, sliced")

    @Test
    fun differentLinesChangedOnBothAtOnceAreMergedInTheOtherOrder() =
        assertArrivingAtOnce(LIST, "milk\neggs\nbread, sliced", "milk 2l\neggs\nbread", "milk 2l\neggs\nbread, sliced")

    @Test
    fun theStartAndTheEndOfALineChangedOnBothAtOnceAreMergedOnBothDevices() =
        assertArrivingAtOnce(GREEK, "ALPHA$GREEK_MIDDLE epsilon", "alpha$GREEK_MIDDLE EPSILON", GREEK_BOTH)

    @Test
    fun theStartAndTheEndOfALineChangedOnBothAtOnceAreMergedInTheOtherOrder() =
        assertArrivingAtOnce(GREEK, "alpha$GREEK_MIDDLE EPSILON", "ALPHA$GREEK_MIDDLE epsilon", GREEK_BOTH)

    @Test
    fun theSameEditMadeOnBothAtOnceIsMadeOnce() =
        assertArrivingAtOnce(SHOPPING, "$SHOPPING\nand jam", "$SHOPPING\nand jam", "$SHOPPING\nand jam")

    @Test
    fun aClashOnAChangeThatWasSentAndLostLeavesTheNoteSyncing() {
        val app = deviceWithNote("Shopping\nbuy milk today")

        server.holdsChanges = true
        app.note(KEY).apply { content = "Shopping\nbuy bread today" }.save()
        app.waitForNoteThread("the change is sent") { KEY in app.sentChanges("note") }
        app.receiveEditElsewhere("Shopping\nbuy eggs today")
        app.waitForNoteThread("the clash is merged") { app.otherNotes().size == 1 }
        server.loseHeldChanges()
        // Five seconds on, Simperium finds nothing to send and the app keeps the change. The app's own timer would
        // look at it after five more, which is as long as the next wait lasts, so ask it now.
        app.waitUntil("the app keeps the lost change") { app.keepsAChangeToSendAgain() }
        app.resendUnanswered()
        app.awaitAgreement()
        app.note(KEY).apply { content = "Shopping\nbuy eggs today\nand jam" }.save()
        app.waitUntil("the next edit is stored") { app.content(app.notes, KEY)?.endsWith("jam") == true }
        app.awaitAgreement()

        app.assertNotes("Shopping\nbuy eggs today\nand jam", "Shopping\nbuy bread today")
    }

    @Test
    fun aChangeSentBeforeARestartIsSentAgainAfterTheMerge() {
        server.transformsOldChanges = true
        val app = deviceWithNote(SHOPPING)
        server.holdsChanges = true
        app.saveAndSend(BREAD)
        editElsewhere(EGGS)
        app.kill()
        // The server merges the change after the other one, and its answer doesn't reach the app that sent it.
        server.holdsReplies = true
        server.sendHeldChanges()
        server.await { server.loseReplies() }
        server.holdsReplies = false

        val restarted = newApp(context)
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertNotes(EGGS, BREAD)
    }

    @Test
    fun thisDevicesTextIsStoredBeforeTheNoteIsReplacedAlsoWhenThePoolIsBusy() {
        val app = deviceWithNote("Shopping\nbuy milk today")
        app.editOffline("Shopping\nbuy bread today")
        editElsewhere("Shopping\nbuy eggs today")
        var keptThen: List<String>? = null
        app.onStoring { key ->
            val isMergeThread = Thread.currentThread().name.startsWith("simperium.processor")
            if (key != KEY && !isMergeThread) Thread.sleep(BUSY_POOL_MILLIS)
            if (key == KEY && isMergeThread && keptThen == null) keptThen = app.otherNotes().map { it.content }
        }

        app.sync()

        assertEquals(listOf("Shopping\nbuy bread today"), keptThen)
    }

    @Test
    fun aLaterChangeInTheSameBatchIsNotUndoneByASlowStoreOfAnEarlierMerge() {
        val app = deviceWithNote("Title\nbuy milk today")
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)
        app.editOffline("Title\nbuy bread today")
        editElsewhere(rewrite)
        editElsewhere("$rewrite\nand jam")
        app.onStoring { key ->
            if (key == KEY && !Thread.currentThread().name.startsWith("simperium.processor")) {
                Thread.sleep(SLOW_STORE_MILLIS)
            }
        }

        app.sync()
        // The slow store has to be over too.
        Thread.sleep(SLOW_STORE_MILLIS * 2)
        app.awaitAgreement()

        app.assertNotes("$rewrite\nand jam", "Title\nbuy bread today")
    }

    @Test
    fun tagsAddedOnBothAtOnceAllStayOnBothDevices() = assertListsArrivingAtOnce(
        first = { tags = listOf("work", "home") },
        second = { tags = listOf("work", "trip") },
        tags = listOf("work", "home", "trip"),
    )

    @Test
    fun aTagRemovedAndOneAddedAtOnceEndTheSameOnBothDevices() = assertListsArrivingAtOnce(
        first = { tags = listOf("work", "home") },
        second = { tags = emptyList() },
        tags = listOf("home"),
    )

    @Test
    fun aPinAndAPreviewMadeAtOnceBothStayOnBothDevices() = assertListsArrivingAtOnce(
        first = { isPinned = true },
        second = { isPreviewEnabled = true },
        tags = listOf("work"),
        systemTags = listOf("pinned", "preview"),
    )

    /**
     * As [assertArrivingAtOnce], with a change of the lists on each device, that of [first] reaching the server first.
     */
    private fun assertListsArrivingAtOnce(
        first: Note.() -> Unit,
        second: Note.() -> Unit,
        tags: List<String>,
        systemTags: List<String> = emptyList(),
    ) {
        server.transformsOldChanges = true
        server.pushesChanges = true
        val devices = listOf(deviceWithNote("buy milk today", tags = listOf("work")))
            .let { it + newApp(SecondDevice(context)).apply { logIn(ACCOUNT) } }
        devices[1].waitForNote("buy milk today")

        server.holdsChanges = true
        devices.zip(listOf(first, second)).forEach { (device, change) ->
            device.note(KEY).apply(change).save()
            device.waitForNoteThread("the change is sent") { KEY in device.sentChanges("note") }
        }
        server.sendHeldChanges()
        devices.forEach { it.awaitAgreement() }
        devices[0].awaitAgreement()

        devices.forEach { it.assertLists(tags, systemTags) }
        val changes = changeCount()
        devices.forEach { it.awaitSleep("note") }
        assertEquals(changes, changeCount())
    }

    /**
     * Two devices change the note and both changes are on their way at once, that of [earlier] reaching the server
     * first. Both devices and the server then have [content], and each of [others] in a note of its own.
     */
    private fun assertArrivingAtOnce(
        base: String,
        earlier: String,
        later: String,
        content: String,
        vararg others: String,
    ) {
        server.transformsOldChanges = true
        server.pushesChanges = true
        val first = deviceWithNote(base)
        val second = newApp(SecondDevice(context)).apply {
            logIn(ACCOUNT)
            waitForNote(base)
        }
        val devices = listOf(first, second)

        server.holdsChanges = true
        first.saveAndSend(earlier)
        second.saveAndSend(later)
        server.sendHeldChanges()
        devices.forEach { it.awaitAgreement() }
        // What the second device sends then can reach the first one after that one was found to agree.
        first.awaitAgreement()

        devices.forEach { it.assertNotes(content, *others) }
        val changes = changeCount()
        devices.forEach { it.awaitSleep("note") }
        assertEquals(changes, changeCount())
    }

    private fun SyncedApp.keepsAChangeToSendAgain(): Boolean {
        val writes = ReflectionHelpers.getField<Any>(this, "backgroundWrites")
        return ReflectionHelpers.getField<Map<*, *>>(writes, "resends").isNotEmpty()
    }

    private fun SyncedApp.saveAndSend(content: String) {
        note(KEY).apply { this.content = content }.save()
        waitForNoteThread("the change is sent") { KEY in sentChanges("note") }
    }

    private fun SyncedApp.receiveEditElsewhere(content: String) {
        val change = server.await {
            val data = JSONObject(server.account(ACCOUNT).entitiesOf("note").getValue(KEY).data.toString())
            server.change(server.account(ACCOUNT), "note", KEY, data.put("content", content))
        }
        server.push(server.await { server.account(ACCOUNT) }, "note", change)
    }

    private class ProcessDeath : Error()

    /** A second device, with its own database and preferences. */
    private class SecondDevice(context: Context) : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            super.getSharedPreferences("second-$name", mode)

        override fun openOrCreateDatabase(
            name: String?,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
        ): SQLiteDatabase = super.openOrCreateDatabase("second-$name", mode, factory)

        override fun openOrCreateDatabase(
            name: String?,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
            errorHandler: DatabaseErrorHandler?,
        ): SQLiteDatabase = super.openOrCreateDatabase("second-$name", mode, factory, errorHandler)
    }

    private fun newApp(context: Context) = SyncedApp(context, server).also { apps += it }

    private fun deviceWithNote(
        content: String,
        tags: List<String> = emptyList(),
        systemTags: List<String> = emptyList(),
    ): SyncedApp {
        server.await {
            val data = JSONObject()
                .put("content", content)
                .put("tags", JSONArray(tags))
                .put("systemTags", JSONArray(systemTags))
                .put("deleted", false)
                .put("shareURL", "")
                .put("publishURL", "")
                .put("creationDate", 1_700_000_000)
                .put("modificationDate", 1_700_000_000)
            server.change(server.account(ACCOUNT), "note", KEY, data)
        }
        return newApp(context).apply {
            logIn(ACCOUNT)
            waitForNote(content)
        }
    }

    private fun SyncedApp.waitForNote(content: String) {
        waitUntil("the note is downloaded") {
            channel("note").haveCompleteIndex() && content(notes, KEY) == content
        }
        awaitSleep("note")
    }

    private val SyncedApp.notes: Bucket<Note>
        @Suppress("UNCHECKED_CAST")
        get() = buckets.getValue("note") as Bucket<Note>

    private fun SyncedApp.note(key: String): Note = notes.get(key)

    private fun SyncedApp.otherNotes(): List<Note> = notes.allObjects().use { cursor ->
        buildList {
            while (cursor.moveToNext()) if (cursor.simperiumKey != KEY) add(cursor.getObject())
        }
    }

    /** Disconnects, if need be, and saves [content] as the note list or a widget would. */
    private fun SyncedApp.editOffline(content: String) = changeOffline { this.content = content }

    private fun SyncedApp.changeOffline(change: Note.() -> Unit) {
        disconnect()
        val edited = note(KEY).apply(change)
        val expected = edited.diffableValue.toString()
        edited.save()
        waitUntil("the edit is stored and queued") {
            note(KEY).diffableValue.toString() == expected && queuedChanges("note").any { it.key == KEY }
        }
    }

    private fun changeElsewhere(change: (JSONObject) -> Unit) = server.await {
        val account = server.account(ACCOUNT)
        val data = JSONObject(account.entitiesOf("note").getValue(KEY).data.toString())
        change(data)
        server.change(account, "note", KEY, data)
    }

    private fun editElsewhere(content: String) = changeElsewhere { it.put("content", content) }

    private fun changeCount() = server.await { server.account(ACCOUNT).changesOf("note").size }

    /** Connects again and waits until the changes have gone both ways. */
    private fun SyncedApp.sync(resendUnanswered: Boolean = false) {
        reconnect()
        awaitAgreement(resendUnanswered)
    }

    private fun SyncedApp.awaitAgreement(resendUnanswered: Boolean = false) {
        waitForNoteThread("the app and the server agree") {
            if (resendUnanswered) resendUnanswered()
            val latest = server.await { server.account(ACCOUNT).changeVersion("note") }
            val onServer = server.await {
                server.account(ACCOUNT).entitiesOf("note").mapValues { it.value.data.getString("content") }
            }
            notes.changeVersion == latest && queuedChanges("note").isEmpty() && sentChanges("note").isEmpty() &&
                receivedChanges("note").isEmpty() && onServer == onDevice()
        }
        awaitSleep("note")
    }

    private fun SyncedApp.waitForNoteThread(what: String, condition: () -> Boolean) = waitUntil(what) {
        wakeIfMissed(ReflectionHelpers.getField(channel("note"), "mChangeProcessor"))
        condition()
    }

    private fun SyncedApp.onDevice(): Map<String, String> = notes.allObjects().use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.simperiumKey, cursor.getObject().content) }
    }

    /** The note has [content], and each of [others] is in a note of its own, here and on the server. */
    private fun SyncedApp.assertNotes(content: String, vararg others: String) {
        assertEquals(content, note(KEY).content)
        assertEquals(others.sorted(), otherNotes().map { it.content }.sorted())
    }

    private fun SyncedApp.beforeStoringMergedNote(action: () -> Unit) {
        var isArmed = true
        onStoring { key ->
            if (isArmed && key == KEY && Thread.currentThread().name.startsWith("simperium.processor")) {
                isArmed = false
                action()
            }
        }
    }

    /** Runs [action] before the bucket stores a note, but not before the queue stores one by itself. */
    private fun SyncedApp.onStoring(action: (key: Any?) -> Unit) {
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val watched = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            if (method.name == "save") action(args!![1])
            try {
                method.invoke(store, *args.orEmpty())
            } catch (exception: InvocationTargetException) {
                throw exception.targetException.takeIf { it is BucketObjectMissingException } ?: exception
            }
        }
        ReflectionHelpers.setField(notes, "mStorage", watched)
    }

    companion object {
        private const val KEY = "synced-note"
        private const val ACCOUNT = "me"
        private const val SHOPPING = "Shopping\nbuy milk today"
        private const val BREAD = "Shopping\nbuy bread today"
        private const val EGGS = "Shopping\nbuy eggs today"
        private const val LIST = "milk\neggs\nbread"
        private const val GREEK_MIDDLE = " beta gamma delta"
        private const val GREEK = "alpha$GREEK_MIDDLE epsilon"
        private const val GREEK_BOTH = "ALPHA$GREEK_MIDDLE EPSILON"

        // Longer than the five seconds that a note kept from a clash was once waited for.
        private const val BUSY_POOL_MILLIS = 6_000L
        private const val SLOW_STORE_MILLIS = 500L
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
