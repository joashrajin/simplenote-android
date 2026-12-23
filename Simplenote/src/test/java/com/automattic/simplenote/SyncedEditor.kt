package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getAllUnstored
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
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

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (isHolding) held.add(block) else Dispatchers.IO.dispatch(context, block)
    }

    /** Runs what is held here, on the calling thread. */
    fun runHeld() {
        while (true) (held.poll() ?: return).run()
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
    lateinit var controller: ActivityController<NoteEditorActivity>
    private lateinit var sockets: WebSocketManager
    private var isDestroyed = false
    @Volatile
    private var releaseMergePause: (() -> Unit)? = null

    val notes: Bucket<Note> get() = application.mBuckets.notes
    val activity: NoteEditorActivity get() = controller.get()

    fun open(content: String, tags: List<String> = emptyList()) {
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
            val data = JSONObject()
                .put("content", content)
                .put("tags", JSONArray(tags))
                .put("systemTags", JSONArray())
                .put("deleted", false)
                .put("shareURL", "")
                .put("publishURL", "")
                .put("creationDate", now)
                .put("modificationDate", now)
            server.change(server.account(ACCOUNT), "note", KEY, data)
        }
        AccountStreams.logInWithToken(accounts, ACCOUNT, ACCOUNT)
        with(application.mBuckets) { listOf(notes, this.tags, preferences, account) }.forEach { it.start() }
        waitUntil("the note is downloaded") { channel().haveCompleteIndex() && storedContent() == content }

        val intent = Intent(application, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") {
            editor().text.toString().isNotEmpty() && !ReflectionHelpers.getField<Boolean>(pane(), "mIsLoadingNote")
        }
        waitUntilSynced()
    }

    private fun repository(): Any = EntryPointAccessors.fromApplication(
        application,
        NotesRepositoryEntryPoint::class.java
    ).notesRepository()

    fun pane(): NoteEditorFragment = activity.supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>().single()

    fun editor(): SimplenoteEditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    fun text(): String = editor().plainTextContent

    fun storedContent(): String? = runCatching { notes.get(KEY).content }.getOrNull()

    fun serverContent(): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.data?.getString("content")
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

    /**
     * Makes [edit] on another device and stops once the bucket has stored it merged, before the editor hears that it
     * has: what the main thread does next can come between the two.
     */
    fun changeElsewhereUpToTheStore(edit: (String) -> String) {
        val expected = edit(serverContent()!!)
        val arrived = pauseBeforeFinishMerge()
        changeElsewhere(edit)
        check(arrived.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) { "Timed out before the change was stored" }
        check(storedContent() == expected) { "Expected stored content \"$expected\" but was \"${storedContent()}\"" }
    }

    /** After [changeElsewhereUpToTheMerge], lets the editor hear of it and runs the resulting main-thread UI work. */
    fun finishChangeElsewhere() {
        releaseMergePause?.invoke()
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (ReflectionHelpers.getField<Any?>(pane(), "mMerge") != null) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for finishMerge" }
            Thread.sleep(10)
        }
        idle()
    }

    /** Makes [edit] on another device and stops once the editor's text has gone into it, before anything else. */
    fun changeElsewhereUpToTheMerge(edit: (String) -> String) {
        val arrived = pauseBeforeFinishMerge()
        changeElsewhere(edit)
        check(arrived.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) { "Timed out before the change was merged" }
        check(ReflectionHelpers.getField<Any?>(pane(), "mMerge") != null) { "Expected active merge before finishMerge" }
    }

    private fun pauseBeforeFinishMerge(): CountDownLatch {
        releaseMergePause?.invoke()
        val fragment = pane()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val gate = object : Bucket.OnNetworkChangeListener<Note> {
            override fun onNetworkChange(bucket: Bucket<Note>?, type: Bucket.ChangeType?, key: String?) {
                if (type == Bucket.ChangeType.MODIFY && key == KEY) {
                    arrived.countDown()
                    release.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                }
                fragment.onNetworkChange(bucket, type, key)
            }
        }
        notes.removeOnNetworkChangeListener(fragment)
        notes.addOnNetworkChangeListener(gate)
        releaseMergePause = {
            releaseMergePause = null
            notes.removeOnNetworkChangeListener(gate)
            if (fragment.isAdded || ReflectionHelpers.getField<Any?>(fragment, "mMerge") != null) {
                notes.addOnNetworkChangeListener(fragment)
            }
            release.countDown()
        }
        return arrived
    }

    fun deleteElsewhere() = server.onThread {
        val change = server.change(server.account(ACCOUNT), "note", KEY, null)
        server.socket.receive("note", "c:" + JSONArray(listOf(change)))
    }

    /** Until the client has merged every change that the server has. */
    fun waitUntilReceived() {
        releaseMergePause?.invoke()
        // Asked without blocking: the server's thread may be waiting for the change thread.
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

    /** Lets everything run: the editor hears of changes, autosaves and sends, and the server answers. */
    fun settle() {
        releaseMergePause?.invoke()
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
        return isQueueEmpty && ReflectionHelpers.getField<Map<Any, Any>>(processor, "mPendingChanges").isEmpty() &&
            notes.getAllUnstored().isEmpty() && isChangeThreadAsleep()
    }

    fun channel(): Channel = ReflectionHelpers.getField<Map<Int, Channel>>(sockets, "mChannels")
        .values.single { it.bucketName == "note" }

    private fun changeProcessor(): Any = ReflectionHelpers.getField(channel(), "mChangeProcessor")

    private fun changeThread(): Thread? = ReflectionHelpers.getField(changeProcessor(), "mThread")

    private fun isChangeThreadAsleep(): Boolean {
        val thread = changeThread() ?: return true
        return releaseMergePause == null && thread.state == Thread.State.WAITING
    }

    /** Runs [action] once, right after the app next reads the note from its database. */
    fun afterNextRead(action: () -> Unit) {
        val store = ReflectionHelpers.getField<Any>(notes, "mStorage")
        var isArmed = true
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val watched = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val result = method.invoke(store, *args.orEmpty())
            if (isArmed && method.name == "get") {
                isArmed = false
                action()
            }
            result
        }
        ReflectionHelpers.setField(notes, "mStorage", watched)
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
        releaseMergePause?.invoke()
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
