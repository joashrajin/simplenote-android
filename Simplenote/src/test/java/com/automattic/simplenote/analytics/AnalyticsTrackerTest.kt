package com.automattic.simplenote.analytics

import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AnalyticsTrackerTest {
    private val analyticsEnabled = AtomicBoolean(true)
    private lateinit var simplenoteMock: MockedStatic<Simplenote>

    @Before
    fun setUp() {
        resetTrackerState()
        simplenoteMock = mockStatic(Simplenote::class.java)
        simplenoteMock.`when`<Boolean> { Simplenote.analyticsIsEnabled() }.thenAnswer { analyticsEnabled.get() }
    }

    @After
    fun tearDown() {
        try {
            simplenoteMock.close()
        } finally {
            resetTrackerState()
        }
    }

    @Test
    fun appliesDeferredMetadataBeforeEveryTrackOverload() {
        assertDeferredMetadata("track3:APPLICATION_OPENED:null:null") {
            AnalyticsTracker.track(Stat.APPLICATION_OPENED)
        }
        assertDeferredMetadata("track4:APPLICATION_CLOSED:null:null:{key=value}") {
            AnalyticsTracker.track(Stat.APPLICATION_CLOSED, mapOf("key" to "value"))
        }
        assertDeferredMetadata("track4:USER_SIGNED_IN:user:label:null") {
            AnalyticsTracker.track(Stat.USER_SIGNED_IN, "user", "label")
        }
        assertDeferredMetadata("track4:USER_SIGNED_OUT:user:label:{key=value}") {
            AnalyticsTracker.track(Stat.USER_SIGNED_OUT, "user", "label", mapOf("key" to "value"))
        }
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
        AnalyticsTracker.track(Stat.EDITOR_NOTE_CREATED)

        assertEquals(
            listOf("flush", "metadata:null", "track3:EDITOR_NOTE_CREATED:null:null"),
            tracker.calls,
        )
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
            listOf("metadata:current@example.com", "track3:APPLICATION_OPENED:null:null"),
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

        assertThrows(IllegalStateException::class.java) {
            AnalyticsTracker.track(Stat.APPLICATION_OPENED)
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
            val second = executor.submit(Callable {
                try {
                    mockStatic(Simplenote::class.java).use { mock ->
                        mock.`when`<Boolean> { Simplenote.analyticsIsEnabled() }.thenReturn(true)
                        secondStarted.countDown()
                        AnalyticsTracker.track(Stat.APPLICATION_CLOSED)
                    }
                } finally {
                    secondCompleted.countDown()
                }
            })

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
                    "track3:start:APPLICATION_OPENED",
                    "track3:end:APPLICATION_OPENED",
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

    private fun assertDeferredMetadata(expectedEvent: String, trackCall: () -> Unit) {
        resetTrackerState()
        val tracker = RecordingTracker()
        AnalyticsTracker.registerTracker(tracker)
        analyticsEnabled.set(false)
        AnalyticsTracker.refreshMetadata("current@example.com")

        assertTrue(tracker.calls.isEmpty())

        analyticsEnabled.set(true)
        trackCall()

        assertEquals(listOf("metadata:current@example.com", expectedEvent), tracker.calls)
    }

    private fun submitEnabledTrack(executor: ExecutorService, stat: Stat): Future<*> = executor.submit(Callable {
        mockStatic(Simplenote::class.java).use { mock ->
            mock.`when`<Boolean> { Simplenote.analyticsIsEnabled() }.thenReturn(true)
            AnalyticsTracker.track(stat)
        }
    })

    private fun resetTrackerState() {
        val trackers = AnalyticsTracker::class.java.getDeclaredField("TRACKERS")
        trackers.isAccessible = true
        (trackers.get(null) as MutableList<*>).clear()
        setStaticField("sPendingUsername", null)
        setStaticField("sHasPendingMetadata", false)
    }

    private fun setStaticField(name: String, value: Any?) {
        val field = AnalyticsTracker::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(null, value)
    }

    private open class RecordingTracker : AnalyticsTracker.Tracker {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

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
            assertTrue(latch.await(5, TimeUnit.SECONDS))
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
}
