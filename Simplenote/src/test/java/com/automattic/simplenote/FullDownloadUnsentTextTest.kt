package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun theEditEndsUpInANoteWhenTheDownloadedCopyIsWrittenLast() =
        assertInANoteWithWriteHeld("addObject", "updateObject")

    @Test
    fun theEditEndsUpInANoteWhenTheMergeIsWrittenLast() = assertInANoteWithWriteHeld("updateObject", "addObject")

    @Test
    fun theEditEndsUpInANoteWhenTheMergeComesFirst() {
        val app = deviceWithEditChangedElsewhere()
        app.mergeBeforeTheDownloadedCopy()

        app.downloadAgain()

        app.assertKept(TYPED)
        // Not one more of what the merge made.
        assertEquals(1, app.copies().size)
    }

    @Test
    fun oneCopyIsMadeWhenTheMergeReadsBeforeTheSyncedCopyIsStoredAndWritesAfterIt() {
        val app = deviceWithEditChangedElsewhere()
        app.mergeAcrossTheDownloadedCopy()

        app.downloadAgain()

        app.assertKept(TYPED)
        assertEquals(1, app.copies().size)
    }

    @Test
    fun theTextIsKeptWhenTheProcessDiesBetweenTheMergeAndTheDownloadedCopy() {
        val app = deviceWithEditChangedElsewhere()
        val merged = app.holdTheDownloadedCopy()
        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(merged.await(10, TimeUnit.SECONDS))
        app.waitUntil("the merge is stored") { "changed elsewhere" in app.text(KEY) }
        app.kill()
        editElsewhere("changed once more\nline one")

        val restarted = newApp()
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertKept(TYPED)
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
    fun aFirstDownloadAndOneWithNothingUnsentRecordNothing() {
        val keys = List(20) { "note-$it" }
        keys.forEach { addElsewhere(it, "line one", isComplete = it.endsWith("0")) }
        val app = newApp()
        app.countRecords()

        app.logIn(ACCOUNT)
        app.awaitAgreement()
        keys.forEach { editElsewhere("changed elsewhere\nline one", it) }
        app.disconnect()
        app.downloadAgain()

        assertEquals(0, app.count("recorded"))
    }

    @Test
    fun aCopyThatThereIsNoRoomForIsMadeAtALaterStart() {
        val app = deviceWithEditChangedElsewhere()
        app.edit(KEY) { tags = listOf("kept") }
        app.waitUntil("the tag is stored") { app.notes.get(KEY).tags == listOf("kept") && !app.isWriting() }
        app.downloadWithoutRoomForACopy()

        assertEquals("changed elsewhere\nline one", app.text(KEY))
        assertEquals(1, app.count("unsent_texts"))
        app.kill()
        beforeRowWrite = {}
        val restarted = newApp()
        restarted.start()
        restarted.waitUntil("the copy is made") { restarted.copies().size == 1 }
        restarted.awaitAgreement()

        restarted.assertKept("line one\ntyped")
        val copy = restarted.onDevice().keys.single { it != KEY }
        assertEquals(listOf("kept"), restarted.notes.get(copy).tags)
        assertEquals(0, restarted.count("unsent_texts"))
    }

    @Test
    fun aRecordThatStaysAfterItsCopyMakesNoSecondCopy() {
        val app = deviceWithEditChangedElsewhere()
        app.countRecords()
        app.mergeBeforeTheDownloadedCopy()
        // As when the process dies before it is removed.
        app.execSql("CREATE TRIGGER stays BEFORE DELETE ON unsent_texts BEGIN SELECT RAISE(IGNORE); END")

        app.downloadAgain()
        app.kill()
        val restarted = newApp()
        restarted.start()
        restarted.awaitAgreement()

        restarted.assertKept("line one\ntyped")
        assertEquals(1, restarted.copies().size)
        assertEquals(1, restarted.count("unsent_texts"))
    }

    @Test
    fun aRecordGoesWithItsNote() {
        val app = deviceWithEditChangedElsewhere()
        app.downloadWithoutRoomForACopy()
        assertEquals(1, app.count("unsent_texts"))

        app.notes.get(KEY).delete()
        app.waitUntil("the record is gone") { app.count("unsent_texts") == 0 }
    }

    @Test
    fun aLogoutRemovesTheRecords() {
        val app = deviceWithEditChangedElsewhere()
        app.downloadWithoutRoomForACopy()
        assertEquals(1, app.count("unsent_texts"))

        app.logOut()
        beforeRowWrite = {}

        assertEquals(0, app.count("unsent_texts"))
    }

    // The database is kept at the size it has, so that the record of a long text finds no room.
    @Test
    fun withoutRoomForTheRecordTheUserIsToldAtEveryTryAndTheDownloadGoesOnOnceThereIs() {
        val typed = "line one\ntyped " + "long ".repeat(100_000)
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline(typed)
        editElsewhere("changed elsewhere\nline one")
        val synced = app.notes.getGhost(KEY).version
        app.countRecords()
        app.limitPages(app.pragma("page_count"))
        val attempted = CountDownLatch(1)
        app.holdGhostWrite { attempted.countDown() }

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        app.waitUntil("the download is handled") { attempted.count == 0L && !app.isWriting() }

        assertEquals(0, app.count("recorded"))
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
        val downloaded = CountDownLatch(1)
        beforeRowWrite = {
            when {
                writer() == "addObject" -> downloaded.countDown()
                writer() == null && it.simperiumKey == KEY && it.content == "line one\ntyped again" ->
                    release.await(10, TimeUnit.SECONDS)
            }
        }
        app.edit(KEY) { content = "line one\ntyped again" }

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        assertTrue(downloaded.await(10, TimeUnit.SECONDS))
        release.countDown()
        app.awaitAgreement()

        app.assertKept("typed again")
    }

    @Test
    fun theTextOfATrashedNoteIsCopiedOutsideTheTrash() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.edit(KEY) { isDeleted = true }
        app.editOffline("line one\ntyped")
        editElsewhere("changed elsewhere\nline one")
        app.mergeBeforeTheDownloadedCopy()

        app.downloadAgain()

        app.assertKept("line one\ntyped")
        val copy = app.onDevice().keys.single { it != KEY }
        assertFalse(app.notes.get(copy).isDeleted)
    }

    @Test
    fun emptiedAndBlankTextGetsNoCopy() {
        val app = deviceWith(KEY)
        app.disconnect()
        app.editOffline(" \n ")
        editElsewhere("changed elsewhere\nline one")
        app.countRecords()

        app.downloadAndStore()

        assertEquals(0, app.count("recorded"))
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

    private fun assertInANoteWithWriteHeld(held: String, first: String) {
        val app = deviceWithEditChangedElsewhere()
        val written = CountDownLatch(1).also { releases += it }
        beforeRowWrite = {
            when (writer()) {
                held -> written.await(5, TimeUnit.SECONDS)
                first -> written.countDown()
            }
        }

        app.notes.setChangeVersion(TOO_OLD)
        app.reconnect()
        // Not until the merge has written: it writes nothing if it comes before the synced copy is stored.
        app.waitUntil("the download is done") {
            app.notes.changeVersion != TOO_OLD && !app.isWriting() &&
                app.queuedChanges("note").isEmpty() && app.sentChanges("note").isEmpty()
        }

        app.assertKept(TYPED)
        assertNotEquals(TOO_OLD, app.notes.changeVersion)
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

    /** The merge reads the note, then the download stores the synced copy, then the merge writes, then the download. */
    private fun SyncedApp.mergeAcrossTheDownloadedCopy() {
        val read = CountDownLatch(1).also { releases += it }
        val stored = CountDownLatch(1).also { releases += it }
        val merged = CountDownLatch(1).also { releases += it }
        holdGhostWrite(after = { stored.countDown() }) { read.await(5, TimeUnit.SECONDS) }
        val rows = ReflectionHelpers.getField<BucketStore<Note>>(notes, "mStorage")
        ReflectionHelpers.setField(
            notes,
            "mStorage",
            object : BucketStore<Note> by rows {
                override fun save(item: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                    val writer = writer()
                    if (writer == "updateObject") {
                        read.countDown()
                        stored.await(5, TimeUnit.SECONDS)
                    }
                    if (writer == "addObject") merged.await(5, TimeUnit.SECONDS)
                    rows.save(item, key, json, indexes)
                    if (writer == "updateObject") merged.countDown()
                }
            },
        )
    }

    private fun SyncedApp.holdGhostWrite(after: () -> Unit = {}, hold: () -> Unit) {
        val ghosts = ReflectionHelpers.getField<GhostStorageProvider>(notes, "mGhostStore")
        val proxy = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GhostStorageProvider::class.java)) {
                _, method, args ->
            val stack = Throwable().stackTrace
            val isDownloadedCopy = method.name == "saveGhost" && writer(stack) == null &&
                stack.any { it.className.startsWith(Bucket::class.java.name + "$") }
            if (isDownloadedCopy) hold()
            try {
                method.invoke(ghosts, *(args ?: emptyArray())).also { if (isDownloadedCopy) after() }
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
        ReflectionHelpers.setField(notes, "mGhostStore", proxy)
    }

    private fun SyncedApp.downloadWithoutRoomForACopy() {
        val refused = CountDownLatch(1)
        mergeBeforeTheDownloadedCopy()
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

    /** Counts each record that is added, which is gone again once the download is over. */
    private fun SyncedApp.countRecords() {
        UnsentTexts(database).ids()
        execSql("CREATE TABLE recorded (one INTEGER)")
        execSql("CREATE TRIGGER counted AFTER INSERT ON unsent_texts BEGIN INSERT INTO recorded VALUES (1); END")
    }

    private fun SyncedApp.count(table: String): Int = database.rawQuery("SELECT COUNT(*) FROM $table", null).use {
        it.moveToFirst()
        it.getInt(0)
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

    private fun newApp() = SyncedApp(context, server, storeFault = { watched(it) }).also { apps += it }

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

    /**
     * As [downloadAgain], without waiting for the app and the server to agree. Simperium's merge can leave a note that
     * has no record ahead of the server, with nothing waiting to be sent.
     */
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
