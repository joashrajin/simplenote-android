package com.automattic.simplenote.utils.crashlogging

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.crashlogging.CrashLoggingDataProvider
import com.automattic.android.tracks.crashlogging.CrashLoggingProvider
import com.automattic.android.tracks.crashlogging.CrashLoggingUser
import com.automattic.android.tracks.crashlogging.ErrorSampling
import com.automattic.android.tracks.crashlogging.EventLevel
import com.automattic.android.tracks.crashlogging.ExtraKnownKey
import com.automattic.android.tracks.crashlogging.PerformanceMonitoringConfig
import com.automattic.android.tracks.crashlogging.ReleaseName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CrashLoggingInUnitTestsTest {
    // robolectric.properties registers ShadowSentryErrorTrackerWrapper for every unit test, so starting crash logging
    // starts no Sentry, whose file observer thread would hold the test's application for the rest of the run. The
    // provider gives Sentry everything it needs to start, so without the shadow Sentry is enabled and this fails.
    @Test
    fun startingCrashLoggingStartsNoSentry() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val cancelledScope = CoroutineScope(Job().apply { cancel() })

        CrashLoggingProvider.createInstance(application, StartableDataProvider(), cancelledScope).initialize()

        // Sentry is not on the test compile classpath, only at run time.
        val sentry = Class.forName("io.sentry.Sentry")
        assertFalse(sentry.getMethod("isEnabled").invoke(null) as Boolean)
    }

    private class StartableDataProvider : CrashLoggingDataProvider {
        // A well-formed DSN on a domain that never resolves, so a real start sends nothing anywhere.
        override val sentryDSN: String = "https://key@example.invalid/1"
        override val buildType: String = "debug"
        override val releaseName: ReleaseName = ReleaseName.SetByTracksLibrary
        override val locale: Locale? = Locale.US
        override val enableCrashLoggingLogs: Boolean = false
        override val performanceMonitoringConfig: PerformanceMonitoringConfig = PerformanceMonitoringConfig.Disabled
        override val user: Flow<CrashLoggingUser?> = emptyFlow()
        override val applicationContextProvider: Flow<Map<String, String>> = emptyFlow()
        override val errorSampling: ErrorSampling = ErrorSampling.Disabled

        override fun shouldDropWrappingException(module: String, type: String, value: String): Boolean = false

        override fun crashLoggingEnabled(): Boolean = false

        override fun extraKnownKeys(): List<ExtraKnownKey> = emptyList()

        override fun provideExtrasForEvent(
            currentExtras: Map<ExtraKnownKey, String>,
            eventLevel: EventLevel,
        ): Map<ExtraKnownKey, String> = currentExtras
    }
}
