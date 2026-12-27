package com.automattic.simplenote

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * Compose draws with one dispatcher for the whole process. It posts to the main looper once and then waits for that
 * message to run. Robolectric empties the looper between tests, so a test that ends while a message is still waiting,
 * as closing a screen with a Compose sheet does, would stop Compose drawing in every test after it. Forgetting that a
 * message was posted lets the next one be posted. What the dispatcher still has queued is kept and runs with it.
 */
class ResumeComposeBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        // Asking for the dispatcher would make it, and Android is not set up yet at this point.
        val lazyMain = field("Main\$delegate").get(null) as Lazy<*>
        if (!lazyMain.isInitialized()) return

        val dispatcher = (lazyMain.value as CoroutineContext)[ContinuationInterceptor]
        field("scheduledTrampolineDispatch").setBoolean(dispatcher, false)
        field("scheduledFrameDispatch").setBoolean(dispatcher, false)
    }

    private fun field(name: String) =
        AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }
}
