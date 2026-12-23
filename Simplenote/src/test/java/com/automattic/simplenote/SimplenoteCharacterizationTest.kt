package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTrackerNosara
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.AppLog
import com.simperium.Simperium
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.User
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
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
 * the analytics trackers and pending metadata, the app lock, the AppLog headers and entries, the
 * AppCompat vector flag, and the static instance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteCharacterizationTest {
    private lateinit var trackersSnapshot: List<Any?>
    private var pendingUsernameSnapshot: String? = null
    private var hasPendingMetadataSnapshot: Boolean = false
    private lateinit var isAnalyticsEnabledSnapshot: () -> Boolean
    private var appLockSnapshot: AbstractAppLock? = null
    private var vectorsFromResourcesSnapshot: Boolean = false
    private lateinit var appLogHeadersSnapshot: Map<Any?, Any?>
    private lateinit var appLogEntriesSnapshot: List<Any?>

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        trackersSnapshot = (analyticsField("TRACKERS").get(null) as MutableList<Any?>).toList()
        pendingUsernameSnapshot = analyticsField("pendingUsername").get(null) as String?
        hasPendingMetadataSnapshot = analyticsField("hasPendingMetadata").get(null) as Boolean
        isAnalyticsEnabledSnapshot = AnalyticsTracker.isAnalyticsEnabled
        appLockSnapshot = AppLockManager.getInstance().getAppLock()
        vectorsFromResourcesSnapshot = AppCompatDelegate.isCompatVectorFromResourcesEnabled()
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
        AnalyticsTracker.isAnalyticsEnabled = isAnalyticsEnabledSnapshot
        AppLockManager.getInstance().setCurrentAppLock(appLockSnapshot)
        AppCompatDelegate.setCompatVectorFromResourcesEnabled(vectorsFromResourcesSnapshot)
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
        assertEquals(2, Simplenote.INTENT_EDIT_NOTE)
        assertEquals(1, Simplenote.INTENT_PREFERENCES)
        assertEquals(60_000, Simplenote.ONE_MINUTE_MILLIS)
        assertEquals(10_000, Simplenote.TEN_SECONDS_MILLIS)
        assertEquals(20_000, Simplenote.TWENTY_SECONDS_MILLIS)

        listOf(
            "DELETED_NOTE_ID", "SELECTED_NOTE_ID", "SCROLL_POSITION_PREFERENCES",
            "SYNC_TIME_PREFERENCES", "TAG", "INTENT_EDIT_NOTE", "INTENT_PREFERENCES",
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

        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use { constructions ->
                app.onCreate()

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
                assertTrue(AppCompatDelegate.isCompatVectorFromResourcesEnabled())
            }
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
    fun lifecycleMonitor_doesNotImplementComponentCallbacks2() {
        val harness = createLifecycleHarness()
        assertFalse(harness.monitor is ComponentCallbacks2)
    }

    @Test
    fun foregroundResume_clearsBackgroundFlagStartsBucketsAndTracksAppOpened() {
        val harness = createLifecycleHarness()
        val activity = mockActivity(changingConfigurations = false)

        harness.monitor.onActivityStarted(activity)
        harness.monitor.onActivityResumed(activity)

        assertFalse(harness.app.isInBackground)
        verify(harness.tracker).track(
            AnalyticsTracker.Stat.APPLICATION_OPENED,
            AnalyticsTracker.CATEGORY_USER,
            "application_opened",
            null,
        )
        verify(harness.accountBucket).start()
        verify(harness.preferencesBucket).start()
        verify(harness.notesBucket).start()
        verify(harness.tagsBucket).start()
        val log = AppLog.get()
        assertTrue(log.contains("App opened"))
        assertTrue(log.contains("Started account bucket (${activity.javaClass.simpleName})"))
        assertTrue(log.contains("Started preference bucket (${activity.javaClass.simpleName})"))
        assertTrue(log.contains("Started note bucket (${activity.javaClass.simpleName})"))
        assertTrue(log.contains("Started tag bucket (${activity.javaClass.simpleName})"))
    }

    @Test
    fun multiActivityTransition_doesNotBackgroundUntilLastActivityStops() {
        val harness = createLifecycleHarness()
        val firstActivity = mockActivity(changingConfigurations = false)
        val secondActivity = mockActivity(changingConfigurations = false)

        harness.monitor.onActivityStarted(firstActivity)
        harness.monitor.onActivityResumed(firstActivity)
        harness.monitor.onActivityStarted(secondActivity)
        harness.monitor.onActivityResumed(secondActivity)
        harness.monitor.onActivityStopped(firstActivity)

        assertFalse(harness.app.isInBackground)
        assertTrue(harness.syncWorkInfos().isEmpty())
        verify(harness.tracker, never()).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )
        shadowOf(Looper.getMainLooper()).idleFor(Simplenote.TEN_SECONDS_MILLIS.toLong(), TimeUnit.MILLISECONDS)
        verify(harness.notesBucket, never()).stop()

        harness.monitor.onActivityStopped(secondActivity)

        assertTrue(harness.app.isInBackground)
        assertEquals(WorkInfo.State.ENQUEUED, harness.syncWorkInfos().single().state)
        verify(harness.tracker).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )
        verify(harness.tracker).flush()
        shadowOf(Looper.getMainLooper()).idleFor(Simplenote.TEN_SECONDS_MILLIS.toLong(), TimeUnit.MILLISECONDS)
        verify(harness.accountBucket).stop()
        verify(harness.notesBucket).stop()
        verify(harness.tagsBucket).stop()
        verify(harness.preferencesBucket).stop()
    }

    @Test
    fun configurationChangeStop_keepsAppInForegroundAndPreservesActivityCount() {
        val harness = createLifecycleHarness()
        val rotatingActivity = mockActivity(changingConfigurations = true)

        harness.monitor.onActivityStarted(rotatingActivity)
        harness.monitor.onActivityResumed(rotatingActivity)
        harness.monitor.onActivityStopped(rotatingActivity)

        assertFalse(harness.app.isInBackground)
        assertTrue(harness.syncWorkInfos().isEmpty())
        verify(harness.tracker, never()).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )
        shadowOf(Looper.getMainLooper()).idleFor(Simplenote.TEN_SECONDS_MILLIS.toLong(), TimeUnit.MILLISECONDS)
        verify(harness.notesBucket, never()).stop()

        val recreatedActivity = mockActivity(changingConfigurations = false)
        harness.monitor.onActivityStarted(recreatedActivity)
        harness.monitor.onActivityResumed(recreatedActivity)
        harness.monitor.onActivityStopped(recreatedActivity)

        assertTrue(harness.app.isInBackground)
        assertEquals(WorkInfo.State.ENQUEUED, harness.syncWorkInfos().single().state)
    }

    @Test
    fun lastActivityBackgrounding_schedulesSyncWorkerStopsBucketsAfterDelayAndIgnoresExtraStops() {
        val harness = createLifecycleHarness()
        val activity = mockActivity(changingConfigurations = false)

        harness.monitor.onActivityStarted(activity)
        harness.monitor.onActivityResumed(activity)
        harness.monitor.onActivityStopped(activity)

        assertTrue(harness.app.isInBackground)
        val workInfo = harness.syncWorkInfos().single()
        assertEquals(WorkInfo.State.ENQUEUED, workInfo.state)
        assertTrue(workInfo.tags.contains("sync"))
        assertEquals(NetworkType.CONNECTED, workInfo.constraints.requiredNetworkType)
        assertEquals(Simplenote.TWENTY_SECONDS_MILLIS.toLong(), workInfo.initialDelayMillis)
        assertNotNull(workInfo.periodicityInfo)

        verify(harness.tracker, times(1)).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )
        verify(harness.tracker, times(1)).flush()
        assertTrue(AppLog.get().contains("App closed"))

        // Repeated or unbalanced stop callbacks must not underflow the counter or enqueue duplicate work.
        harness.monitor.onActivityStopped(activity)
        assertEquals(1, harness.syncWorkInfos().size)
        verify(harness.tracker, times(1)).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )

        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idleFor(Simplenote.TEN_SECONDS_MILLIS - 1L, TimeUnit.MILLISECONDS)
        verify(harness.accountBucket, never()).stop()
        verify(harness.notesBucket, never()).stop()
        verify(harness.tagsBucket, never()).stop()
        verify(harness.preferencesBucket, never()).stop()

        mainLooper.idleFor(1L, TimeUnit.MILLISECONDS)
        verify(harness.accountBucket).stop()
        verify(harness.notesBucket).stop()
        verify(harness.tagsBucket).stop()
        verify(harness.preferencesBucket).stop()
        val log = AppLog.get()
        assertTrue(log.contains("Stopped account bucket (Simplenote)"))
        assertTrue(log.contains("Stopped note bucket (Simplenote)"))
        assertTrue(log.contains("Stopped tag bucket (Simplenote)"))
        assertTrue(log.contains("Stopped preference bucket (Simplenote)"))

        // Counter stayed floored at zero so a subsequent foreground-background cycle still works.
        clearInvocations(harness.tracker)
        harness.monitor.onActivityStarted(activity)
        harness.monitor.onActivityResumed(activity)
        assertFalse(harness.app.isInBackground)
        harness.monitor.onActivityStopped(activity)
        assertTrue(harness.app.isInBackground)
        verify(harness.tracker, times(1)).track(
            AnalyticsTracker.Stat.APPLICATION_CLOSED,
            AnalyticsTracker.CATEGORY_USER,
            "application_closed",
            null,
        )
    }

    @Test
    fun resumingBeforeTenSecondDelay_cancelsDelayedBucketStopAndSyncWork() {
        val harness = createLifecycleHarness()
        val activity = mockActivity(changingConfigurations = false)

        harness.monitor.onActivityStarted(activity)
        harness.monitor.onActivityResumed(activity)
        harness.monitor.onActivityStopped(activity)

        assertTrue(harness.app.isInBackground)
        assertEquals(WorkInfo.State.ENQUEUED, harness.syncWorkInfos().single().state)

        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idleFor(Simplenote.TEN_SECONDS_MILLIS / 2L, TimeUnit.MILLISECONDS)

        harness.monitor.onActivityStarted(activity)
        harness.monitor.onActivityResumed(activity)

        assertFalse(harness.app.isInBackground)
        assertEquals(WorkInfo.State.CANCELLED, harness.syncWorkInfos().single().state)

        mainLooper.idleFor(Simplenote.TEN_SECONDS_MILLIS.toLong(), TimeUnit.MILLISECONDS)
        verify(harness.accountBucket, never()).stop()
        verify(harness.notesBucket, never()).stop()
        verify(harness.tagsBucket, never()).stop()
        verify(harness.preferencesBucket, never()).stop()
    }

    @Test
    fun onConfigurationChanged_logsLayoutInfo() {
        val harness = createLifecycleHarness()
        synchronized(appLogLock()) {
            appLogEntries().clear()
        }

        harness.app.onConfigurationChanged(Configuration())

        assertTrue(AppLog.get().contains("LAYOUT"))
    }

    private class LifecycleHarness(
        val app: Simplenote,
        val monitor: Application.ActivityLifecycleCallbacks,
        val tracker: AnalyticsTrackerNosara,
        val accountBucket: Bucket<Account>,
        val notesBucket: Bucket<Note>,
        val tagsBucket: Bucket<Tag>,
        val preferencesBucket: Bucket<Preferences>,
    ) {
        fun syncWorkInfos(): List<WorkInfo> =
            WorkManager.getInstance(app.applicationContext).getWorkInfosForUniqueWork("sync").get()
    }

    @Suppress("UNCHECKED_CAST")
    private fun createLifecycleHarness(): LifecycleHarness {
        val app = newAttachedApp()
        WorkManagerTestInitHelper.initializeTestWorkManager(app.applicationContext)
        AnalyticsTracker.isAnalyticsEnabled = { true }

        val simperium = mock<Simperium>()
        whenever(simperium.getUser()).thenReturn(mock<User>())
        app.mSimperium = simperium

        val accountBucket = mock<Bucket<Account>>()
        val notesBucket = mock<Bucket<Note>>()
        val tagsBucket = mock<Bucket<Tag>>()
        val preferencesBucket = mock<Bucket<Preferences>>()
        val buckets = mock<SimperiumBuckets>()
        whenever(buckets.account).thenReturn(accountBucket)
        whenever(buckets.notes).thenReturn(notesBucket)
        whenever(buckets.tags).thenReturn(tagsBucket)
        whenever(buckets.preferences).thenReturn(preferencesBucket)
        app.mBuckets = buckets

        lateinit var tracker: AnalyticsTrackerNosara
        Mockito.mockStatic(AccountStreams::class.java).use {
            Mockito.mockConstruction(AnalyticsTrackerNosara::class.java).use { constructions ->
                app.onCreate()
                tracker = constructions.constructed().single()
            }
        }

        val callbacksField = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks").apply {
            isAccessible = true
        }
        val callbacks = callbacksField.get(app) as List<Application.ActivityLifecycleCallbacks>
        val monitor = callbacks.single { it.javaClass.simpleName == "ApplicationLifecycleMonitor" }

        return LifecycleHarness(
            app = app,
            monitor = monitor,
            tracker = tracker,
            accountBucket = accountBucket,
            notesBucket = notesBucket,
            tagsBucket = tagsBucket,
            preferencesBucket = preferencesBucket,
        )
    }

    private fun mockActivity(changingConfigurations: Boolean): Activity =
        mock<Activity>().also {
            whenever(it.isChangingConfigurations).thenReturn(changingConfigurations)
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
