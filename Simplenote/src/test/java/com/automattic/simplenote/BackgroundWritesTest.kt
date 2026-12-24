package com.automattic.simplenote

import android.app.Application
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.models.hasUnstoredChanges
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Logging out over Simperium's own bucket, while the bucket's pool still holds writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackgroundWritesTest {
    private val backgroundWrites = BackgroundWrites()
    private val fixture = NotesBucketFixture(backgroundWrites = backgroundWrites)
    private val bucket = fixture.bucket
    private lateinit var logoutThread: Thread

    @Test
    fun aSaveStillWaitingAtTheLogoutIsNotStoredSentOrReported() {
        fixture.addSyncedNote(KEY, "synced")
        val reported = ArrayList<String>()
        bucket.addOnSaveObjectListener { _, note -> reported.add(note.content) }
        save("typed")
        clearInvocations(fixture.channel)

        logOut()
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
        assertEquals(emptyList<String>(), reported)
        verify(fixture.channel, never()).queueLocalChange(any())
    }

    @Test
    fun aSaveMadeWhileTheBucketIsBeingEmptiedIsNotStored() {
        fixture.addSyncedNote(KEY, "synced")
        val note = bucket.get(KEY).apply { content = "typed" }

        backgroundWrites.discardDuring {
            bucket.reset()
            note.save()
        }
        fixture.pool.runAll()

        assertTrue(fixture.store.rows.isEmpty())
        assertNull(bucket.getUnstored(KEY))
        assertFalse(bucket.hasUnstoredChanges())
        fixture.addSyncedNote(KEY, "synced")
        save("after the login")
        fixture.pool.runAll()
        assertEquals("after the login", fixture.storedContent(KEY))
    }

    @Test
    fun aTaskThatStartsDuringTheLogoutWaitsForItAndWritesNothing() {
        val isDone = CountDownLatch(1)
        lateinit var taskThread: Thread
        val executor = backgroundWrites.guard { task -> taskThread = thread { task.run() } }
        val store = backgroundWrites.guard(fixture.store)
        val note = Note(KEY)

        backgroundWrites.discardDuring {
            executor.execute {
                try {
                    store.save(note, KEY, note.properties.toString(), emptyList())
                } finally {
                    isDone.countDown()
                }
            }
            val deadline = System.currentTimeMillis() + 5_000
            while (taskThread.state != Thread.State.WAITING) {
                assertTrue("The write didn't wait", taskThread.isAlive && System.currentTimeMillis() < deadline)
                Thread.sleep(5)
            }
        }

        assertTrue(isDone.await(5, TimeUnit.SECONDS))
        assertTrue(fixture.store.rows.isEmpty())
    }

    // It had stored its note just before the logout, and is about to queue the change.
    @Test
    fun aTaskThatALogoutOvertakesLeavesTheQueueToTheNextLogin() {
        val tasks = ArrayList<Runnable>()
        val executor = backgroundWrites.guard(Executor(tasks::add))
        val queue = mock<Channel.Serializer>()
        val guardedQueue = backgroundWrites.guardQueue(queue)
        val nextLoginsChange = Change(Change.OPERATION_MODIFY, bucket.name, KEY)
        executor.execute { guardedQueue.onDequeueChange(nextLoginsChange) }
        executor.execute { guardedQueue.onQueueChange(Change(Change.OPERATION_MODIFY, bucket.name, KEY)) }

        logOut()
        guardedQueue.onQueueChange(nextLoginsChange)
        tasks.forEach(Runnable::run)

        verify(queue).onQueueChange(nextLoginsChange)
        verifyNoMoreInteractions(queue)
    }

    @Test
    fun anOldChangeThatSimperiumThinksItSentIsAnsweredHere() {
        val simperiumChannel = mock<Channel>()
        guardedChannel(simperiumChannel)
        val queue = mock<Channel.Serializer>()
        val guardedQueue = backgroundWrites.guardQueue(queue)
        val change = Change(Change.OPERATION_MODIFY, bucket.name, KEY)
        guardedQueue.onQueueChange(change)

        guardedQueue.onSendChange(change)
        verify(queue).onSendChange(change)
        verify(simperiumChannel, never()).receiveMessage(any())
        logOut()
        guardedQueue.onSendChange(change)

        verify(queue).onSendChange(change)
        val answer = """{"clientid":"","id":"$KEY","ccids":["${change.changeId}"],"error":409}"""
        verify(simperiumChannel).receiveMessage("c:[$answer]")
    }

    // The bucket's thread is still at what came before the logout. It looks a note up to change it or to send a change.
    @Test
    fun onlyWhatSimperiumDroppedIsQueuedAgainAtTheNextLogin() {
        val simperiumChannel = mock<Channel>()
        guardedChannel(simperiumChannel)
        val guardedQueue = backgroundWrites.guardQueue(mock())
        val ghosts = backgroundWrites.guard(fixture.ghosts)
        val modify = Change(Change.OPERATION_MODIFY, bucket.name, KEY)

        for (isLookedUpToSend in listOf(true, false)) {
            logOut()
            fixture.addSyncedNote(KEY, "synced")
            guardedQueue.onQueueChange(modify)
            guardedQueue.onQueueChange(Change(Change.OPERATION_REMOVE, bucket.name, KEY))
            clearInvocations(simperiumChannel)

            thread(name = "simperium.processor.${bucket.name}") {
                ghosts.getGhost(bucket, KEY)
                if (isLookedUpToSend) guardedQueue.onSendChange(modify)
                // The marker of the login.
                runCatching { ghosts.getGhost(bucket, if (isLookedUpToSend) "login/1" else "login/2") }
            }.join(5_000)

            verify(simperiumChannel, times(if (isLookedUpToSend) 0 else 1)).queueLocalDeletion(any())
        }
    }

    @Test
    fun aDeleteStillWaitingAtTheLogoutIsNotSent() {
        val tasks = ArrayList<Runnable>()
        val executor = backgroundWrites.guard(Executor(tasks::add))
        val channel = guardedChannel(fixture.channel)
        executor.execute { channel.queueLocalDeletion(Note(KEY)) }

        logOut()
        tasks.forEach(Runnable::run)

        verify(fixture.channel, never()).queueLocalDeletion(any())
    }

    @Test
    fun aChangeFromTheServerDuringTheLogoutIsDiscardedWithoutWaitingForIt() {
        val ghosts = backgroundWrites.guard(fixture.ghosts)
        fixture.addSyncedNote(KEY, "synced")
        ghosts.setChangeVersion(bucket, "cv")
        var hasVersion = true

        backgroundWrites.discardDuring {
            val changeThread = thread(name = "simperium.processor.${bucket.name}") {
                hasVersion = ghosts.hasChangeVersion(bucket)
                ghosts.saveGhost(bucket, Ghost("other"))
                ghosts.setChangeVersion(bucket, "later cv")
                ghosts.deleteGhost(bucket, KEY)
            }
            changeThread.join(5_000)
            assertFalse("It waits", changeThread.isAlive)
        }

        assertFalse(hasVersion)
        assertFalse(ghosts.hasGhost(bucket, "other"))
        assertTrue(ghosts.hasGhost(bucket, KEY))
        assertEquals("cv", ghosts.getChangeVersion(bucket))
    }

    @Test
    fun aNoteDownloadThatIsDiscardedDoesNotStopTheNextLoginFromSyncing() {
        val serializer = mock<Channel.Serializer> { on { restore(any()) } doReturn Channel.SerializedQueue() }
        val channel = Channel(fixture.pool, "app", "session", bucket, serializer, mock())
        bucket.setChannel(channel)
        downloadTheNote(channel)

        logOut()
        fixture.pool.runAll()
        assertTrue(fixture.store.rows.isEmpty())
        // With a version, the next login asks only for later changes.
        assertNull(fixture.ghosts.getChangeVersion(bucket))

        channel.onDisconnect()
        downloadTheNote(channel)
        fixture.pool.runAll()

        assertEquals("downloaded", fixture.storedContent(KEY))
        assertTrue(channel.haveCompleteIndex())
        assertEquals("cv", fixture.ghosts.getChangeVersion(bucket))
    }

    @Test
    fun aNoteDownloadCutOffHalfwayDoesNotStopTheNextLoginFromSyncing() {
        val serializer = mock<Channel.Serializer> { on { restore(any()) } doReturn Channel.SerializedQueue() }
        val channel = Channel(fixture.pool, "app", "session", bucket, serializer, mock())
        bucket.setChannel(channel)
        downloadTheNote(channel)
        var isLoggedOut = false
        fixture.ghosts.afterSave = {
            if (!isLoggedOut) {
                isLoggedOut = true
                // From the main thread, which waits for the write in progress.
                logoutThread = thread { logOut() }
                while (logoutThread.state != Thread.State.WAITING) {
                    assertTrue("The logout didn't wait", logoutThread.isAlive)
                    Thread.sleep(5)
                }
            }
        }

        fixture.pool.runAll()
        logoutThread.join(5_000)
        assertTrue(isLoggedOut)
        assertTrue(fixture.store.rows.isEmpty())

        channel.onDisconnect()
        downloadTheNote(channel)
        fixture.pool.runAll()

        assertEquals("downloaded", fixture.storedContent(KEY))
        assertTrue(channel.haveCompleteIndex())
    }

    private fun downloadTheNote(channel: Channel) {
        channel.onConnect()
        channel.start()
        channel.receiveMessage("""i:{"current":"cv","index":[{"id":"$KEY","v":1}]}""")
        channel.receiveMessage("e:$KEY.1\n" + """{"data":{"content":"downloaded"}}""")
    }

    @Test
    fun whatADiscardedTaskHandsOverIsDiscardedToo() {
        val ran = ArrayList<String>()
        val executor = backgroundWrites.guard(fixture.pool)
        val store = backgroundWrites.guard(fixture.store)
        executor.execute {
            ran.add("outer")
            executor.execute {
                ran.add("inner")
                store.delete(Note(KEY))
                ran.add("after its write")
            }
        }

        logOut()
        fixture.pool.runAll()

        assertEquals(listOf("outer", "inner"), ran)
    }

    @Test
    fun theSameNoteCanBeSavedAndDeletedAfterLoggingInAgain() {
        fixture.addSyncedNote(KEY, "synced")
        save("before the logout")
        logOut()
        fixture.pool.runAll()

        fixture.addSyncedNote(KEY, "synced")
        save("after the login")
        fixture.pool.runAll()
        assertEquals("after the login", fixture.storedContent(KEY))

        bucket.get(KEY).delete()
        // Simperium makes a delete wait while the note is locked by a save. Were it still locked, this would hang.
        val delete = thread { fixture.pool.runAll() }
        delete.join(5_000)
        assertTrue(fixture.store.rows.isEmpty())
    }

    @Test
    fun theSameNoteCanBeSavedAgainBeforeTheOldSavesHaveRun() {
        fixture.addSyncedNote(KEY, "synced")
        save("before the logout")
        logOut()

        fixture.addSyncedNote(KEY, "synced")
        save("after the login")
        fixture.pool.runAll()

        assertEquals("after the login", fixture.storedContent(KEY))
    }

    @Test
    fun aChangeIsOnlySentOnASocketAfterItsChannelLoggedInThere() {
        guardedChannel(mock())
        val sent = mutableListOf<String>()
        val socket = mock<WebSocketManager.Connection> {
            on { send(any()) } doAnswer { sent.add(it.getArgument(0)); Unit }
        }
        val connections = mutableListOf<WebSocketManager.Connection>()
        val listener = mock<WebSocketManager.ConnectionListener> {
            on { onConnect(any()) } doAnswer { connections.add(it.getArgument(0)); Unit }
        }
        val sockets = backgroundWrites.guardSockets { it.onConnect(socket) }
        val start = "0:init:{\"name\":\"${bucket.remoteName}\",\"cmd\":\"i::::50\"}"
        val change = "0:c:{\"ccid\":\"one\"}"

        sockets.connect(listener)
        connections.last().send(change)
        connections.last().send(start)
        connections.last().send(change)

        assertEquals(listOf(start, change), sent)

        // After a reconnect the channel has to log in again first.
        sent.clear()
        sockets.connect(listener)
        connections.last().send(change)

        assertEquals(emptyList<String>(), sent)
    }

    private fun guardedChannel(channel: Bucket.Channel): Bucket.Channel {
        val provider = mock<ChannelProvider> { on { buildChannel(any()) } doReturn channel }
        val client = mock<ClientFactory> { on { buildChannelProvider(any()) } doReturn provider }
        return backgroundWrites.guard(client).buildChannelProvider("app").buildChannel(bucket)
    }

    private fun logOut() = backgroundWrites.discardDuring { bucket.reset() }

    private fun save(content: String) {
        val note: Note = bucket.get(KEY)
        note.content = content
        note.save()
    }

    companion object {
        private const val KEY = "note"
    }
}
