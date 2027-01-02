package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.os.CancellationSignal
import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTrackerNosara
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.android.DatabaseMaintenance
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.User
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.TimeUnit

/**
 * Characterization tests for the [Simplenote] application class. They pin the public static
 * contract (constants, [Simplenote.analyticsIsEnabled]), the observable instance helpers, and the
 * initialization order of [Simplenote.onCreate] without modifying production code.
 *
 * [Simplenote] is bytecode-transformed by the Hilt Gradle plugin to extend the generated
 * `Hilt_Simplenote`, whose `onCreate()` runs field injection. These tests attach a manually built
 * instance and set the generated `injected` flag so `super.onCreate()` skips Dagger injection;
 * [hiltStillGeneratesTheInjectionGuard] fails first, and says why, if Hilt stops generating it.
 * The collaborators `onCreate()` touches are replaced with mocks.
 *
 * Every piece of process-wide state the tests or `onCreate()` change is snapshotted and restored:
 * the analytics trackers and pending metadata, the app lock, the AppLog headers and entries, and
 * the static instance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteCharacterizationTest {
    private lateinit var trackersSnapshot: List<Any?>
    private var pendingUsernameSnapshot: String? = null
    private var hasPendingMetadataSnapshot: Boolean = false
    private var appLockSnapshot: AbstractAppLock? = null
    private var nightModeSnapshot: Int = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
    private lateinit var appLogHeadersSnapshot: Map<Any?, Any?>
    private lateinit var appLogEntriesSnapshot: List<Any?>

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        trackersSnapshot = (analyticsField("TRACKERS").get(null) as MutableList<Any?>).toList()
        pendingUsernameSnapshot = analyticsField("pendingUsername").get(null) as String?
        hasPendingMetadataSnapshot = analyticsField("hasPendingMetadata").get(null) as Boolean
        appLockSnapshot = AppLockManager.getInstance().getAppLock()
        nightModeSnapshot = AppCompatDelegate.getDefaultNightMode()
        synchronized(appLogLock()) {
            appLogHeadersSnapshot = LinkedHashMap(appLogHeaders())
            appLogEntriesSnapshot = appLogEntries().toList()
        }
        setSInstance(null)
    }

    @After
    @Suppress("UNCHECKED_CAST")
    fun tearDown() {
        val liveTrackers = analyticsField("TRACKERS").get(null) as MutableList<Any?>
        liveTrackers.clear()
        liveTrackers.addAll(trackersSnapshot)
        analyticsField("pendingUsername").set(null, pendingUsernameSnapshot)
        analyticsField("hasPendingMetadata").set(null, hasPendingMetadataSnapshot)
        AppLockManager.getInstance().setCurrentAppLock(appLockSnapshot)
        AppCompatDelegate.setDefaultNightMode(nightModeSnapshot)
        synchronized(appLogLock()) {
            appLogHeaders().apply {
                clear()
                putAll(appLogHeadersSnapshot)
            }
            appLogEntries().apply {
                clear()
                addAll(appLogEntriesSnapshot)
            }
        }
        setSInstance(null)
    }

    @Test
    fun hiltStillGeneratesTheInjectionGuard() {
        val generated = checkNotNull(Simplenote::class.java.superclass)
        assertEquals("Hilt_Simplenote", generated.simpleName)
        assertEquals(Boolean::class.javaPrimitiveType, generated.getDeclaredField("injected").type)
    }

    @Test
    fun publicStaticConstants_haveExpectedValuesAndModifiers() {
        assertEquals("deletedNoteId", Simplenote.DELETED_NOTE_ID)
        assertEquals("selectedNoteId", Simplenote.SELECTED_NOTE_ID)
        assertEquals("scroll_position", Simplenote.SCROLL_POSITION_PREFERENCES)
        assertEquals("sync_time", Simplenote.SYNC_TIME_PREFERENCES)
        assertEquals("Simplenote", Simplenote.TAG)
        assertEquals(60_000, Simplenote.ONE_MINUTE_MILLIS)
        assertEquals(10_000, Simplenote.TEN_SECONDS_MILLIS)
        assertEquals(20_000, Simplenote.TWENTY_SECONDS_MILLIS)

        listOf(
            "DELETED_NOTE_ID", "SELECTED_NOTE_ID", "SCROLL_POSITION_PREFERENCES",
            "SYNC_TIME_PREFERENCES", "TAG",
            "ONE_MINUTE_MILLIS", "TEN_SECONDS_MILLIS", "TWENTY_SECONDS_MILLIS",
        ).forEach { name ->
            val modifiers = Simplenote::class.java.getField(name).modifiers
            assertTrue(Modifier.isPublic(modifiers))
            assertTrue(Modifier.isStatic(modifiers))
            assertTrue(Modifier.isFinal(modifiers))
        }
    }

    @Test
    fun bucketsAreInitialized_reflectsTheBucketsField() {
        val app = Simplenote()
        assertFalse(app.bucketsAreInitialized())
        app.mBuckets = mock<SimperiumBuckets>()
        assertTrue(app.bucketsAreInitialized())
    }

    @Test
    fun isInBackground_defaultsToTrue() {
        assertTrue(Simplenote().isInBackground)
    }

    @Test
    fun analyticsIsEnabled_returnsTrueWhenTheInstanceHasNoBuckets() {
        // Complements SimplenoteAnalyticsBridgeTest, which pins the pre-init (null instance) case.
        setSInstance(Simplenote())
        assertTrue(Simplenote.analyticsIsEnabled())
    }

    @Test
    fun onCreate_initializesApplicationStateInOrder() {
        val app = newAttachedApp()
        val simperium = mock<Simperium>()
        val user = mock<User>()
        whenever(simperium.getUser()).thenReturn(user)
        whenever(user.email).thenReturn("user@example.com")

        var sInstanceAtHeartbeat: Any? = null
        doAnswer {
            sInstanceAtHeartbeat = simplenoteField("sInstance").get(null)
            null
        }.whenever(simperium).addHeartbeatListener(any())

        app.mSimperium = simperium

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use { constructions ->
                app.onCreate()

                // A logout that a step failed in is finished at this start.
                accountStreams.verify { AccountStreams.finishLogout(anyOrNull()) }

                // sInstance is assigned before the heartbeat listener is registered.
                assertSame(app, sInstanceAtHeartbeat)
                assertTrue(AppLockManager.getInstance().getAppLock() is SimplenoteAppLock)

                val tracker = constructions.constructed().single()
                Mockito.verify(tracker).refreshMetadata("user@example.com")

                val log = AppLog.get()
                assertTrue(log.contains("Device:"))
                assertTrue(log.contains("Email: user@example.com"))
                assertTrue(log.contains("Notes: ?"))
                assertTrue(log.contains("Tags: ?"))
                assertTrue(log.contains("LAYOUT"))

                assertFalse(app.bucketsAreInitialized())
                assertTrue(app.isInBackground)
            }
        }
    }

    @Test
    fun onCreate_setsTheThemesNightModeBeforeAnyScreenIsAttached() {
        val modes = mapOf(
            "0" to AppCompatDelegate.MODE_NIGHT_NO,
            "1" to AppCompatDelegate.MODE_NIGHT_YES,
            "2" to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            null to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        )
        modes.forEach { (theme, mode) ->
            PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication()).edit()
                .putString(PrefUtils.PREF_THEME, theme)
                .commit()
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_UNSPECIFIED)

            createApp()

            assertEquals("theme $theme", mode, AppCompatDelegate.getDefaultNightMode())
        }
    }

    @Test
    fun missedHeartbeatIsLoggedOneTimeoutAfterTheLastBeat() {
        val app = newAttachedApp()
        val simperium = mock<Simperium>()
        whenever(simperium.getUser()).thenReturn(mock<User>())
        app.mSimperium = simperium

        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use {
                app.onCreate()
            }
        }
        val timeout = WebSocketManager.HEARTBEAT_INTERVAL * 2L
        val mainLooper = shadowOf(Looper.getMainLooper())

        app.onBeat()
        assertTrue(AppLog.get().contains("Heartbeat received"))
        mainLooper.idleFor(timeout - 1, TimeUnit.MILLISECONDS)
        assertFalse(AppLog.get().contains("Heartbeat stopped"))

        mainLooper.idleFor(1, TimeUnit.MILLISECONDS)
        assertTrue(AppLog.get().contains("Heartbeat stopped"))
    }

    @Test
    fun onTerminate_removesTheTrackerOnCreateRegistered() {
        val app = newAttachedApp()
        val simperium = mock<Simperium>()
        whenever(simperium.getUser()).thenReturn(mock<User>())
        app.mSimperium = simperium

        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use { constructions ->
                app.onCreate()
                val tracker = constructions.constructed().single()
                assertTrue(liveTrackers().contains(tracker))

                app.onTerminate()

                assertFalse(liveTrackers().contains(tracker))
            }
        }
    }

    @Test
    fun onTrimMemoryUiHidden_flushesBufferedSyncTimes() {
        val app = newAttachedApp()
        val simperium = mock<Simperium>()
        val buckets = mock<SimperiumBuckets>()
        whenever(simperium.getUser()).thenReturn(mock<User>())
        app.mSimperium = simperium
        app.mBuckets = buckets

        WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication())

        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use {
                Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use {
                    app.onCreate()
                    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                    Mockito.verify(buckets).flushSyncTimes()
                }
            }
        }
    }

    @Test
    fun theWidgetsAreRefreshedOnceTheAppHasLeftTheScreen() {
        val app = createAppWithAWidget()
        val first = Robolectric.buildActivity(Activity::class.java).get()
        val second = Robolectric.buildActivity(Activity::class.java).get()

        app.dispatch("dispatchActivityStarted", first)
        app.dispatch("dispatchActivityStarted", second)
        app.dispatch("dispatchActivityStopped", first)
        assertEquals(0, widgetRefreshes())

        app.dispatch("dispatchActivityStopped", second)
        idleFor(0)
        assertEquals("at once", 1, widgetRefreshes())
        idleFor(3_000)
        assertEquals("once the launcher has surely settled", 2, widgetRefreshes())
    }

    @Test
    fun theSecondWidgetRefreshIsDroppedWhenTheAppIsSoonBack() {
        val app = createAppWithAWidget()
        val activity = Robolectric.buildActivity(Activity::class.java).get()

        app.dispatch("dispatchActivityStarted", activity)
        app.dispatch("dispatchActivityStopped", activity)
        idleFor(0)
        app.dispatch("dispatchActivityStarted", activity)
        idleFor(3_000)

        assertEquals(1, widgetRefreshes())
    }

    @Test
    fun theWidgetsAreNotRefreshedWhileTheScreenIsRebuilt() {
        val app = createAppWithAWidget()
        val activity = mock<Activity> { on { isChangingConfigurations } doReturn true }

        app.dispatch("dispatchActivityStarted", activity)
        app.dispatch("dispatchActivityStopped", activity)
        idleFor(3_000)

        assertEquals(0, widgetRefreshes())
    }

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    private fun createAppWithAWidget(): Simplenote {
        val context = RuntimeEnvironment.getApplication()
        val widgets = shadowOf(AppWidgetManager.getInstance(context))
        widgets.setAllowedToBindAppWidgets(true)
        AppWidgetManager.getInstance(context)
            .bindAppWidgetIdIfAllowed(42, ComponentName(context, NoteListWidgetDark::class.java))
        shadowOf(context).clearRegisteredReceivers()
        val app = createApp()
        app.mBuckets = mock<SimperiumBuckets> { on { notes } doReturn mock<Bucket<Note>>() }
        app.databaseMaintenance = mock<DatabaseMaintenance>()
        shadowOf(context).clearBroadcastIntents()
        return app
    }

    private fun widgetRefreshes(): Int = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        .count { it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE }

    private fun Simplenote.dispatch(method: String, activity: Activity) {
        Application::class.java.getDeclaredMethod(method, Activity::class.java)
            .apply { isAccessible = true }
            .invoke(this, activity)
    }

    private fun createApp(): Simplenote {
        val app = newAttachedApp()
        val simperium = mock<Simperium>()
        whenever(simperium.getUser()).thenReturn(mock<User>())
        app.mSimperium = simperium

        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use {
                app.onCreate()
            }
        }
        return app
    }

    private fun newAttachedApp(): Simplenote {
        val app = Simplenote()
        val base = RuntimeEnvironment.getApplication().baseContext
        Application::class.java.getDeclaredMethod("attach", Context::class.java)
            .apply { isAccessible = true }
            .invoke(app, base)
        // See hiltStillGeneratesTheInjectionGuard: Hilt_Simplenote.onCreate injects unless this is set.
        checkNotNull(Simplenote::class.java.superclass).getDeclaredField("injected")
            .apply { isAccessible = true }
            .setBoolean(app, true)
        app.databaseMaintenance = mock<DatabaseMaintenance> { on { onHidden() } doReturn CancellationSignal() }
        return app
    }

    private fun setSInstance(value: Simplenote?) {
        simplenoteField("sInstance").set(null, value)
    }

    private fun appLogField(name: String): Field =
        AppLog::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun appLogLock(): Any = appLogField("LOCK").get(AppLog)!!

    @Suppress("UNCHECKED_CAST")
    private fun appLogHeaders(): MutableMap<Any?, Any?> = appLogField("mHeaders").get(AppLog) as MutableMap<Any?, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun appLogEntries(): MutableCollection<Any?> = appLogField("mQueue").get(AppLog) as MutableCollection<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun liveTrackers(): List<Any?> = analyticsField("TRACKERS").get(null) as List<Any?>

    private fun analyticsField(name: String): Field {
        return AnalyticsTracker::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    private fun simplenoteField(name: String): Field {
        return Simplenote::class.java.getDeclaredField(name).apply { isAccessible = true }
    }
}
