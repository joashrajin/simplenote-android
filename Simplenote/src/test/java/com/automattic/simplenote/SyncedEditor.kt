package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getAllUnstored
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.google.android.material.navigation.NavigationView
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.storage.StorageProvider.BucketStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Runs what it is handed on [Dispatchers.IO], or keeps it while [isHolding] until [release]. */
class HoldableDispatcher : CoroutineDispatcher() {
    @Volatile
    var isHolding = false

    private val held = ConcurrentLinkedQueue<Runnable>()

    val heldCount get() = held.size

    private val runningHeld = ThreadLocal<Boolean>()

    /** Whether the calling thread is running something that was held here. */
    val isRunningHeld get() = runningHeld.get() == true

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (isHolding) held.add(marked(block)) else Dispatchers.IO.dispatch(context, block)
    }

    private fun marked(block: Runnable) = Runnable {
        runningHeld.set(true)
        try {
            block.run()
        } finally {
            runningHeld.remove()
        }
    }

    /** Runs what is held here, on the calling thread. */
    fun runHeld() {
        while (true) (held.poll() ?: return).run()
    }

    fun runNextHeld() {
        held.poll()?.run()
    }

    fun release() {
        isHolding = false
        while (true) Dispatchers.IO.dispatch(EmptyCoroutineContext, held.poll() ?: return)
    }
}

/**
 * The phone editor on the app's own bucket, which Simperium's client syncs with a [FakeSimperiumServer]. Changes of
 * other devices are made on the server and delivered to the client. The main looper only runs when told to.
 */
class SyncedEditor {
    val server = FakeSimperiumServer()

    /** Holds back what the editor hears of the bucket, so that it can't show a change. */
    val changesToEditor = HoldableDispatcher()

    lateinit var application: Simplenote
    lateinit var controller: ActivityController<out AppCompatActivity>
    private lateinit var sockets: WebSocketManager
    private var isDestroyed = false

    val notes: Bucket<Note> get() = application.mBuckets.notes
    val screen: AppCompatActivity get() = controller.get()
    val activity: NoteEditorActivity get() = screen as NoteEditorActivity

    fun open(
        content: String,
        tags: List<String> = emptyList(),
        isTrashed: Boolean = false,
        others: List<Pair<String, String>> = emptyList(),
        extras: Intent.() -> Unit = {},
    ) {
        download(content, tags, isTrashed, others)

        val intent = Intent(application, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, KEY)
            .apply(extras)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntilShown()
    }

    /**
     * The note list on the trash, with the note in the pane beside it; [others] are older notes in the trash. Only for
     * a test configured as a large screen in landscape.
     */
    fun openTrashInTwoPanes(content: String, vararg others: Pair<String, String>) {
        download(content, isTrashed = true, others = others.toList())

        val list = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controller = list
        waitUntilSynced()
        list.get().findViewById<NavigationView>(R.id.navigation_view)
            .menu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        waitUntilShown()
    }

    /** The note list with the note first, and [others] below it. */
    fun openList(content: String, vararg others: Pair<String, String>) {
        download(content, others = others.toList())
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntilSynced()
    }

    private fun waitUntilShown() {
        waitUntil("the editor shows the note") {
            (editor().text.isNotEmpty() || editor().heldText != null) &&
                !ReflectionHelpers.getField<Boolean>(pane(), "mIsLoadingNote")
        }
        waitUntilSynced()
    }

