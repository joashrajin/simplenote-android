package com.automattic.simplenote.utils.crashlogging

import android.app.Application
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.crashlogging.CrashLogging
import com.automattic.android.tracks.crashlogging.JsException
import com.automattic.android.tracks.crashlogging.JsExceptionCallback
import com.automattic.simplenote.utils.PrefUtils
import io.sentry.IScopes
import io.sentry.Integration
import io.sentry.Sentry
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroidOptions
import io.sentry.android.core.cache.AndroidEnvelopeCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ConsentedCrashLoggingTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val preferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val sentry = mock<CrashLogging>()
    private val close = mock<() -> Unit>()
    private val discard = mock<() -> Unit>()
    private val skipAnrs = mock<() -> Unit>()
    private val crashLogging = ConsentedCrashLogging(sentry, preferences, close, discard, skipAnrs)

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
    }

    private fun choose(enabled: Boolean) {
        preferences.edit().putBoolean(PrefUtils.PREF_ANALYTICS, enabled).commit()
    }

    private fun report() {
        crashLogging.recordEvent("event", "category")
        crashLogging.recordException(RuntimeException(), "category")
        crashLogging.sendReport(RuntimeException(), emptyMap(), "message")
    }

    @Test
    fun startsAtOnceWhileSharingIsOnAndKeepsWhatIsStored() {
        crashLogging.initialize()

        verify(sentry).initialize()
        verifyNoInteractions(close, discard, skipAnrs)
    }

    @Test
    fun doesNotStartWhileSharingIsOffAndDiscardsWhatIsStored() {
        choose(false)

        crashLogging.initialize()
        report()

        verifyNoInteractions(sentry, close)
        verify(discard).invoke()
    }

    @Test
    fun switchingOffClosesBeforeDiscardingAndStopsReporting() {
        crashLogging.initialize()
        clearInvocations(sentry)

        choose(false)
        report()

        inOrder(close, discard) {
            verify(close).invoke()
            verify(discard).invoke()
        }
        verifyNoInteractions(sentry)
    }

    @Test
    fun switchingOnStartsAfterDiscardingAndReports() {
        choose(false)
        crashLogging.initialize()
        clearInvocations(discard)

        choose(true)
        report()

        inOrder(discard, skipAnrs, sentry) {
            verify(discard).invoke()
            verify(skipAnrs).invoke()
            verify(sentry).initialize()
        }
        verify(sentry).recordEvent("event", "category")
        verify(sentry).recordException(any(), anyOrNull())
        verify(sentry).sendReport(any(), any(), anyOrNull())
    }

    @Test
    fun startsAgainAfterEachTimeItWasSwitchedOff() {
        crashLogging.initialize()

        choose(false)
        choose(true)
        choose(false)

        verify(sentry, times(2)).initialize()
        verify(close, times(2)).invoke()
    }

    @Test
    fun clearedPreferencesStartItAgain() {
        choose(false)
        crashLogging.initialize()

        preferences.edit().clear().commit()

        verify(sentry).initialize()
    }

    @Test
    fun anotherPreferenceChangesNothing() {
        crashLogging.initialize()

        preferences.edit().putBoolean("another", true).commit()

        verify(sentry, times(1)).initialize()
        verify(close, never()).invoke()
    }

    @Test
    fun aJavaScriptReportIsAnsweredAsNotSentWhileItDoesNotRun() {
        val exception = mock<JsException>()
        val callback = mock<JsExceptionCallback>()
        choose(false)
        crashLogging.initialize()

        crashLogging.sendJavaScriptReport(exception, callback)

        verify(callback).onReportSent(false)
        verifyNoInteractions(sentry)
    }

    @Test
    fun discardingDeletesWhatIsStoredToSendAndKeepsTheAnrMarker() {
        val folder = File(context.cacheDir, "sentry/hash/outbox").apply { mkdirs() }
        val stored = listOf(
            File(folder.parentFile, "a.envelope"),
            File(folder.parentFile, "session.json"),
            File(folder, "b.envelope"),
        )
        val marker = File(folder.parentFile, "last_anr_report")
        val other = File(context.cacheDir, "other")
        (stored + marker + other).forEach { it.writeText("x") }

        discardStoredReports(context.cacheDir)

        assertEquals(emptyList<File>(), stored.filter { it.exists() })
        assertTrue(marker.exists())
        assertTrue(other.exists())
    }

    // Read back with Sentry's own reader, which decides what it sends
    @Test
    fun anrsFromBeforeNowAreMarkedAsReportedInEveryStoredFolder() {
        val folders = listOf("one", "two").map { File(context.cacheDir, "sentry/$it").apply { mkdirs() } }
        File(folders.first(), "last_anr_report").writeText("1")

        skipEarlierAnrs(context.cacheDir, now = 1_234L)

        folders.forEach { folder ->
            val options = SentryAndroidOptions().apply { cacheDirPath = folder.absolutePath }
            assertEquals(1_234L, AndroidEnvelopeCache.lastReportedAnr(options))
        }
    }

    @Test
    fun skippingAnrsWithNothingStoredDoesNothing() {
        skipEarlierAnrs(context.cacheDir)

        assertFalse(File(context.cacheDir, "sentry").exists())
    }

    // Sentry's network callback is unregistered by a task that closing hands to Sentry's executor
    @Test
    fun closingLetsATaskHandedOverWhileClosingFinish() {
        val finished = AtomicBoolean()

        closeSentryWithTask {
            Thread.sleep(5)
            finished.set(true)
        }

        assertTrue(finished.get())
    }

    @Test
    fun closingDoesNotWaitLongForATaskThatHangs() {
        val started = System.nanoTime()

        closeSentryWithTask { Thread.sleep(10_000) }

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000)
    }

    private fun closeSentryWithTask(task: () -> Unit) {
        Sentry.init { options ->
            options.dsn = "https://key@localhost/1"
            options.addIntegration(ClosingTask(task))
        }
        closeSentry()
    }

    private class ClosingTask(private val task: () -> Unit) : Integration, Closeable {
        private lateinit var options: SentryOptions

        override fun register(scopes: IScopes, options: SentryOptions) {
            this.options = options
        }

        override fun close() {
            options.executorService.submit(Runnable { task() })
        }
    }

    @Test
    fun discardingWithNothingStoredDoesNothing() {
        discardStoredReports(context.cacheDir)

        assertFalse(File(context.cacheDir, "sentry").exists())
    }
}
