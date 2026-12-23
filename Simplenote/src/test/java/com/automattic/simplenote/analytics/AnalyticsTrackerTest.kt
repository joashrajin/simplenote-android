package com.automattic.simplenote.analytics

import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AnalyticsTrackerTest {
    private lateinit var analyticsEnabled: AtomicBoolean

    @Before
    fun setUp() {
        resetTrackerState()
        analyticsEnabled = AtomicBoolean(true)
        AnalyticsTracker.isAnalyticsEnabled = { analyticsEnabled.get() }
    }

    @After
    fun tearDown() {
        AnalyticsTracker.isAnalyticsEnabled = { Simplenote.analyticsIsEnabled() }
        resetTrackerState()
    }

    @Test
    fun appliesDeferredMetadataBeforeEveryTrackOverload() {
        assertDeferredMetadata(
            { AnalyticsTracker.track(Stat.APPLICATION_OPENED) },
            "track3:APPLICATION_OPENED:null:null",
        )
        assertDeferredMetadata(
            { AnalyticsTracker.track(Stat.APPLICATION_CLOSED, mapOf("key" to "value")) },
            "track4:APPLICATION_CLOSED:null:null:{key=value}",
        )
        assertDeferredMetadata(
            { AnalyticsTracker.track(Stat.USER_SIGNED_IN, "user", "label") },
            "track4:USER_SIGNED_IN:user:label:null",
        )
        assertDeferredMetadata(
            {
                AnalyticsTracker.track(
                    Stat.USER_SIGNED_OUT,
                    "user",
                    "label",
                    mapOf("key" to "value"),
                )
            },
            "track4:USER_SIGNED_OUT:user:label:{key=value}",
        )
    }

    @Test
    fun disabledOperationsStaySilentAndLatestMetadataWins() {
        val tracker = RecordingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)

        AnalyticsTracker.refreshMetadata("first@example.com")
        AnalyticsTracker.refreshMetadata("second@example.com")
        AnalyticsTracker.refreshMetadata(null)
        AnalyticsTracker.track(Stat.APPLICATION_OPENED)
        AnalyticsTracker.track(Stat.APPLICATION_CLOSED, emptyMap<String, Any>())
        AnalyticsTracker.track(Stat.USER_SIGNED_IN, "user", "label")
        AnalyticsTracker.track(Stat.USER_SIGNED_OUT, "user", "label", emptyMap<String, Any>())
        AnalyticsTracker.flush()

        assertTrue(tracker.calls.isEmpty())

        analyticsEnabled.set(true)
        AnalyticsTracker.flush()
        AnalyticsTracker.track(Stat.LIST_NOTE_CREATED)

        assertEquals(
            listOf(
                "flush",
                "metadata:null",
                "track3:LIST_NOTE_CREATED:null:null",
            ),
            tracker.calls,
        )
    }

    @Test
    fun anUnregisteredTrackerGetsNoMoreCalls() {
        val kept = RecordingTracker()
        val removed = RecordingTracker()
        AnalyticsTracker.registerTracker(kept)
        AnalyticsTracker.registerTracker(removed)

        AnalyticsTracker.unregisterTracker(removed)
        AnalyticsTracker.track(Stat.LIST_NOTE_CREATED)
        AnalyticsTracker.flush()

        assertEquals(listOf("track3:LIST_NOTE_CREATED:null:null", "flush"), kept.calls)
        assertTrue(removed.calls.isEmpty())
    }

    @Test
    fun enabledRefreshReplacesPendingMetadataWithoutRepeatingIt() {
        val tracker = RecordingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)
        AnalyticsTracker.refreshMetadata("stale@example.com")

        analyticsEnabled.set(true)
        AnalyticsTracker.refreshMetadata("current@example.com")
        AnalyticsTracker.track(Stat.APPLICATION_OPENED)

        assertEquals(
            listOf(
                "metadata:current@example.com",
                "track3:APPLICATION_OPENED:null:null",
            ),
            tracker.calls,
        )
    }

    @Test
    fun retainsMetadataUntilATrackerIsRegistered() {
        AnalyticsTracker.refreshMetadata("current@example.com")
        val tracker = RecordingTracker()

        AnalyticsTracker.registerTracker(tracker)
        assertTrue(tracker.calls.isEmpty())
        AnalyticsTracker.track(Stat.APPLICATION_OPENED)

        assertEquals(
            listOf("metadata:current@example.com", "track3:APPLICATION_OPENED:null:null"),
            tracker.calls,
        )
    }

    @Test
    fun retriesMetadataAfterTrackerFailure() {
        val tracker = FailingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)
        AnalyticsTracker.refreshMetadata("current@example.com")
        analyticsEnabled.set(true)

        try {
            AnalyticsTracker.track(Stat.APPLICATION_OPENED)
            fail("Expected the first metadata refresh to fail")
        } catch (_: IllegalStateException) {
        }

        AnalyticsTracker.track(Stat.APPLICATION_CLOSED)

        assertEquals(
            listOf(
                "metadata:failed:current@example.com",
                "metadata:current@example.com",
                "track3:APPLICATION_CLOSED:null:null",
            ),
            tracker.calls,
        )
    }

    @Test
    fun serializesDeferredMetadataBeforeConcurrentEvents() {
        val tracker = BlockingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)
        AnalyticsTracker.refreshMetadata("current@example.com")
        analyticsEnabled.set(true)

        val executor = Executors.newFixedThreadPool(2)
        val secondStarted = CountDownLatch(1)
        val secondCompleted = CountDownLatch(1)
        val first = submitEnabledTrack(executor, Stat.APPLICATION_OPENED)

        try {
            assertTrue(tracker.metadataStarted.await(2, TimeUnit.SECONDS))
            val second = executor.submit {
                try {
                    secondStarted.countDown()
                    AnalyticsTracker.track(Stat.APPLICATION_CLOSED)
                } finally {
                    secondCompleted.countDown()
                }
            }

            assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
            assertFalse(secondCompleted.await(200, TimeUnit.MILLISECONDS))
            tracker.continueMetadata.countDown()
            assertTrue(tracker.firstEventStarted.await(2, TimeUnit.SECONDS))
            assertFalse(secondCompleted.await(200, TimeUnit.MILLISECONDS))
            tracker.continueFirstEvent.countDown()
            first.get(2, TimeUnit.SECONDS)
            second.get(2, TimeUnit.SECONDS)

            assertEquals(
                listOf(
                    "metadata:start:current@example.com",
                    "metadata:end:current@example.com",
                    "track3:start:${Stat.APPLICATION_OPENED}",
                    "track3:end:${Stat.APPLICATION_OPENED}",
                    "track3:APPLICATION_CLOSED:null:null",
                ),
                tracker.calls,
            )
        } finally {
            tracker.continueMetadata.countDown()
            tracker.continueFirstEvent.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun blockedAnalyticsCheckDoesNotBlockOtherThreads() {
        assertUnlockedAnalyticsCheck { AnalyticsTracker.track(Stat.APPLICATION_CLOSED) }
        assertUnlockedAnalyticsCheck { AnalyticsTracker.refreshMetadata("blocked@example.com") }
        assertUnlockedAnalyticsCheck { AnalyticsTracker.flush() }
    }

    private fun assertUnlockedAnalyticsCheck(blockedCall: () -> Unit) {
        resetTrackerState()
        val inCheck = CountDownLatch(1)
        val releaseCheck = CountDownLatch(1)
        val blockNextCall = AtomicBoolean(true)
        AnalyticsTracker.isAnalyticsEnabled = {
            if (blockNextCall.compareAndSet(true, false)) {
                inCheck.countDown()
                try {
                    assertTrue(releaseCheck.await(5, TimeUnit.SECONDS))
                } catch (exception: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw AssertionError(exception)
                }
            }
            true
        }

        val executor = Executors.newFixedThreadPool(2)
        try {
            val blocked = executor.submit(blockedCall)
            assertTrue(inCheck.await(2, TimeUnit.SECONDS))

            val tracker = RecordingTracker()
            val unblocked = executor.submit {
                AnalyticsTracker.registerTracker(tracker)
                AnalyticsTracker.refreshMetadata("unblocked@example.com")
                AnalyticsTracker.track(Stat.APPLICATION_OPENED)
            }

            unblocked.get(2, TimeUnit.SECONDS)
            assertEquals(
                listOf(
                    "metadata:unblocked@example.com",
                    "track3:APPLICATION_OPENED:null:null",
                ),
                tracker.calls,
            )

            releaseCheck.countDown()
            blocked.get(2, TimeUnit.SECONDS)
        } finally {
            releaseCheck.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    private fun assertDeferredMetadata(trackCall: () -> Unit, expectedEvent: String) {
        resetTrackerState()
        val tracker = RecordingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)
        AnalyticsTracker.refreshMetadata("current@example.com")

        assertTrue(tracker.calls.isEmpty())

        analyticsEnabled.set(true)
        trackCall()

        assertEquals(
            listOf("metadata:current@example.com", expectedEvent),
            tracker.calls,
        )
    }

    private open class RecordingTracker : AnalyticsTracker.Tracker {
        val calls: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun track(stat: Stat, category: String?, label: String?) {
            calls.add("track3:$stat:$category:$label")
        }

        override fun track(stat: Stat, category: String?, label: String?, properties: Map<String, *>?) {
            calls.add("track4:$stat:$category:$label:$properties")
        }

        override fun refreshMetadata(username: String?) {
            calls.add("metadata:$username")
        }

        override fun flush() {
            calls.add("flush")
        }
    }

    private class BlockingTracker : RecordingTracker() {
        val metadataStarted = CountDownLatch(1)
        val continueMetadata = CountDownLatch(1)
        val firstEventStarted = CountDownLatch(1)
        val continueFirstEvent = CountDownLatch(1)

        override fun track(stat: Stat, category: String?, label: String?) {
            if (stat != Stat.APPLICATION_OPENED) {
                super.track(stat, category, label)
                return
            }

            calls.add("track3:start:$stat")
            firstEventStarted.countDown()
            await(continueFirstEvent)
            calls.add("track3:end:$stat")
        }

        override fun refreshMetadata(username: String?) {
            calls.add("metadata:start:$username")
            metadataStarted.countDown()
            await(continueMetadata)
            calls.add("metadata:end:$username")
        }

        private fun await(latch: CountDownLatch) {
            try {
                assertTrue(latch.await(5, TimeUnit.SECONDS))
            } catch (exception: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AssertionError(exception)
            }
        }
    }

    private class FailingTracker : RecordingTracker() {
        private var shouldFail = true

        override fun refreshMetadata(username: String?) {
            if (shouldFail) {
                shouldFail = false
                calls.add("metadata:failed:$username")
                throw IllegalStateException("metadata failure")
            }

            super.refreshMetadata(username)
        }
    }

    private companion object {
        fun submitEnabledTrack(executor: ExecutorService, stat: Stat): Future<*> =
            executor.submit { AnalyticsTracker.track(stat) }

        fun resetTrackerState() {
            val trackersField = AnalyticsTracker::class.java.getDeclaredField("TRACKERS")
            trackersField.isAccessible = true
            (trackersField.get(null) as MutableList<*>).clear()
            setOptionalField("pendingUsername", null)
            setOptionalField("hasPendingMetadata", false)
        }

        fun setOptionalField(name: String, value: Any?) {
            try {
                val field = AnalyticsTracker::class.java.getDeclaredField(name)
                field.isAccessible = true
                field.set(null, value)
            } catch (_: NoSuchFieldException) {
            }
        }
    }
}