    private fun download(
        content: String,
        tags: List<String> = emptyList(),
        isTrashed: Boolean = false,
        others: List<Pair<String, String>> = emptyList(),
    ) {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val provider = ReflectionHelpers.getField<ChannelProvider>(application.mSimperium, "mChannelProvider")
        sockets = ReflectionHelpers.getField(provider, "\$\$delegate_0")
        val accounts = AccountStreams.accountRepository(application)
        val writes = ReflectionHelpers.getField<BackgroundWrites>(accounts, "backgroundWrites")
        ReflectionHelpers.setField(sockets, "mConnectionProvider", writes.guardSockets(server))
        ReflectionHelpers.setField(repository(), "ioDispatcher", changesToEditor)

        server.await {
            val now = System.currentTimeMillis() / 1000
            (listOf(KEY to content) + others).forEachIndexed { age, (key, text) ->
                val data = JSONObject()
                    .put("content", text)
                    .put("tags", JSONArray(tags))
                    .put("systemTags", JSONArray())
                    .put("deleted", isTrashed)
                    .put("shareURL", "")
                    .put("publishURL", "")
                    .put("creationDate", now - age)
                    .put("modificationDate", now - age)
                server.change(server.account(ACCOUNT), "note", key, data)
            }
        }
        AccountStreams.logInWithToken(accounts, ACCOUNT, ACCOUNT)
        with(application.mBuckets) { listOf(notes, this.tags, preferences, account) }.forEach { it.start() }
        waitUntil("the note is downloaded") {
            channel().haveCompleteIndex() && storedContent() == content && notes.count() == others.size + 1
        }
    }

    private fun repository(): Any = EntryPointAccessors.fromApplication(
        application,
        NotesRepositoryEntryPoint::class.java
    ).notesRepository()

    fun pane(): NoteEditorFragment = screen.supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>().single()

    fun editor(): SimplenoteEditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    fun text(): String = editor().plainTextContent

    fun storedContent(): String? = runCatching { notes.get(KEY).content }.getOrNull()

