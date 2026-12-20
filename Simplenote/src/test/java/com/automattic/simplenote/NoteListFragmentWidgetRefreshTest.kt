package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFragmentWidgetRefreshTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun refreshListFromNavDoesNotBroadcastWidgetUpdates() {
        val app = appContext()
        val widgetManager = AppWidgetManager.getInstance(app)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(42, ComponentName(app, NoteListWidgetDark::class.java))

        val activity = launchActivity()
        val fragment = activity.getNoteListFragment()
        shadowOf(app).clearBroadcastIntents()

        fragment.refreshList(fromNav = true)
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

        val widgetBroadcasts = shadowOf(app).broadcastIntents.filter {
            it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE
        }
        assertTrue(widgetBroadcasts.isEmpty())
    }

    @Test
    fun refreshListNotFromNavBroadcastsWidgetUpdates() {
        val app = appContext()
        val widgetManager = AppWidgetManager.getInstance(app)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        val component = ComponentName(app, NoteListWidgetDark::class.java)
        widgetManager.bindAppWidgetIdIfAllowed(42, component)

        val activity = launchActivity()
        val fragment = activity.getNoteListFragment()
        shadowOf(app).clearBroadcastIntents()

        fragment.refreshList(fromNav = false)
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

        val widgetBroadcasts = shadowOf(app).broadcastIntents.filter {
            it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE
        }
        assertEquals(1, widgetBroadcasts.size)
        assertEquals(component, widgetBroadcasts.single().component)
    }

    private fun launchActivity(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller.get()
    }

    private fun appContext(): Application = ApplicationProvider.getApplicationContext()
}
