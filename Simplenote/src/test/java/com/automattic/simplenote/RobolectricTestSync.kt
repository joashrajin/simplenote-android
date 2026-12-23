package com.automattic.simplenote

import android.os.Looper
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import kotlinx.coroutines.Job
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor

/**
 * Shared condition-based synchronization helpers for Robolectric unit tests.
 *
 * Prefer [waitUntil] / [waitWithoutMainLooper] with explicit state predicates over fixed wall-clock sleeps, and use
 * [settleApp] / [settleSyncedApp] when a test needs all in-flight background work (main looper, Simperium bucket
 * executors, NoteWriteQueue, and UI coroutine jobs) to drain before asserting.
 */
object RobolectricTestSync {
    const val DEFAULT_TIMEOUT_MILLIS = 10_000L
    const val DEFAULT_POLL_MILLIS = 5L
    const val DEFAULT_QUIET_WINDOW_MILLIS = 20L
    private const val NANOS_PER_MILLI = 1_000_000L

    fun idleMainLooper(advance: Duration = Duration.ZERO) {
        val looper = shadowOf(Looper.getMainLooper())
        if (advance.isZero || advance.isNegative) {
            looper.idle()
        } else {
            looper.idleFor(advance)
        }
    }

    /**
     * Polls [condition] until it returns true, draining the main looper before each check.
     */
    fun waitUntil(
        what: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        pollMillis: Long = DEFAULT_POLL_MILLIS,
        idleStep: Duration = Duration.ofMillis(100),
        ignoreExceptions: Boolean = false,
        onTimeout: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        waitFor(
            what = what,
            timeoutMillis = timeoutMillis,
            pollMillis = pollMillis,
            beforeEachCheck = { idleMainLooper(idleStep) },
            ignoreExceptions = ignoreExceptions,
            onTimeout = onTimeout,
            condition = condition,
        )
    }

    /**
     * Polls [condition] until it returns true without draining the main looper.
     */
    fun waitWithoutMainLooper(
        what: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        pollMillis: Long = DEFAULT_POLL_MILLIS,
        ignoreExceptions: Boolean = false,
        onTimeout: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        waitFor(
            what = what,
            timeoutMillis = timeoutMillis,
            pollMillis = pollMillis,
            beforeEachCheck = {},
            ignoreExceptions = ignoreExceptions,
            onTimeout = onTimeout,
            condition = condition,
        )
    }

    fun waitFor(
        what: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        pollMillis: Long = DEFAULT_POLL_MILLIS,
        beforeEachCheck: () -> Unit,
        ignoreExceptions: Boolean = false,
        onTimeout: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        while (System.nanoTime() < deadline) {
            beforeEachCheck()
            val matched = if (ignoreExceptions) {
                runCatching(condition).getOrDefault(false)
            } else {
                condition()
            }
            if (matched) {
                return
            }
            Thread.sleep(pollMillis)
        }

        val details = onTimeout?.let { runCatching(it).getOrNull() }
        val suffix = if (details.isNullOrBlank()) "" else " ($details)"
        throw AssertionError("Timed out waiting until $what$suffix")
    }

