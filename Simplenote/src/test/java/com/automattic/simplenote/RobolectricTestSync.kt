package com.automattic.simplenote

import android.os.Looper
import android.os.SystemClock
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Waits for a test's background work by looking at what the JVM's threads are doing, so it needs no names of fields
 * and sees work that nothing keeps a handle to.
 *
 * It sees coroutines on Dispatchers.IO and Default, thread pools and executors, java.util.Timer tasks while they run
 * and Simperium's change threads. It doesn't see plain threads, HandlerThreads or ForkJoinPool. Simperium's four
 * reindexers are plain threads that report INDEX on every bucket about a second after the application starts, so
 * that can arrive after [settle].
 *
 * It doesn't see work that waits for a timer either, and the wait ends after 100 quiet ms. A test about a real-time
 * delay has to pass [awaitQuiet] a longer quiet time or wait for the result itself.
 *
 * A wait that a test holds on a latch doesn't count as work, if it has no time limit and is made in the test class.
 *
 * A thread that was just handed a task still looks idle until the system runs it. So the quiet time also has to hold a
 * number of idle looks in a row, which stretches it when the test's own thread or the whole JVM is held up. That
 * doesn't help if only the woken thread is starved while the looking goes on: only the quiet time's length covers that.
 */
object RobolectricTestSync {
    private val QUIET: Duration = Duration.ofMillis(100)
    private val STEP_QUIET: Duration = Duration.ofMillis(10)
    private val STEP: Duration = Duration.ofMillis(100)
    private val TIMEOUT: Duration = Duration.ofSeconds(30)
    private const val POLL_MILLIS = 2L

    /**
     * Lets background work end, moves the main looper's clock on by [time], and lets what that started end. The clock
     * stops where something is due, so that what one delayed task starts can end before a later one runs.
     */
    fun settle(time: Duration = Duration.ZERO) {
        awaitQuiet()
        val looper = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + time.toMillis()
        while (SystemClock.uptimeMillis() < end) {
            val now = SystemClock.uptimeMillis()
            // Zero when nothing is scheduled.
            val next = looper.nextScheduledTaskTime.toMillis()
            val step = if (next > now) maxOf(next - now, STEP.toMillis()) else end - now
            looper.idleFor(Duration.ofMillis(minOf(step, end - now)))
            awaitQuiet(STEP_QUIET)
        }
        if (time > Duration.ZERO) awaitQuiet()
    }

    /**
     * Returns once no thread has been working for [quiet]. With [runMainLooper], what is due on the main looper runs
     * meanwhile. Without it, what background work posts there waits.
     */
    fun awaitQuiet(quiet: Duration = QUIET, runMainLooper: Boolean = true) {
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        // Half of the looks that fit into the quiet time when nothing holds them up.
        val looks = (quiet.toMillis() + 2 * POLL_MILLIS - 1) / (2 * POLL_MILLIS)
        var quietSince: Long? = null
        var idleLooks = 0L
        while (true) {
            val looper = shadowOf(Looper.getMainLooper())
            if (runMainLooper) looper.idle()
            val working = workingThreads()
            val now = System.nanoTime()
            if (working.isEmpty() && (!runMainLooper || looper.isIdle)) {
                val since = quietSince ?: now.also { quietSince = it }
                if (++idleLooks >= looks && now - since >= quiet.toNanos()) return
            } else {
                quietSince = null
                idleLooks = 0
            }
            if (now > deadline) throw AssertionError("Background work did not end: " + describe(working))
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun describe(threads: Map<Thread, Array<StackTraceElement>>) =
        threads.entries.joinToString("\n") { (thread, stack) ->
            "${thread.name} ${thread.state}\n" + stack.take(30).joinToString("\n") { "    at $it" }
        }

    private fun workingThreads(): Map<Thread, Array<StackTraceElement>> = Thread.getAllStackTraces()
        .filter { (thread, stack) -> thread !== Thread.currentThread() && isWorking(thread, stack) }

    private fun isWorking(thread: Thread, stack: Array<StackTraceElement>): Boolean {
        fun calls(className: String, method: String) =
            stack.any { it.className == className && it.methodName == method }

        return when {
            isHeldByTest(thread, stack) -> false
            calls(COROUTINE_WORKER, "executeTask") -> true
            // A worker that has just been woken for a task.
            thread.name.startsWith("DefaultDispatcher-worker") -> thread.state == Thread.State.RUNNABLE
            // Gradle's own threads in the test's JVM run tasks that last as long as it does.
            calls(POOL, "runWorker") -> !calls(POOL, "getTask") && stack.none { it.className.startsWith("org.gradle.") }
            calls("java.util.TimerThread", "mainLoop") -> stack.first().className != "java.lang.Object"
            calls("com.simperium.client.Channel\$ChangeProcessor", "run") -> thread.state != Thread.State.WAITING
            else -> false
        }
    }

    // A test blocks a thread on a latch of its own to hold work back. That ends when the test says so.
    private fun isHeldByTest(thread: Thread, stack: Array<StackTraceElement>): Boolean {
        if (thread.state != Thread.State.WAITING) return false
        val await = stack.indexOfFirst {
            it.className == "java.util.concurrent.CountDownLatch" && it.methodName == "await"
        }
        return await >= 0 && stack.getOrNull(await + 1)?.className?.let(TEST_CLASS::containsMatchIn) == true
    }

    private const val COROUTINE_WORKER = "kotlinx.coroutines.scheduling.CoroutineScheduler\$Worker"
    private const val POOL = "java.util.concurrent.ThreadPoolExecutor"
    private val TEST_CLASS = Regex("""^com\.automattic\.simplenote\..*Test(\W|$)""")
}
