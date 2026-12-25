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
 * words have to stay when the app connects again.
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
        app.waitUntil("the removal is received") { app.content(app.notes, KEY) == null }
        app.awaitSleep("note")

        // The merge has no part in a removal, and must not bring the note back.
        assertEquals(null, app.content(app.notes, KEY))
    }

    @Test
    fun theNewNoteKeepsTheTagsAndMarkdownOfTheOldOne() {
        val app = deviceWithNote("buy milk today", tags = listOf("home", "friend@example.com"), isMarkdown = true)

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
        restarted.sync()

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
        isMarkdown: Boolean = false,
    ): SyncedApp {
        server.await {
            val data = JSONObject()
                .put("content", content)
                .put("tags", JSONArray(tags))
                .put("systemTags", JSONArray(if (isMarkdown) listOf("markdown") else emptyList()))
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
    private fun SyncedApp.editOffline(content: String) {
        disconnect()
        note(KEY).apply { this.content = content }.save()
        waitUntil("the edit is stored and queued") {
            content(notes, KEY) == content && queuedChanges("note").any { it.key == KEY }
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
    private fun SyncedApp.sync() {
        reconnect()
        waitUntil("the app and the server agree") {
            val latest = server.await { server.account(ACCOUNT).changeVersion("note") }
            val onServer = server.await {
                server.account(ACCOUNT).entitiesOf("note").mapValues { it.value.data.getString("content") }
            }
            notes.changeVersion == latest && queuedChanges("note").isEmpty() && sentChanges("note").isEmpty() &&
                receivedChanges("note").isEmpty() && onServer == onDevice()
        }
        awaitSleep("note")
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
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        var isArmed = true
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val watched = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val isMergedNote = method.name == "save" && args!![1] == KEY &&
                Thread.currentThread().name.startsWith("simperium.processor")
            if (isArmed && isMergedNote) {
                isArmed = false
                action()
            }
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