    fun serverContent(key: String = KEY): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[key]?.data?.getString("content")
    }

    fun isTrashedOnServer(): Boolean? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.data?.getBoolean("deleted")
    }

    /** The notes that the server was told to delete for good. */
    fun serverRemovals(): List<String> = server.await {
        server.account(ACCOUNT).changesOf("note").filter { it.getString("o") == "-" }.map { it.getString("id") }
    }

    fun serverTags(): List<String> = server.await {
        val tags = server.account(ACCOUNT).entitiesOf("note")[KEY]!!.data.getJSONArray("tags")
        List(tags.length()) { tags.getString(it) }
    }

    /** The text of every other note that the app has. */
    fun otherNotes(): List<String> = notes.allObjects().use { cursor ->
        buildList {
            while (cursor.moveToNext()) if (cursor.simperiumKey != KEY) add(cursor.getObject().content)
        }
    }

    /** Types [typed] in front of [before], or at the end. */
    fun type(typed: String, before: String? = null) {
        val editable = editor().text!!
        val position = if (before == null) editable.length else editable.indexOf(before)
        check(position >= 0) { "no \"$before\" in \"$editable\"" }
        editor().requestFocus()
        editor().setSelection(position)
        editable.insert(position, typed)
    }

    /** Types [typed] at [position]. */
    fun typeAt(position: Int, typed: String) {
        editor().requestFocus()
        editor().setSelection(position)
        editor().text!!.insert(position, typed)
    }

    /**
     * Another device makes [edits], one change each, and all of them arrive in one message. The server has them when
     * this returns, and the client once [waitUntilReceived] does.
     */
    fun changeElsewhere(vararg edits: (String) -> String) = changeNoteElsewhere(
        *edits.map { edit ->
            val change: (JSONObject) -> Unit = { it.put("content", edit(it.getString("content"))) }
            change
        }.toTypedArray()
    )

    /** As [changeElsewhere], with each change made to all the note's properties. */
    fun changeNoteElsewhere(vararg changes: (JSONObject) -> Unit) = server.onThread {
        val account = server.account(ACCOUNT)
        val made = changes.map { change ->
            val data = JSONObject(account.entitiesOf("note")[KEY]!!.data.toString())
            change(data)
            server.change(account, "note", KEY, data)
        }
        server.socket.receive("note", "c:" + JSONArray(made))
    }

    /** As the server can around a reconnect: the change that [edit] makes on another device arrives twice. */
    fun changeElsewhereAndSendItTwice(edit: (String) -> String) = server.onThread {
        val account = server.account(ACCOUNT)
        val data = JSONObject(account.entitiesOf("note")[KEY]!!.data.toString())
        data.put("content", edit(data.getString("content")))
        val change = server.change(account, "note", KEY, data)
        server.socket.receive("note", "c:" + JSONArray(listOf(change, change)))
    }

    /**
     * Makes [edit] on another device and stops once the bucket has stored it merged, before the editor hears that it
     * has: what the main thread does next can come between the two.
     */
    fun changeElsewhereUpToTheStore(edit: (String) -> String) {
        val expected = edit(serverContent()!!)
        changeElsewhere(edit)
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!(storedContent() == expected && !isChangeThreadAsleep() && isChangeThreadWaitingForMain())) {
            check(System.currentTimeMillis() < deadline) { "Timed out before the change was stored" }
            if (storedContent() != expected && isChangeThreadWaitingForMain()) {
                shadowOf(Looper.getMainLooper()).runOneTask()
            }
            Thread.sleep(20)
        }
    }

    /** After [changeElsewhereUpToTheMerge], lets the editor hear of it, and stops with what that posted not run. */
    fun finishChangeElsewhere() {
        while (ReflectionHelpers.getField<Any?>(pane(), "mMerge") != null) {
            shadowOf(Looper.getMainLooper()).runOneTask()
        }
    }

    /** Makes [edit] on another device and stops once the editor's text has gone into it, before anything else. */
    fun changeElsewhereUpToTheMerge(edit: (String) -> String) {
        changeElsewhere(edit)
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        var isHandedOver = false
        while (!(isHandedOver && isChangeThreadWaitingForMain())) {
            check(System.currentTimeMillis() < deadline) { "Timed out before the change was merged" }
            if (!isHandedOver && isChangeThreadWaitingForMain()) {
                shadowOf(Looper.getMainLooper()).runOneTask()
            }
            isHandedOver = ReflectionHelpers.getField<Any?>(pane(), "mMerge") != null
            Thread.sleep(20)
        }
    }

    private fun isChangeThreadWaitingForMain(): Boolean = changeThread()?.let { thread ->
        thread.state == Thread.State.WAITING && thread.stackTrace.any { it.className == FutureTask::class.java.name }
    } == true

    fun deleteElsewhere() = server.onThread {
        val change = server.change(server.account(ACCOUNT), "note", KEY, null)
        server.socket.receive("note", "c:" + JSONArray(listOf(change)))
    }

    /** Drops the connection until [reconnect]. Simperium itself would try again after three seconds. */
    fun disconnect() = server.await {
        server.socket.disconnect()
        ReflectionHelpers.callInstanceMethod<Unit>(sockets, "cancelReconnect")
    }

    fun reconnect() = sockets.connect()

    /** Another device changes the note; the app gets the change once it connects again. */
    fun changeWhileDisconnected(change: (JSONObject) -> Unit) = server.await {
        val account = server.account(ACCOUNT)
        val data = JSONObject(account.entitiesOf("note")[KEY]!!.data.toString())
        change(data)
        server.change(account, "note", KEY, data)
    }

    /** Until the client has merged every change that the server has. */
    fun waitUntilReceived() {
        // Asked without blocking: the server's thread may be waiting for the change thread, which waits for this one.
        // Asked again until it matches, as the app can send changes of its own meanwhile.
        fun askVersion() = FutureTask { server.account(ACCOUNT).changeVersion("note") }.also { asked ->
            server.onThread { asked.run() }
        }

        var version = askVersion()
        waitUntil("the changes are received") {
            val isReceived = version.isDone && notes.changeVersion == version.get() && isChangeThreadAsleep()
            if (!isReceived && version.isDone) version = askVersion()
            isReceived
        }
    }

    /** Until a change is sent and the change thread sleeps again: Simperium can miss what arrives as it does. */
    fun waitUntilSent() = waitUntil("the change is sent") {
        ReflectionHelpers.getField<Map<Any, Any>>(changeProcessor(), "mPendingChanges").isNotEmpty() &&
            isChangeThreadAsleep()
    }

    /** Lets everything run: the editor hears of changes, autosaves and sends, and the server answers. */
    fun settle() {
        changesToEditor.release()
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            waitUntilSynced()
        }
    }

    private fun waitUntilSynced() {
        var quietSince = 0L
        waitUntil("everything is synced") {
            val now = System.nanoTime()
            if (!isQuiet()) quietSince = 0L else if (quietSince == 0L) quietSince = now
            quietSince != 0L && now - quietSince > QUIET_NANOS
        }
    }

    private fun isQuiet(): Boolean {
        val processor = changeProcessor()
        val isQueueEmpty = listOf("mRemoteQueue", "mLocalQueue").all {
            ReflectionHelpers.getField<Collection<Any>>(processor, it).isEmpty()
        }
        wakeIfMissed(processor)
        return isQueueEmpty && ReflectionHelpers.getField<Map<Any, Any>>(processor, "mPendingChanges").isEmpty() &&
            notes.getAllUnstored().isEmpty() && isChangeThreadAsleep()
    }

    fun channel(): Channel = ReflectionHelpers.getField<Map<Int, Channel>>(sockets, "mChannels")
        .values.single { it.bucketName == "note" }

    private fun changeProcessor(): Any = ReflectionHelpers.getField(channel(), "mChangeProcessor")

    private fun changeThread(): Thread? = ReflectionHelpers.getField(changeProcessor(), "mThread")

    private fun isChangeThreadAsleep(): Boolean = changeThread()?.isAsleepInChangeProcessor() ?: true

    /** Runs [action] once, right after something [changesToEditor] held next reads the note from its database. */
    fun afterNextRead(action: () -> Unit) {
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        var isArmed = true
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val watched = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val result = method.invoke(store, *args.orEmpty())
            // Simperium and the editor also read the note by themselves, on other threads and at other times.
            if (isArmed && method.name == "get" && changesToEditor.isRunningHeld) {
                isArmed = false
                action()
            }
            result
        }
        ReflectionHelpers.setField(notes, "mStorage", watched)
    }

    /** Keeps the bucket from storing a change from another device, until the returned function runs. */
    fun holdStoresOfChanges(): () -> Unit {
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        val released = CountDownLatch(1)
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val held = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            if (method.name == "save" && Thread.currentThread() == changeThread()) released.await()
            method.invoke(store, *args.orEmpty())
        }
        ReflectionHelpers.setField(notes, "mStorage", held)
        return { released.countDown() }
    }

    /** Keeps the bucket from deleting rows, until the returned function runs. */
    fun holdRowDeletes(): () -> Unit {
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        val released = CountDownLatch(1)
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val held = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            if (method.name == "delete") released.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            method.invoke(store, *args.orEmpty())
        }
        ReflectionHelpers.setField(notes, "mStorage", held)
        return { released.countDown() }
    }

    /** For what must be seen before the main looper runs what was posted to it. */
    fun waitWithoutTheMainThread(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting until $what" }
            Thread.sleep(10)
        }
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    fun idleFor(duration: Duration) = shadowOf(Looper.getMainLooper()).idleFor(duration)

    fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    fun destroy() {
        if (!isDestroyed) {
            isDestroyed = true
            controller.pause().stop().destroy()
        }
    }

    fun close() {
        changesToEditor.release()
        if (::controller.isInitialized) runCatching { destroy() }
        idle()
        runCatching {
            waitUntil("the change thread is done") { isChangeThreadAsleep() }
        }
        val threads = listOfNotNull(runCatching { changeThread() }.getOrNull())
        if (::sockets.isInitialized) sockets.disconnect()
        threads.forEach {
            it.interrupt()
            it.join(5_000)
        }
        server.stop()
    }

    companion object {
        const val KEY = "synced-note"
        private const val ACCOUNT = "me"
        private const val SETTLE_ROUNDS = 3
        private const val TIMEOUT_MILLIS = 10_000L
        private const val QUIET_NANOS = 150_000_000L
    }
}
