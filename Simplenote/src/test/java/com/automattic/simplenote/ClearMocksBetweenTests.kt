package com.automattic.simplenote

import org.mockito.Mockito
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Robolectric finds this through META-INF/services and runs it before each test sets up its application.
 *
 * Mockito keeps every mock's recorded calls and stubbing until the mock is collected, but a mock that a recorded call
 * or stubbing reaches can never be collected: an activity given a mock Simperium and passed back to it as a listener
 * keeps the mock, and so the activity, its application and their themes, for the rest of the run. No test keeps a
 * mock from one test to the next, so clearing them all before each test lets the previous test's activities go.
 */
class ClearMocksBetweenTests : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        Mockito.framework().clearInlineMocks()
    }
}
