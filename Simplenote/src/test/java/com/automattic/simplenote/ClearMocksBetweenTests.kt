package com.automattic.simplenote

import android.view.animation.AnimationUtils
import androidx.appcompat.app.AppCompatDelegate
import org.mockito.Mockito
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * Mockito keeps every mock's recorded calls and stubbing until the mock is collected, but a mock that a recorded call
 * or stubbing reaches can never be collected: an activity given a mock Simperium and passed back to it as a listener
 * keeps the mock, and so the activity, its application and their themes, for the rest of the run. No test keeps a
 * mock from one test to the next, so clearing them all before each test lets the previous test's activities go.
 *
 * AppCompatDelegate also tracks active delegates in a static set of WeakReferences until onDestroy() or GC removes
 * them. Clearing that set before each test prevents AppCompatDelegate.setDefaultNightMode() from recreating an
 * undestroyed Hilt activity from an earlier test under a later test's non-Hilt Application.
 *
 * AnimationUtils also keeps a ThreadLocal AnimationState with lastReportedTimeMillis that outlives Robolectric's
 * SystemClock reset between tests. When an earlier test advances the clock by 25+ seconds and a later test starts a
 * smooth scroll (e.g. ViewPager2 / RecyclerView), a stale lastReportedTimeMillis causes the animation to spin the
 * looper forward until uptimeMillis catches up to the previous test's timestamp.
 *
 * The night mode itself is static too. A test that shows a screen under the light or dark setting leaves it on, and
 * the "night" and "notnight" qualifiers of a later test would then have no effect.
 */
class ClearMocksBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        Mockito.framework().clearInlineMocks()
        clearAppCompatActivityDelegates()
        clearAnimationUtilsState()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    private fun clearAnimationUtilsState() {
        runCatching {
            val state = AnimationUtils::class.java
                .getDeclaredField("sAnimationState")
                .apply { isAccessible = true }
                .get(null) as? ThreadLocal<*>
            state?.remove()
        }
    }

    private fun clearAppCompatActivityDelegates() {
        val lock = AppCompatDelegate::class.java
            .getDeclaredField("sActivityDelegatesLock")
            .apply { isAccessible = true }
            .get(null)
        val delegates = AppCompatDelegate::class.java
            .getDeclaredField("sActivityDelegates")
            .apply { isAccessible = true }
            .get(null) as? MutableCollection<*> ?: return
        if (lock != null) {
            synchronized(lock) { delegates.clear() }
        } else {
            delegates.clear()
        }
    }
}
