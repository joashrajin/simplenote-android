package com.automattic.simplenote

import org.robolectric.util.ReflectionHelpers

/**
 * Waits until [bucket] has its index and its change thread sleeps. Simperium misses what reaches the thread as it goes
 * to sleep, and a save missed then is not sent until something else wakes the thread.
 */
fun SyncedApp.awaitChangeThread(bucket: String) = waitUntil("Simperium's $bucket thread sleeps") {
    val channel = channel(bucket)
    val processor = ReflectionHelpers.getField<Any>(channel, "mChangeProcessor")
    channel.haveCompleteIndex() &&
        ReflectionHelpers.getField<Thread?>(processor, "mThread")?.state == Thread.State.WAITING
}

fun SyncedApp.awaitChangeThreads() = buckets.keys.forEach(::awaitChangeThread)
