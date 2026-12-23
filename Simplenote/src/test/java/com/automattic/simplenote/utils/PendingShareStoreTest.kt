package com.automattic.simplenote.utils

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

class PendingShareStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var now = 1_000_000L
    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = File(tempFolder.root, "shares")
    }

    @Test
    fun aShareIsStillThereAfterARestartUntilItIsRemoved() = runTest {
        val store = newStore()
        assertTrue(store.add("Shared note"))
        now += 10_000L

        val share = newStore().all().single()
        assertEquals("Shared note", share.text)
        assertEquals(listOf(share), newStore().all())

        newStore().remove(share.noteKey)

        assertTrue(store.all().isEmpty())
        assertFalse(File(directory, share.noteKey).exists())
    }

    @Test
    fun aSecondShareDoesNotReplaceTheFirst() = runTest {
        val store = newStore()
        store.add("First")
        now += 1L
        store.add("Second")

        assertEquals(listOf("First", "Second"), store.all().map { it.text })
        assertEquals(2, store.all().map { it.noteKey }.toSet().size)

        store.remove(store.all().first().noteKey)
        assertEquals(listOf("Second"), store.all().map { it.text })
    }

    @Test
    fun aShareIsKeptUpToTheExpirationBoundary() = runTest {
        val store = newStore()
        store.add("Shared note")
        now += EXPIRATION_MILLIS

        assertEquals(listOf("Shared note"), store.all().map { it.text })
    }

    @Test
    fun anExpiredShareIsDeleted() = runTest {
        val store = newStore()
        store.add("Stale share")
        now += EXPIRATION_MILLIS + 1L

        assertTrue(store.all().isEmpty())
        assertNoFiles()
    }

    @Test
    fun anExpiredShareIsReportedOnce() = runTest {
        val store = newStore()
        store.add("Stale share")
        store.all()
        assertFalse(store.takeExpired())

        now += EXPIRATION_MILLIS + 1L
        store.all()

        assertTrue(store.takeExpired())
        assertFalse(store.takeExpired())
    }

    @Test
    fun aShareIsKeptWhenTheClockIsSetBackALittle() = runTest {
        val store = newStore()
        store.add("Shared note")
        now -= 1L

        assertEquals(listOf("Shared note"), store.all().map { it.text })
    }

    @Test
    fun aShareFromTheFutureIsKeptOnlyUpToTheExpirationBoundary() = runTest {
        val store = newStore()
        store.add("Future share")
        now -= EXPIRATION_MILLIS

        assertEquals(listOf("Future share"), store.all().map { it.text })

        now -= 1L

        assertTrue(store.all().isEmpty())
        assertNoFiles()
    }

    @Test
    fun clearDeletesEveryShare() = runTest {
        val store = newStore()
        store.add("First")
        store.add("Second")
        store.clear()

        assertNoFiles()
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun corruptAndUnfinishedFilesAreDeletedAndTheOthersKept() = runTest {
        val store = newStore()
        store.add("Shared note")
        val complete = File(directory, store.all().single().noteKey)
        File(directory, "corrupt").writeText("not-valid-json")
        complete.copyTo(File(directory, "unfinished.tmp"))

        assertEquals(listOf("Shared note"), store.all().map { it.text })
        assertEquals(listOf(complete), directory.listFiles().orEmpty().toList())
        assertFalse(store.takeExpired())
    }

    @Test
    fun addReportsThatTheShareCouldNotBeWritten() = runTest {
        val store = newStore()
        directory.writeText("a file where the directory should be")

        assertFalse(store.add("Shared note"))
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun diskOperationsRunOnInjectedIoDispatcher() = runBlocking {
        val callerThread = Thread.currentThread().name
        val ioThreadName = "pending-share-io-test"
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadName) }
        val executedThreads = CopyOnWriteArrayList<String>()
        val trackingDispatcher = object : CoroutineDispatcher() {
            private val delegate = executor.asCoroutineDispatcher()

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                delegate.dispatch(context) {
                    executedThreads += Thread.currentThread().name
                    block.run()
                }
            }
        }
        try {
            val clockThreads = CopyOnWriteArrayList<String>()
            val store = PendingShareStore(
                directory = directory,
                clock = {
                    clockThreads += Thread.currentThread().name
                    now
                },
                expirationMillis = EXPIRATION_MILLIS,
                ioDispatcher = trackingDispatcher,
            )

            assertTrue(store.add("First"))
            assertEquals(1, executedThreads.size)
            assertTrue(executedThreads.last().startsWith(ioThreadName))

            val shares = store.all()
            assertEquals(listOf("First"), shares.map { it.text })
            assertEquals(2, executedThreads.size)
            assertTrue(executedThreads.last().startsWith(ioThreadName))

            store.remove(shares.single().noteKey)
            assertEquals(3, executedThreads.size)
            assertTrue(executedThreads.last().startsWith(ioThreadName))

            assertTrue(store.add("Second"))
            assertEquals(4, executedThreads.size)
            assertTrue(executedThreads.last().startsWith(ioThreadName))

            store.clear()
            assertEquals(5, executedThreads.size)
            assertTrue(executedThreads.last().startsWith(ioThreadName))

            assertTrue(store.add("Third"))
            assertEquals(6, executedThreads.size)
            store.clearAsync()
            assertTrue(store.all().isEmpty())
            assertTrue("Expected at least 8 dispatches, got $executedThreads", executedThreads.size >= 8)
            assertTrue(executedThreads.all { it.startsWith(ioThreadName) })
            assertTrue(clockThreads.isNotEmpty() && clockThreads.all { it.startsWith(ioThreadName) })
            assertNotEquals(callerThread, ioThreadName)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun clearAsyncOrdersBeforeSubsequentReads() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "pending-share-order-test") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val store = PendingShareStore(
                directory = directory,
                clock = { now },
                expirationMillis = EXPIRATION_MILLIS,
                ioDispatcher = dispatcher,
            )
            assertTrue(store.add("Before logout"))

            val ioStarted = CountDownLatch(1)
            val releaseIo = CountDownLatch(1)
            executor.execute {
                ioStarted.countDown()
                releaseIo.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioStarted.await(5, TimeUnit.SECONDS))

            // Acquires the mutex synchronously before dispatching deletion onto the blocked IO thread.
            store.clearAsync()
            val pendingRead = async { store.all() }
            releaseIo.countDown()

            assertTrue(pendingRead.await().isEmpty())
        } finally {
            executor.shutdownNow()
        }
    }

    private fun TestScope.newStore() = PendingShareStore(
        directory = directory,
        clock = { now },
        expirationMillis = EXPIRATION_MILLIS,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun assertNoFiles() = assertEquals(emptyList<File>(), directory.listFiles().orEmpty().toList())

    private companion object {
        const val EXPIRATION_MILLIS = 60_000L
    }
}
