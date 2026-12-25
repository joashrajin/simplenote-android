package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.di.ThreadModule
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.Channel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * Deterministic synchronization for Robolectric tests.
 *
 * Tracks in-flight coroutine dispatches on [ThreadModule]'s `@IoDispatcher` and `@DefaultDispatcher` via
 * [CountingCoroutineDispatcher], Simperium [Bucket] and [WebSocketManager] executors, Simperium
 * `Channel$ChangeProcessor` threads/queues, any explicitly registered [Trackable] or [Executor], and the main looper.
 *
 * Because work is counted synchronously before delegation, [settle] and [awaitIdle] finish as soon as all tracked
 * work and main-looper tasks complete, without wall-clock quiet windows or JVM-wide `Thread.getAllStackTraces()`
 * polling.
 *
 * Callers waiting for a real-time timer (such as `java.util.Timer` or an uninstrumented delay) can pass a positive
 * [Duration] to [awaitQuiet].
 */
object RobolectricTestSync {
    interface Trackable {
        fun hasActiveWork(): Boolean
    }

    /**
     * Wraps a [CoroutineDispatcher] and counts dispatched blocks synchronously before handing them off,
     * eliminating the race between scheduling and worker thread pickup.
     */
    class CountingCoroutineDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher(), Trackable {
        private val inFlight = AtomicInteger(0)
        private val activeThreads = ConcurrentHashMap<Thread, AtomicInteger>()

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = delegate.isDispatchNeeded(context)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            inFlight.incrementAndGet()
            try {
                delegate.dispatch(context) { runTracked(block) }
            } catch (t: Throwable) {
                inFlight.decrementAndGet()
                throw t
            }
        }

        private fun runTracked(block: Runnable) {
            val thread = Thread.currentThread()
            activeThreads.computeIfAbsent(thread) { AtomicInteger(0) }.incrementAndGet()
            try {
                block.run()
            } finally {
                if (activeThreads[thread]?.decrementAndGet() == 0) {
                    activeThreads.remove(thread)
                }
                inFlight.decrementAndGet()
            }
        }

        override fun hasActiveWork(): Boolean {
            val count = inFlight.get()
            if (count <= 0) return false
            val threads = snapshotKeys(activeThreads)
            if (threads.isNotEmpty() && threads.size == count && threads.all(::isHeldByTest)) return false
            return true
        }

        fun activeCount(): Int = inFlight.get()

