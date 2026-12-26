package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.models.retryFailedSaves
import com.automattic.simplenote.models.unsavedKeys
import com.simperium.client.Bucket
import com.simperium.client.Change
import com.simperium.client.Channel
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A full store under Simperium's own client and channels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FullStorageSyncTest {
    private val server = FakeSimperiumServer()
    private var isQueueFull = false
    private lateinit var app: SyncedApp

    @After
    fun stopThreads() {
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

    private fun startWithSyncedNote() {
        server.await {
            server.change(server.account(ACCOUNT), "note", KEY, JSONObject().put("content", "synced"))
        }
        app = SyncedApp(ApplicationProvider.getApplicationContext<Application>(), server, queueFault = ::failing)
        app.logIn(ACCOUNT)
        app.assertSyncedWith(ACCOUNT)
    }

    private fun failing(queue: Channel.Serializer) = object : Channel.Serializer by queue {
        override fun onDequeueChange(change: Change) {
            if (isQueueFull) throw SQLiteFullException("database or disk is full")
            queue.onDequeueChange(change)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun save(content: String) {
        notes().getNewest(KEY).apply { this.content = content }.save()
    }

    private fun serverContent(): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.data?.getString("content")
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val OTHER_ACCOUNT = "other"
        private const val KEY = "typed"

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
