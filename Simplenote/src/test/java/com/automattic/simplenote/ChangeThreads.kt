package com.automattic.simplenote

import org.robolectric.util.ReflectionHelpers

/**
 * Waits until [bucket] has its index and its change thread sleeps. Simperium misses what reaches the thread as it goes
 * to sleep, and a save missed then is not sent until something else wakes the thread.
 *
 * For a first login: after a reconnect or in a later login the index counts as complete before the changes are in.
 */
fun SyncedApp.awaitChangeThread(bucket: String) = waitUntil("Simperium's $bucket thread sleeps") {
    val channel = channel(bucket)
    val processor = ReflectionHelpers.getField<Any>(channel, "mChangeProcessor")
    channel.haveCompleteIndex() &&
        ReflectionHelpers.getField<Thread?>(processor, "mThread")?.isAsleepInChangeProcessor() == true
}

fun SyncedApp.awaitChangeThreads() = buckets.keys.forEach(::awaitChangeThread)

/** In the wait of its own loop, not in one for the main thread or on a test's latch. */
fun Thread.isAsleepInChangeProcessor(): Boolean = state == Thread.State.WAITING &&
    stackTrace.firstOrNull { it.className != "java.lang.Object" }
        ?.let { it.className == "com.simperium.client.Channel\$ChangeProcessor" && it.methodName == "run" } == true
