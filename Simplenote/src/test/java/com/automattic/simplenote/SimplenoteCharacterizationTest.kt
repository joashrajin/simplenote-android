package com.automattic.simplenote

import android.app.Application
import android.content.Context
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTrackerNosara
import com.automattic.simplenote.utils.AppLog
import com.simperium.Simperium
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * Characterization tests for the [Simplenote] application class. They pin the public static
 * contract (constants, [Simplenote.analyticsIsEnabled]), the observable instance helpers, and the
 * initialization order of [Simplenote.onCreate] without modifying production code.
 *
 * [Simplenote] is bytecode-transformed by the Hilt Gradle plugin to extend the generated
 * `Hilt_Simplenote`, whose `onCreate()` runs field injection. These tests attach a manually built
 * instance and flip the generated `injected` flag so `super.onCreate()` skips Dagger injection;
 * the collaborators `onCreate()` touches are replaced with mocks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteCharacterizationTest {
    private lateinit var trackersSnapshot: List<Any?>
    private var pendingUsernameSnapshot: String? = null
    private var hasPendingMetadataSnapshot: Boolean = false
    private var appLockSnapshot: AbstractAppLock? = null

    @Before
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        trackersSnapshot = (analyticsField("TRACKERS").get(null) as MutableList<Any?>).toList()
        pendingUsernameSnapshot = analyticsField("pendingUsername").get(null) as String?
        hasPendingMetadataSnapshot = analyticsField("hasPendingMetadata").get(null) as Boolean
        appLockSnapshot = AppLockManager.getInstance().getAppLock()
        setSInstance(null)
        AppLog.clearForTesting()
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
        AppLog.clearForTesting()
        setSInstance(null)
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
                assertNotNull(simplenoteField("mHeartbeatHandler").get(app))
                assertNotNull(simplenoteField("mHeartbeatRunnable").get(app))
            }
        }
    }

    private fun newAttachedApp(): Simplenote {
        val app = Simplenote()
        val base = RuntimeEnvironment.getApplication().baseContext
        Application::class.java.getDeclaredMethod("attach", Context::class.java)
            .apply { isAccessible = true }
            .invoke(app, base)
        checkNotNull(app.javaClass.superclass).getDeclaredField("injected")
            .apply { isAccessible = true }
            .setBoolean(app, true)
        return app
    }

    private fun setSInstance(value: Simplenote?) {
        simplenoteField("sInstance").set(null, value)
    }

    private fun analyticsField(name: String): Field {
        return AnalyticsTracker::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    private fun simplenoteField(name: String): Field {
        return Simplenote::class.java.getDeclaredField(name).apply { isAccessible = true }
    }
}