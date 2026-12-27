package com.automattic.simplenote

import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * RecyclerView's GapWorker keeps, for the thread, every list that was attached to a window and never detached. A test
 * that ends without destroying its activity leaves its list there, and with it the activity, its application and
 * their themes, for the rest of the run. Without a GapWorker, the next list makes a new one.
 */
class ForgetRecyclerViewsBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val field = Class.forName("androidx.recyclerview.widget.GapWorker").getDeclaredField("sGapWorker")
        field.isAccessible = true
        (field.get(null) as ThreadLocal<*>).remove()
    }
}