    /**
     * Drains the main looper and waits until all active Simperium bucket executors, unstored note writes, and UI
     * background jobs for [application] and [activities] have finished and remained idle for [quietWindowMillis].
     *
     * When [advanceLooper] is positive, virtual main-looper time is advanced to fire delayed handlers (such as
     * autosave timers and refresh debounces) and then drained again until background work triggered by those handlers
     * completes.
     */
    fun settleApp(
        application: Simplenote,
        vararg activities: FragmentActivity,
        advanceLooper: Duration = Duration.ofSeconds(5),
        quietWindowMillis: Long = DEFAULT_QUIET_WINDOW_MILLIS,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onTimeout: (() -> String)? = null,
    ) {
        val buckets = allBuckets(application)
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        val quietNanos = quietWindowMillis * NANOS_PER_MILLI
        val shouldAdvance = !advanceLooper.isZero && !advanceLooper.isNegative
        val busyStep = if (shouldAdvance) minOf(advanceLooper, Duration.ofMillis(100)) else Duration.ZERO
        var hasAdvancedLooper = !shouldAdvance
        var quietSince = 0L

        while (System.nanoTime() < deadline) {
            idleMainLooper()
            val idle = isAppBackgroundIdle(application, buckets, activities) && shadowOf(Looper.getMainLooper()).isIdle

            if (!idle) {
                quietSince = 0L
                if (shouldAdvance) {
                    idleMainLooper(busyStep)
                }
                Thread.sleep(DEFAULT_POLL_MILLIS)
                continue
            }

            if (!hasAdvancedLooper) {
                hasAdvancedLooper = true
                quietSince = 0L
                idleMainLooper(advanceLooper)
                continue
            }

            val now = System.nanoTime()
            if (quietSince == 0L) {
                quietSince = now
            } else if (now - quietSince >= quietNanos) {
                idleMainLooper()
                if (isAppBackgroundIdle(application, buckets, activities) && shadowOf(Looper.getMainLooper()).isIdle) {
                    return
                }
                quietSince = 0L
            }

            Thread.sleep(DEFAULT_POLL_MILLIS)
        }

        val details = onTimeout?.let { runCatching(it).getOrNull() }
        val suffix = if (details.isNullOrBlank()) "" else " ($details)"
        throw AssertionError("Timed out waiting for background work to settle$suffix")
    }

    /**
     * Waits until every Simperium bucket on [app] has no pending/queued/received changes, its change processor thread
     * is parked, the client executor is idle, and [server] has processed all messages up to this point.
     */
    fun settleSyncedApp(
        app: SyncedApp,
        server: FakeSimperiumServer,
        quietWindowMillis: Long = 30L,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    ) {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        val quietNanos = quietWindowMillis * NANOS_PER_MILLI
        val client = ReflectionHelpers.getField<Any>(app, "client")
        val clientPool = unwrapThreadPool(ReflectionHelpers.getField<Executor>(client, "mExecutor"))
        var quietSince = 0L

        while (System.nanoTime() < deadline) {
            idleMainLooper()
            server.await {}
            val idle = isSyncedAppIdle(app, clientPool) && shadowOf(Looper.getMainLooper()).isIdle
            if (!idle) {
                quietSince = 0L
                Thread.sleep(DEFAULT_POLL_MILLIS)
                continue
            }

            val now = System.nanoTime()
            if (quietSince == 0L) {
                quietSince = now
            } else if (now - quietSince >= quietNanos) {
                server.await {}
                idleMainLooper()
                if (isSyncedAppIdle(app, clientPool) && shadowOf(Looper.getMainLooper()).isIdle) {
                    return
                }
                quietSince = 0L
            }

            Thread.sleep(DEFAULT_POLL_MILLIS)
        }

        throw AssertionError("Timed out waiting for SyncedApp to settle")
    }

    /**
     * Waits until the underlying [ThreadPoolExecutor] backing [bucket] has no active or queued tasks.
     */
    fun waitUntilBucketExecutorIdle(
        bucket: Bucket<*>,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    ) {
        val pool = unwrapBucketPool(bucket) ?: return
        waitWithoutMainLooper(
            what = "bucket ${bucket.name} executor is idle",
            timeoutMillis = timeoutMillis,
        ) {
            pool.activeCount == 0 && pool.queue.isEmpty()
        }
    }

    private fun isSyncedAppIdle(app: SyncedApp, clientPool: ThreadPoolExecutor?): Boolean {
        if (app.allWaitingChanges().isNotEmpty()) {
            return false
        }
        if (clientPool != null && (clientPool.activeCount > 0 || clientPool.queue.isNotEmpty())) {
            return false
        }
        return app.buckets.keys.all { name ->
            if (app.receivedChanges(name).isNotEmpty()) {
                return@all false
            }
            val channel = app.channel(name)
            val processor = ReflectionHelpers.getField<Any>(channel, "mChangeProcessor")
            val thread = ReflectionHelpers.getField<Thread?>(processor, "mThread")
            thread == null || !thread.isAlive || thread.state == Thread.State.WAITING
        }
    }

    private fun allBuckets(application: Simplenote): List<Bucket<*>> = runCatching {
        listOf(
            application.mBuckets.notes,
            application.mBuckets.tags,
            application.mBuckets.preferences,
            application.mBuckets.account,
        )
    }.getOrDefault(emptyList())