        internal fun describe(): String = "inFlight=${inFlight.get()}, threads=${snapshotKeys(activeThreads).map { it.name }}"
    }

    /** Wraps an [Executor] with synchronous in-flight counting. */
    class TrackingExecutor(
        private val delegate: Executor,
    ) : Executor, Trackable {
        private val inFlight = AtomicInteger(0)
        private val activeThreads = ConcurrentHashMap<Thread, AtomicInteger>()

        override fun execute(command: Runnable) {
            inFlight.incrementAndGet()
            try {
                delegate.execute {
                    val thread = Thread.currentThread()
                    activeThreads.computeIfAbsent(thread) { AtomicInteger(0) }.incrementAndGet()
                    try {
                        command.run()
                    } finally {
                        if (activeThreads[thread]?.decrementAndGet() == 0) {
                            activeThreads.remove(thread)
                        }
                        inFlight.decrementAndGet()
                    }
                }
            } catch (t: Throwable) {
                inFlight.decrementAndGet()
                throw t
            }
        }

        override fun hasActiveWork(): Boolean {
            val count = inFlight.get()
            if (count <= 0) return false
            val threads = snapshotKeys(activeThreads)
            if (threads.isNotEmpty() && threads.size == count && threads.all(::isHeldByTest)) return false
            return true
        }
    }

    private fun snapshotKeys(map: ConcurrentHashMap<Thread, AtomicInteger>): List<Thread> = buildList {
        map.forEachKey(Long.MAX_VALUE) { add(it) }
    }

    val ioDispatcher = CountingCoroutineDispatcher(Dispatchers.IO)
    val defaultDispatcher = CountingCoroutineDispatcher(Dispatchers.Default)

    private val extraTrackables = CopyOnWriteArrayList<Trackable>()
    private val extraExecutors = CopyOnWriteArrayList<Executor>()
    private val trackedChannels = CopyOnWriteArrayList<Pair<Channel, Boolean>>()

    private val STEP: Duration = Duration.ofMillis(100)
    private val TIMEOUT: Duration = Duration.ofSeconds(30)
    private const val POLL_MILLIS = 1L
    private const val IDLE_PASSES = 2

    /** Installs the counting dispatchers on [ThreadModule] and clears per-test registrations. */
    fun install() {
        ThreadModule.ioDispatcherOverride = ioDispatcher
        ThreadModule.defaultDispatcherOverride = defaultDispatcher
        reset()
    }

    fun reset() {
        extraTrackables.clear()
        extraExecutors.clear()
        trackedChannels.clear()
    }

    fun track(trackable: Trackable) {
        extraTrackables.addIfAbsent(trackable)
    }

    fun untrack(trackable: Trackable) {
        extraTrackables.remove(trackable)
    }

    fun trackExecutor(executor: Executor) {
        extraExecutors.addIfAbsent(executor)
    }

    fun untrackExecutor(executor: Executor) {
        extraExecutors.remove(executor)
    }

    fun trackBucket(bucket: Bucket<*>) {
        val executor = runCatching { ReflectionHelpers.getField<Executor?>(bucket, "mExecutor") }.getOrNull()
        if (executor != null) trackExecutor(executor)
        val channel = runCatching { ReflectionHelpers.getField<Channel?>(bucket, "mChannel") }.getOrNull()
        if (channel != null) trackChannel(channel, requireEmptyQueues = false)
    }

    fun trackChannel(channel: Channel, requireEmptyQueues: Boolean = true) {
        trackedChannels.addIfAbsent(channel to requireEmptyQueues)
    }

    /** Returns true when no tracked dispatcher, executor, Simperium queue, or change thread has active work. */
    fun isIdle(): Boolean = !hasActiveWork()

    /**
     * Lets tracked background work end, moves the main looper's clock on by [time], and lets what that started end.
     * The clock stops where something is due, so that what one delayed task starts can end before a later one runs.
     */
    fun settle(time: Duration = Duration.ZERO) {
        awaitIdle(runMainLooper = true)
        val looper = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + time.toMillis()
        while (SystemClock.uptimeMillis() < end) {
            val now = SystemClock.uptimeMillis()
            // Zero when nothing is scheduled.
            val next = looper.nextScheduledTaskTime.toMillis()
            val step = if (next > now) maxOf(next - now, STEP.toMillis()) else end - now
            looper.idleFor(Duration.ofMillis(minOf(step, end - now)))
            awaitIdle(runMainLooper = true)
        }
        if (time > Duration.ZERO) awaitIdle(runMainLooper = true)
    }

    /**
     * Returns once all tracked dispatchers, executors, Simperium queues, and (when [runMainLooper] is true) the main
     * looper report zero active or queued work.
     */
    fun awaitIdle(runMainLooper: Boolean = true) {
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        var idlePasses = 0
        while (true) {
            val looper = shadowOf(Looper.getMainLooper())
            if (runMainLooper) looper.idle()
            val busy = hasActiveWork()
            val looperIdle = !runMainLooper || looper.isIdle
            if (!busy && looperIdle) {
                if (++idlePasses >= IDLE_PASSES) return
                Thread.yield()
            } else {
                idlePasses = 0
                if (System.nanoTime() > deadline) {
                    throw AssertionError("Background work did not end: ${describeActiveWork()}")
                }
                Thread.sleep(POLL_MILLIS)
            }
        }
    }

    /**
     * Waits until all tracked work is idle. When [quiet] is [Duration.ZERO] (the default), delegates immediately to
     * [awaitIdle]. When [quiet] is positive, requires tracked idle state to hold continuously for [quiet] (used for
     * real-time timers or uninstrumented background threads).
     */
    fun awaitQuiet(quiet: Duration = Duration.ZERO, runMainLooper: Boolean = true) {
        if (quiet <= Duration.ZERO) {
            awaitIdle(runMainLooper = runMainLooper)
            return
        }
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        var quietSince: Long? = null
        while (true) {
            val looper = shadowOf(Looper.getMainLooper())
            if (runMainLooper) looper.idle()
            val busy = hasActiveWork()
            val looperIdle = !runMainLooper || looper.isIdle
            val now = System.nanoTime()
            if (!busy && looperIdle) {
                val since = quietSince ?: now.also { quietSince = it }
                if (now - since >= quiet.toNanos()) return
            } else {
                quietSince = null
            }
            if (now > deadline) {
                throw AssertionError("Background work did not end: ${describeActiveWork()}")
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun hasActiveWork(): Boolean {
        if (ioDispatcher.hasActiveWork()) return true
        if (defaultDispatcher.hasActiveWork()) return true
        if (extraTrackables.any { it.hasActiveWork() }) return true
        if (extraExecutors.any { isExecutorBusy(it) }) return true
        if (trackedChannels.any { (channel, requireEmpty) -> isChangeProcessorBusy(channel, requireEmpty) }) return true
        if (hasAppSimperiumWork()) return true
        return false
    }

    private fun hasAppSimperiumWork(): Boolean {
        val app = runCatching { ApplicationProvider.getApplicationContext<Application>() }.getOrNull() as? Simplenote
            ?: return false

        val buckets = runCatching {
            if (ReflectionHelpers.getField<Any?>(app, "mBuckets") != null) {
                listOf(app.mBuckets.notes, app.mBuckets.tags, app.mBuckets.preferences, app.mBuckets.account)
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())

        for (bucket in buckets) {
            val executor = runCatching { ReflectionHelpers.getField<Executor?>(bucket, "mExecutor") }.getOrNull()
            if (isExecutorBusy(executor)) return true
        }

        val simperium = runCatching { ReflectionHelpers.getField<Any?>(app, "mSimperium") }.getOrNull() ?: return false
        val provider = runCatching { ReflectionHelpers.getField<Any?>(simperium, "mChannelProvider") }.getOrNull()
            ?: return false
        val sockets = runCatching {
            (provider as? WebSocketManager)
                ?: ReflectionHelpers.getField<WebSocketManager?>(provider, "\$\$delegate_0")
        }.getOrNull() ?: return false

        val socketExecutor = runCatching { ReflectionHelpers.getField<Executor?>(sockets, "mExecutor") }.getOrNull()
        if (isExecutorBusy(socketExecutor)) return true

        val channels = runCatching {
            ReflectionHelpers.getField<Map<*, Channel>?>(sockets, "mChannels")?.values
        }.getOrNull().orEmpty()
        for (channel in channels) {
            if (isChangeProcessorBusy(channel, requireEmptyQueues = false)) return true
        }
        return false
    }

    internal fun isExecutorBusy(executor: Executor?): Boolean = when (executor) {
        null -> false
        is Trackable -> executor.hasActiveWork()
        is ThreadPoolExecutor -> executor.activeCount > 0 ||
            !executor.queue.isEmpty() ||
            executor.taskCount > executor.completedTaskCount
        else -> false
    }

    internal fun isChangeProcessorBusy(channel: Channel, requireEmptyQueues: Boolean): Boolean {
        val processor = runCatching { ReflectionHelpers.getField<Any?>(channel, "mChangeProcessor") }.getOrNull()
            ?: return false
        val thread = runCatching { ReflectionHelpers.getField<Thread?>(processor, "mThread") }.getOrNull()
        if (thread != null && thread.isAlive && thread.state != Thread.State.WAITING) return true
        if (!requireEmptyQueues) return false

        val remoteQueue = runCatching {
            ReflectionHelpers.getField<Collection<*>?>(processor, "mRemoteQueue")
        }.getOrNull()
        if (remoteQueue != null && synchronized(remoteQueue) { remoteQueue.isNotEmpty() }) return true

        val localQueue = runCatching {
            ReflectionHelpers.getField<Collection<*>?>(processor, "mLocalQueue")
        }.getOrNull()
        if (localQueue != null && synchronized(localQueue) { localQueue.isNotEmpty() }) return true

        val pending = runCatching {
            ReflectionHelpers.getField<Map<*, *>?>(processor, "mPendingChanges")
        }.getOrNull()
        if (pending != null && synchronized(pending) { pending.isNotEmpty() }) return true

        return false
    }

    private fun describeActiveWork(): String = buildList {
        if (ioDispatcher.hasActiveWork()) add("ioDispatcher(${ioDispatcher.describe()})")
        if (defaultDispatcher.hasActiveWork()) add("defaultDispatcher(${defaultDispatcher.describe()})")
        extraTrackables.filter { it.hasActiveWork() }.forEach { add("trackable($it)") }
        extraExecutors.filter { isExecutorBusy(it) }.forEach { add("executor($it)") }
        trackedChannels.filter { (c, req) -> isChangeProcessorBusy(c, req) }.forEach { (c, _) ->
            add("channel(${c.bucketName})")
        }
        if (hasAppSimperiumWork()) add("appSimperium")
    }.joinToString(", ")

    // A test blocks a thread on a latch of its own to hold work back. That ends when the test says so.
    private fun isHeldByTest(thread: Thread): Boolean {
        if (thread.state != Thread.State.WAITING) return false
        val stack = thread.stackTrace
        val await = stack.indexOfFirst {
            it.className == "java.util.concurrent.CountDownLatch" && it.methodName == "await"
        }
        return await >= 0 && stack.getOrNull(await + 1)?.className?.let(TEST_CLASS::containsMatchIn) == true
    }

    private val TEST_CLASS = Regex("""^com\.automattic\.simplenote\..*Test(\W|$)""")
}
