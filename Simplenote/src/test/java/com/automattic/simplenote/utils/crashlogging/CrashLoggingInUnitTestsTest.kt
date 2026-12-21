package com.automattic.simplenote.utils.crashlogging

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.crashlogging.CrashLoggingProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CrashLoggingInUnitTestsTest {
    // robolectric.properties registers ShadowSentryErrorTrackerWrapper for every unit test, so starting crash logging
    // starts no Sentry, whose file observer thread would hold the test's application for the rest of the run.
    @Test
    fun startingCrashLoggingStartsNoSentry() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val cancelledScope = CoroutineScope(Job().apply { cancel() })

        CrashLoggingProvider.createInstance(application, mock(), cancelledScope).initialize()

        // Sentry is not on the test compile classpath, only at run time.
        val sentry = Class.forName("io.sentry.Sentry")
        assertFalse(sentry.getMethod("isEnabled").invoke(null) as Boolean)
    }
}
