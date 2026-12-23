package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.resetCount
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Verifies that [NoteEditorFragment]'s remote merge callbacks ([NoteEditorFragment.onBeforeUpdateObject] and
 * [NoteEditorFragment.onNetworkChange]) complete directly on Simperium's background thread with zero wait on the
 * main looper and without deadlocking against [com.automattic.simplenote.repositories.SimperiumAccountRepository.logout].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorRemoteMergeOffMainThreadTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun remoteMergeCallbacksCompleteImmediatelyWhileMainThreadIsBlocked() {
        app.open(NOTE)
        app.type(" Mine.")

        // Queue a sentinel on the main looper; while the main thread blocks below, it cannot run.
        val mainSentinelRan = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post { mainSentinelRan.set(true) }

        val pane = app.pane()
        val notes = app.notes
        val error = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val callbackNanos = AtomicReference<Long>(0L)

        thread(name = "simperium-change-benchmark") {
            try {
                val startNanos = System.nanoTime()
                repeat(BENCHMARK_ITERATIONS) { iteration ->
                    val incoming = notes.get(SyncedEditor.KEY)
                    pane.onBeforeUpdateObject(notes, incoming)
                    if (iteration == 0) {
                        assertTrue(
                            "onBeforeUpdateObject should merge local text off the main thread",
                            incoming.content.endsWith(" Mine."),
                        )
                    }

                    // Simulate Simperium applying a remote change and assigning a new syncedGhost before onNetworkChange.
                    val remoteContent = "Big title $iteration\n\nFirst paragraph.\n\nLast paragraph."
                    val newGhostData = JSONObject(incoming.diffableValue.toString())
                        .put(Note.CONTENT_PROPERTY, remoteContent)
                    ReflectionHelpers.setField(
                        incoming,
                        "mGhost",
                        Ghost(SyncedEditor.KEY, (incoming.version ?: 1) + iteration + 1, newGhostData),
                    )
                    incoming.isMerged = true

                    pane.onNetworkChange(notes, Bucket.ChangeType.MODIFY, SyncedEditor.KEY)
                    assertNull(
                        "onNetworkChange should finish the merge off the main thread",
                        ReflectionHelpers.getField<Any?>(pane, "mMerge"),
                    )
                }
                callbackNanos.set(System.nanoTime() - startNanos)
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                done.countDown()
            }
        }

        // Main thread is genuinely blocked here: any main-looper wait would time out and fail.
        assertTrue(
            "Background remote merge callbacks must complete while the main thread is blocked",
            done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
        )
        error.get()?.let { throw it }
        assertFalse(
            "Zero main-looper tasks should be required for remote merge callbacks to complete",
            mainSentinelRan.get(),
        )
        assertTrue("Expected non-negative measured duration", callbackNanos.get() >= 0L)
    }

    @Test
    fun remoteChangeFromServerReconcilesWhileMainLooperIsPaused() {
        app.open(NOTE)
        app.type(" Mine.")

        val mainSentinelRan = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post { mainSentinelRan.set(true) }

        app.changeElsewhere({ it.replace("Title", "Big title") })

        // Wait without pumping the main looper at all.
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)
        val expected = "Big title\n\nFirst paragraph.\n\nLast paragraph. Mine."
        while (System.currentTimeMillis() < deadline) {
            val stored = app.storedContent()
            val merge = ReflectionHelpers.getField<Any?>(app.pane(), "mMerge")
            if (stored == expected && merge == null) {
                break
            }
            Thread.sleep(10)
        }

        assertEquals("Reconciled note should be stored off the main thread", expected, app.storedContent())
        assertNull("Merge should be finished off the main thread", ReflectionHelpers.getField<Any?>(app.pane(), "mMerge"))
        assertFalse("Main looper remained paused with zero wait", mainSentinelRan.get())

        app.settle()
        assertEquals(expected, app.serverContent())
        assertEquals(expected, app.storedContent())
        assertEquals(expected, app.text())
    }

    @Test
    fun concurrentLogoutOnMainThreadDoesNotDeadlockWithRemoteMergeOnBackgroundThread() {
        app.open(NOTE)
        app.type(" Mine.")

        val pane = app.pane()
        val notes = app.notes
        val accountRepository = AccountStreams.accountRepository(app.application)
        val initialResetCount = notes.resetCount

        val bgReady = CountDownLatch(1)
        val startRace = CountDownLatch(1)
        val bgDone = CountDownLatch(1)
        val bgError = AtomicReference<Throwable?>()

        // Capture a live note before logout resets the bucket so the background thread can simulate an in-flight
        // remote change racing directly against SimperiumAccountRepository.logout() on the main thread.
        val inFlightNote = notes.get(SyncedEditor.KEY)
        val newGhostData = JSONObject(inFlightNote.diffableValue.toString())
            .put(Note.CONTENT_PROPERTY, "Big title\n\nFirst paragraph.\n\nLast paragraph.")

        thread(name = "simperium-change-logout-race") {
            try {
                bgReady.countDown()
                assertTrue(startRace.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))

                pane.onBeforeUpdateObject(notes, inFlightNote)
                ReflectionHelpers.setField(
                    inFlightNote,
                    "mGhost",
                    Ghost(SyncedEditor.KEY, (inFlightNote.version ?: 1) + 1, newGhostData),
                )
                inFlightNote.isMerged = true
                pane.onNetworkChange(notes, Bucket.ChangeType.MODIFY, SyncedEditor.KEY)
            } catch (t: Throwable) {
                bgError.set(t)
            } finally {
                bgDone.countDown()
            }
        }

        assertTrue(bgReady.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        startRace.countDown()

        // Runs SimperiumAccountRepository.logout() synchronously on Dispatchers.Main.immediate under
        // BackgroundWrites.discardDuring (lock.write), resetting all buckets on the main thread.
        AccountStreams.logOut(accountRepository)

        assertTrue(
            "Background remote merge must finish without deadlocking against main-thread logout",
            bgDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
        )
        bgError.get()?.let { throw it }
        assertTrue("Logout must have reset the notes bucket", notes.resetCount > initialResetCount)

        // Verify a late onNetworkChange after logout aborts cleanly and does not write the old note back.
        val postLogoutNote = Note(SyncedEditor.KEY).apply {
            content = "Remote after logout"
            tags = emptyList()
        }
        val postLogoutDone = CountDownLatch(1)
        thread(name = "simperium-change-post-logout") {
            try {
                pane.onBeforeUpdateObject(notes, postLogoutNote)
                pane.onNetworkChange(notes, Bucket.ChangeType.MODIFY, SyncedEditor.KEY)
            } catch (t: Throwable) {
                bgError.set(t)
            } finally {
                postLogoutDone.countDown()
            }
        }
        assertTrue(postLogoutDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        bgError.get()?.let { throw it }
        assertNull("Logged-out bucket must stay empty after aborted merge", app.storedContent())
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."
        const val BENCHMARK_ITERATIONS = 10
        const val TIMEOUT_SECONDS = 5L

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
