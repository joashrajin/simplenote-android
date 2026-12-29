package com.automattic.simplenote

import com.simperium.android.WebSocketManager
import com.simperium.client.Channel
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import org.robolectric.util.ReflectionHelpers
import java.util.Timer
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * It stops the threads of every Simperium client built since the last time, which would otherwise hold that test's
 * application for the rest of the run. What the client had stored stays. A test that built none pays nothing.
 */
class StopSimperiumThreadsBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val managers = ShadowWebSocketManager.takeBuilt()
        if (managers.isEmpty()) return

        val channels = managers.flatMap {
            ReflectionHelpers.getField<Map<Int, Channel>>(it, "mChannels").values
        }
        // A bucket that hasn't started stores a change without a thread to send it.
        channels.forEach {
            ReflectionHelpers.setField(it, "mStartOnConnect", false)
            ReflectionHelpers.setField(it, "mStarted", false)
        }
        managers.forEach { ReflectionHelpers.setField(it, "mReconnect", false) }
        managers.map { ReflectionHelpers.getField<Any>(it, "mExecutor") }
            .filterIsInstance<ThreadPoolExecutor>()
            .distinct()
            .forEach(::stop)
        channels.forEach(::stopChanges)
        // Last, as what ran until now could have started one.
        managers.forEach(::cancelTimers)
    }

    // Lets what is writing to the database finish. A test that is over may still hand the pool work, from a coroutine
    // for example, which must not fail with an exception that a later test reports.
    private fun stop(pool: ThreadPoolExecutor) {
        pool.rejectedExecutionHandler = ThreadPoolExecutor.DiscardPolicy()
        pool.shutdown()
        if (!pool.awaitTermination(WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
            pool.shutdownNow()
            pool.awaitTermination(WAIT_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    private fun stopChanges(channel: Channel) {
        val processor = ReflectionHelpers.getField<Any>(channel, "mChangeProcessor")
        ReflectionHelpers.getField<Thread?>(processor, "mThread")?.let { thread ->
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS)
            // More than once, as what the thread runs can swallow an interrupt.
            while (thread.isAlive && System.nanoTime() < deadline) {
                thread.interrupt()
                thread.join(50)
            }
        }
        // Only now: the thread cancels its timer as it ends, unless it ended early or never started.
        ReflectionHelpers.getField<Timer?>(processor, "mRetryTimer")?.cancel()
    }

    private fun cancelTimers(manager: WebSocketManager) {
        listOf("mHeartbeatTimer", "mReconnectTimer").forEach {
            ReflectionHelpers.getField<Timer?>(manager, it)?.cancel()
        }
    }

    private companion object {
        const val WAIT_MILLIS = 1_000L
    }
}
