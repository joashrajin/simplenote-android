package com.automattic.simplenote

import androidx.appcompat.app.AppCompatDelegate
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * AppCompat keeps a process-wide list of the activities that were created and never destroyed, and recreates them all
 * when the default night mode changes, as launching a themed activity can do. A recreated activity from an earlier
 * test runs against the current test's application, which fails, for example, when it needs Hilt and that application
 * has none. Emptying the list before each test leaves only the test's own activities in it.
 */
class ForgetActivitiesBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val field = AppCompatDelegate::class.java.getDeclaredField("sActivityDelegates")
        field.isAccessible = true
        (field.get(null) as MutableCollection<*>).clear()
    }
}