    private fun isAppBackgroundIdle(
        application: Simplenote,
        buckets: List<Bucket<*>>,
        activities: Array<out FragmentActivity>,
    ): Boolean {
        val notesBucket = runCatching { application.mBuckets.notes }.getOrNull()
        if (notesBucket != null && unwrapBucketPool(notesBucket) != null && notesBucket.hasUnstoredChanges()) {
            return false
        }

        for (bucket in buckets) {
            val pool = unwrapBucketPool(bucket) ?: continue
            if (pool.activeCount > 0 || pool.queue.isNotEmpty()) {
                return false
            }
        }

        for (activity in activities) {
            if (activity.isDestroyed) {
                continue
            }
            if (!isActivityBackgroundIdle(activity)) {
                return false
            }
        }

        return true
    }

    private fun isActivityBackgroundIdle(activity: FragmentActivity): Boolean {
        if (activity is NotesActivity) {
            val checkingUnsynced = runCatching {
                ReflectionHelpers.getField<Boolean>(activity, "mIsCheckingUnsyncedNotes")
            }.getOrDefault(false)
            if (checkingUnsynced) {
                return false
            }
        }

        return areFragmentsIdle(activity.supportFragmentManager.fragments)
    }

    private fun areFragmentsIdle(fragments: List<Fragment>): Boolean {
        for (fragment in fragments) {
            if (!fragment.isAdded) {
                continue
            }
            if (fragment is NoteListFragment) {
                val viewModel = runCatching {
                    ReflectionHelpers.getField<NoteListViewModel?>(fragment, "mViewModel")
                }.getOrNull()
                if (viewModel != null) {
                    val refreshJob = runCatching {
                        ReflectionHelpers.getField<Job?>(viewModel, "refreshJob")
                    }.getOrNull()
                    val suggestionsJob = runCatching {
                        ReflectionHelpers.getField<Job?>(viewModel, "suggestionsJob")
                    }.getOrNull()
                    if (refreshJob?.isActive == true || suggestionsJob?.isActive == true) {
                        return false
                    }
                }
            }
            if (fragment is NoteEditorFragment) {
                val markdownJob = runCatching {
                    ReflectionHelpers.getField<Job?>(fragment, "mMarkdownRenderJob")
                }.getOrNull()
                if (markdownJob?.isActive == true) {
                    return false
                }
                val streams = runCatching {
                    ReflectionHelpers.getField<NoteEditorStreams?>(fragment, "mNoteEditorStreams")
                }.getOrNull()
                val linkifyJob = streams?.let {
                    runCatching { ReflectionHelpers.getField<Job?>(it, "linkifyJob") }.getOrNull()
                }
                if (linkifyJob?.isActive == true) {
                    return false
                }
            }
            if (fragment is NoteMarkdownFragment) {
                val renderJob = runCatching {
                    ReflectionHelpers.getField<Job?>(fragment, "mRenderJob")
                }.getOrNull()
                if (renderJob?.isActive == true) {
                    return false
                }
            }
            if (!areFragmentsIdle(fragment.childFragmentManager.fragments)) {
                return false
            }
        }
        return true
    }

    private fun unwrapBucketPool(bucket: Bucket<*>): ThreadPoolExecutor? {
        val executor = runCatching { ReflectionHelpers.getField<Executor?>(bucket, "mExecutor") }.getOrNull()
            ?: return null
        return unwrapThreadPool(executor)
    }

    private fun unwrapThreadPool(executor: Executor): ThreadPoolExecutor? {
        if (executor is ThreadPoolExecutor) {
            return executor
        }
        // Unwrap only BackgroundWrites's executor guard; custom test executors (e.g. HeldStore/LaggingStore)
        // intentionally hold tasks and must not be waited on here.
        if (!executor.javaClass.name.startsWith(BackgroundWrites::class.java.name)) {
            return null
        }
        for (field in executor.javaClass.declaredFields) {
            val value = runCatching {
                field.isAccessible = true
                field.get(executor)
            }.getOrNull()
            if (value is ThreadPoolExecutor) {
                return value
            }
            if (value is Executor && value !== executor) {
                unwrapThreadPool(value)?.let { return it }
            }
        }
        return null
    }
}
