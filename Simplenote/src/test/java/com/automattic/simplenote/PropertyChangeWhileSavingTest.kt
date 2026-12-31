package com.automattic.simplenote

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.widget.Button
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.repositories.NotesRepository
import com.google.android.material.snackbar.Snackbar
import com.simperium.storage.StorageProvider.BucketStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.time.Duration
import kotlin.concurrent.thread

/** Pin, trash and publish while something else stores the note, over the app's own synced bucket. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Simplenote::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PropertyChangeWhileSavingTest {
    private val app = SyncedEditor()
    private val repository: NotesRepository by lazy {
        EntryPointAccessors.fromApplication(app.application, NotesRepositoryEntryPoint::class.java).notesRepository()
    }

    @After
    fun tearDown() = app.destroy()

    @Test
    fun pinningKeepsAChangeThatArrivesAfterItsRead() {
        changeElsewhereDuring { repository.setPinned(listOf(SyncedEditor.KEY), true) }

        assertTrue("pinned on the server", "pinned" in serverSystemTags())
        assertTrue("pinned in the app", app.notes.get(SyncedEditor.KEY).isPinned)
    }

    @Test
    fun trashingKeepsAChangeThatArrivesAfterItsRead() {
        changeElsewhereDuring { repository.setTrashed(listOf(SyncedEditor.KEY), true) }

        assertTrue("in the trash on the server", app.isTrashedOnServer() == true)
        assertTrue("in the trash in the app", app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun publishingKeepsAChangeThatArrivesAfterItsRead() {
        changeElsewhereDuring { repository.setPublished(SyncedEditor.KEY, true) }

        assertTrue("published on the server", "published" in serverSystemTags())
    }

    // The list pins on its own thread while the editor's save is between its read of the note and its store.
    @Test
    fun aPinFromTheListIsNotUndoneByTheSaveOfTheTypingUnderWay() {
        app.open(NOTE, others = listOf("other-note" to "Other"))
        app.type(" Mine.")
        var pin: Thread? = null
        afterNextReadOnTheMainThread {
            pin = thread { runBlocking { repository.setPinned(listOf("other-note", SyncedEditor.KEY), true) } }
            // Time to finish, unless it has to wait for the save.
            pin!!.join(500)
        }

        app.pane().saveNoteNow()
        app.waitUntil("the pin is done") { pin?.isAlive == false }
        app.settle()

        assertEquals("$NOTE Mine.", app.serverContent())
        assertEquals("$NOTE Mine.", app.storedContent())
        assertTrue("the open note is pinned", app.notes.get(SyncedEditor.KEY).isPinned)
        assertTrue("the other note is pinned", app.notes.get("other-note").isPinned)
        assertTrue("pinned on the server", "pinned" in serverSystemTags())
    }

    // The editor puts the flag back if the server doesn't answer, on the note it has held since.
    @Test
    fun aPublishThatGetsNoAnswerDoesNotUndoAPinFromTheList() {
        app.open(NOTE)
        app.disconnect()
        ReflectionHelpers.callInstanceMethod<Unit>(
            app.pane(),
            "setPublishedNote",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        app.waitUntil("the publish is stored") { "published" in storedSystemTags() }
        val pin = thread { runBlocking { repository.setPinned(listOf(SyncedEditor.KEY), true) } }
        app.waitUntil("the note is pinned") { !pin.isAlive && "pinned" in storedSystemTags() }

        app.idleFor(Duration.ofSeconds(25))

        app.waitUntil("the publish is undone") { "published" !in storedSystemTags() }
        assertTrue("still pinned", "pinned" in storedSystemTags())
    }

    @Test
    fun retryOfAPublishFindsTheNotePutBack() = assertRetryFindsTheNotePutBack(isPublish = true)

    @Test
    fun retryOfAnUnpublishFindsTheNotePutBack() = assertRetryFindsTheNotePutBack(isPublish = false)

    // Retry reads the note's tag to know what to put back, should it get no answer either.
    private fun assertRetryFindsTheNotePutBack(isPublish: Boolean) {
        app.open(NOTE)
        if (!isPublish) {
            app.changeNoteElsewhere({ it.put("systemTags", JSONArray().put("published")).put("publishURL", "abc") })
            app.waitUntilReceived()
            app.settle()
        }
        app.disconnect()

        giveTheDeviceANetwork()
        val request = if (isPublish) "publishNote" else "unpublishNote"
        ReflectionHelpers.callInstanceMethod<Unit>(app.pane(), request)
        app.waitUntil("the request is stored") { ("published" in storedSystemTags()) == isPublish }
        app.idle()
        // Nothing the repository has yet to do can have happened by the time Retry is offered.
        app.changesToEditor.isHolding = true
        app.idleFor(Duration.ofSeconds(25))

        val offered = ReflectionHelpers.getField<Snackbar?>(app.pane(), "mPublishResultSnackbar")
        val retry = offered!!.view.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
        assertEquals(app.application.getString(R.string.retry), retry.text.toString())
        assertEquals("tagged as published", !isPublish, "published" in storedSystemTags())
        retry.performClick()

        assertEquals(!isPublish, ReflectionHelpers.getField<Boolean?>(app.pane(), "mPublishRestoreValue"))
        app.changesToEditor.release()
    }

    // Publishing asks for one first.
    private fun giveTheDeviceANetwork() {
        val connectivity = app.application.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
    }

    private fun storedSystemTags(): String = app.notes.let { notes ->
        (notes.getUnstored(SyncedEditor.KEY) ?: notes.get(SyncedEditor.KEY)).getProperty("systemTags").toString()
    }

    private fun changeElsewhereDuring(change: suspend () -> Unit) {
        app.openList(NOTE)
        app.changesToEditor.isHolding = true
        CoroutineScope(Dispatchers.Unconfined).launch { change() }
        var isChanged = false
        app.afterNextRead {
            app.changeElsewhere({ it.replace("Title", "Big title") })
            app.waitUntilReceived()
            isChanged = true
        }
        app.changesToEditor.runNextHeld()
        assertTrue("the change came between", isChanged)
        app.settle()

        val changed = NOTE.replace("Title", "Big title")
        assertEquals("on the server", changed, app.serverContent())
        assertEquals("in the app", changed, app.storedContent())
    }

    private fun serverSystemTags(): String = app.server.await {
        app.server.account("me").entitiesOf("note")[SyncedEditor.KEY]!!.data.getJSONArray("systemTags").toString()
    }

    private fun afterNextReadOnTheMainThread(action: () -> Unit) {
        val store = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        var isArmed = true
        val interfaces = arrayOf<Class<*>>(BucketStore::class.java)
        val watched = Proxy.newProxyInstance(store.javaClass.classLoader, interfaces) { _, method, args ->
            val result = method.invoke(store, *args.orEmpty())
            if (isArmed && method.name == "get" && Looper.getMainLooper().isCurrentThread) {
                isArmed = false
                action()
            }
            result
        }
        ReflectionHelpers.setField(app.notes, "mStorage", watched)
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."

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
