package com.automattic.simplenote

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.crashlogging.SimplenoteCrashLoggingDataProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlin.concurrent.thread

/**
 * One rule for every reader: without the synced preferences object, the analytics choice kept on the device
 * counts. A synced object always wins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AnalyticsKeptChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val kept = PreferenceManager.getDefaultSharedPreferences(context)
    private val bucket = mock<Bucket<Preferences>>()

    @Before
    fun setUp() {
        kept.edit().clear().commit()
    }

    private fun repository() =
        SimperiumPreferencesRepository(bucket, kept, Dispatchers.Unconfined, Dispatchers.Unconfined)

    private fun choose(enabled: Boolean) {
        kept.edit().putBoolean(PrefUtils.PREF_ANALYTICS, enabled).commit()
    }

    private fun keptValue() = kept.getBoolean(PrefUtils.PREF_ANALYTICS, true)

    private fun preferences(properties: JSONObject = JSONObject()): Preferences =
        Preferences.Schema().build(PREFERENCES_OBJECT_KEY, properties).also {
            it.bucket = bucket
            it.setServerVersion(0)
        }

    private fun Preferences.setServerVersion(version: Int, properties: JSONObject = JSONObject()) =
        ReflectionHelpers.setField(this, "mGhost", Ghost(PREFERENCES_OBJECT_KEY, version, properties))

    /** A stored object, and the version of it that the server last sent or accepted. */
    private fun stored(local: Boolean, server: Boolean): Preferences {
        val preferences = preferences(JSONObject().put("analytics_enabled", local))
        preferences.setServerVersion(1, JSONObject().put("analytics_enabled", server))
        doReturn(preferences).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
        return preferences
    }

    private fun isWaiting() = kept.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED)

    private fun chooseUnacknowledged(enabled: Boolean) {
        choose(enabled)
        kept.edit().putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true).commit()
    }

    private fun stored(): Preferences = preferences().also {
        doReturn(it).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
    }

    private fun synced(enabled: Boolean): Preferences =
        preferences(JSONObject().put("analytics_enabled", enabled)).also {
            it.setServerVersion(1, JSONObject().put("analytics_enabled", enabled))
            doReturn(it).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
        }

    private fun objectIsMissing(): Preferences {
        doThrow(BucketObjectMissingException()).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
        return preferences().also { whenever(bucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(it) }
    }

    private fun listener(): Bucket.Listener<Preferences> = argumentCaptor<Bucket.Listener<Preferences>>().run {
        verify(bucket).addListener(capture())
        firstValue
    }

    @Test
    fun anObjectMadeForARecentSearchStatesTheKeptOff() = runBlocking<Unit> {
        val created = objectIsMissing()
        choose(false)

        repository().addRecentSearch("query")

        assertFalse(created.analyticsEnabled)
    }

    @Test
    fun anObjectMadeWithSharingOnStatesNothing() = runBlocking<Unit> {
        val created = objectIsMissing()
        choose(true)

        repository().addRecentSearch("query")

        assertTrue(created.lacksAnalyticsChoice)
    }

    @Test
    fun withoutAnObjectTheStartValueAndTheReadFollowTheKeptOff() = runBlocking<Unit> {
        objectIsMissing()
        choose(false)

        val repository = repository()

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(repository.isAnalyticsEnabled())
        verify(bucket, never()).newObject(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun loggingOutKeepsTheKeptOff() {
        synced(false)
        val repository = repository()

        listener().onNetworkChange(bucket, Bucket.ChangeType.RESET, null)

        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun aRemovedOrDeletedObjectLeavesTheKeptOff() {
        val preferences = synced(false)
        val repository = repository()
        val listener = listener()

        listener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, PREFERENCES_OBJECT_KEY)
        assertFalse(repository.analyticsEnabledSnapshot())

        listener.onDeleteObject(bucket, preferences)
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun aSyncedObjectWinsOverTheKeptChoiceAndIsNotWritten() = runBlocking<Unit> {
        choose(false)
        synced(true)

        val repository = repository()

        assertTrue(repository.analyticsEnabledSnapshot())
        assertTrue(repository.isAnalyticsEnabled())
        repository.recentSearches()
        verify(bucket, never()).sync(any())
    }

    @Test
    fun anOffThatArrivedBySyncStaysOffOnceTheObjectIsGone() {
        synced(true)
        val repository = repository()
        val listener = listener()

        synced(false)
        listener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)
        assertFalse(keptValue())

        listener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun anObjectThatStatesNothingDoesNotReplaceTheKeptChoice() {
        choose(false)
        doReturn(preferences()).whenever(bucket).get(PREFERENCES_OBJECT_KEY)

        val repository = repository()

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(keptValue())
    }

    @Test
    fun aChoiceMadeWithNoObjectCountsAtOnce() {
        objectIsMissing()
        val repository = repository()

        choose(false)

        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun aKeptChoiceDoesNotOverrideAnObjectThatIsThere() {
        synced(true)
        val repository = repository()

        choose(false)

        assertTrue(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun anObjectWithoutAChoiceCountsAsTheKeptOff() = runBlocking<Unit> {
        stored()
        choose(false)

        val repository = repository()

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(repository.isAnalyticsEnabled())
        listener().onNetworkChange(bucket, Bucket.ChangeType.INDEX, null)
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun savingAnObjectWithoutAChoiceLeavesSharingOff() {
        val preferences = stored()
        choose(false)
        val repository = repository()

        listener().onSaveObject(bucket, preferences)

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(keptValue())
    }

    @Test
    fun openingSettingsWritesTheKeptOffIntoAnObjectWithoutAChoice() {
        val preferences = stored()
        choose(false)

        assertFalse(repository().openAnalyticsChoice())

        assertFalse(preferences.lacksAnalyticsChoice)
        assertFalse(preferences.analyticsEnabled)
        verify(bucket).sync(preferences)
    }

    @Test
    fun openingSettingsWritesNothingIntoAnObjectWithoutAChoiceWhileSharingIsOn() {
        val preferences = stored()

        assertTrue(repository().openAnalyticsChoice())

        assertTrue(preferences.lacksAnalyticsChoice)
        verify(bucket, never()).sync(any())
    }

    // The mocked bucket reports no save, as Simperium does for a value equal to the unacknowledged one
    @Test
    fun switchingOnAndBackOffWithNoSaveEventStopsSharing() {
        synced(false)
        val repository = repository()

        repository.setAnalyticsEnabled(true)
        assertTrue(repository.analyticsEnabledSnapshot())
        repository.setAnalyticsEnabled(false)

        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun switchingOffAndBackOnWithNoSaveEventResumesSharing() {
        synced(true)
        val repository = repository()

        repository.setAnalyticsEnabled(false)
        assertFalse(repository.analyticsEnabledSnapshot())
        repository.setAnalyticsEnabled(true)

        assertTrue(repository.analyticsEnabledSnapshot())
    }

    // Two saves of one new object run on Simperium's pool, and the first could be written last
    @Test
    fun aWriteThatMakesTheObjectSavesItOnce() = runBlocking<Unit> {
        val created = objectIsMissing()

        repository().addRecentSearch("query")

        verify(bucket, times(1)).sync(created)

        repository().setAnalyticsEnabled(false)

        verify(bucket, times(2)).sync(created)
    }

    @Test
    fun aFirstSaveThatArrivesAfterTheSecondDoesNotBringSharingBack() {
        stored(local = false, server = false)
        val repository = repository()
        repository.setAnalyticsEnabled(true)
        repository.setAnalyticsEnabled(false)

        val late = stored(local = true, server = false)
        listener().onSaveObject(bucket, late)

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(keptValue())
        assertFalse(late.analyticsEnabled)
        // The two taps, and the choice written back
        verify(bucket, times(3)).sync(any())
    }

    // Simperium's get misses a new object until its save has run
    @Test
    fun aRecentSearchAndTheOffSentAfterADownloadShareOneNewObject() = runBlocking<Unit> {
        chooseUnacknowledged(false)
        val created = objectIsMissing()
        val repository = repository()

        listener().onNetworkChange(bucket, Bucket.ChangeType.INDEX, null)
        repository.addRecentSearch("query")

        verify(bucket, times(1)).newObject(PREFERENCES_OBJECT_KEY)
        assertFalse(created.analyticsEnabled)
        assertEquals(listOf("query"), created.recentSearches)
    }

    @Test
    fun anObjectLostToALogoutIsNotUsedAgain() = runBlocking<Unit> {
        objectIsMissing()
        val repository = repository()
        repository.addRecentSearch("query")

        listener().onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
        repository.addRecentSearch("other")

        verify(bucket, times(2)).newObject(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun aChoiceTheServerAlreadyHasDoesNotWait() {
        stored(local = true, server = true)
        val repository = repository()

        repository.setAnalyticsEnabled(false)
        assertTrue(isWaiting())
        repository.setAnalyticsEnabled(true)

        assertFalse(isWaiting())
    }

    @Test
    fun aServerValueOfZeroOrOneEndsTheWait() {
        listOf(0, 1).forEach { number ->
            val properties = JSONObject().put("analytics_enabled", number)
            val preferences = preferences(properties)
            preferences.setServerVersion(1, JSONObject(properties.toString()))
            doReturn(preferences).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
            chooseUnacknowledged(number == 1)

            repository()

            assertFalse("server holds $number", isWaiting())
        }
    }

    @Test
    fun aRestartKeepsAChoiceTheServerHasNotAcknowledged() = runBlocking<Unit> {
        chooseUnacknowledged(false)
        val preferences = stored(local = true, server = true)

        val repository = repository()

        assertFalse(repository.analyticsEnabledSnapshot())
        assertFalse(repository.isAnalyticsEnabled())
        assertFalse(repository.openAnalyticsChoice())
        assertFalse(preferences.analyticsEnabled)
        verify(bucket).sync(preferences)
        assertTrue(isWaiting())
    }

    // The logout has the lock that the new object's first write waits for
    @Test
    fun aResetDoesNotWaitForAnObjectThatIsBeingMade() {
        val created = objectIsMissing()
        val isMaking = CountDownLatch(1)
        val isReset = CountDownLatch(1)
        whenever(bucket.newObject(PREFERENCES_OBJECT_KEY)).doAnswer {
            isMaking.countDown()
            isReset.await(10, TimeUnit.SECONDS)
            created
        }
        val repository = repository()
        val listener = listener()

        val search = thread { runBlocking { repository.addRecentSearch("query") } }
        assertTrue(isMaking.await(10, TimeUnit.SECONDS))
        val reset = thread {
            listener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
            isReset.countDown()
        }
        reset.join(5_000)

        val isStuck = reset.isAlive
        search.join(20_000)
        assertFalse(isStuck)
    }

    @Test
    fun aRestartAfterTheAnswerEndsTheWait() {
        chooseUnacknowledged(false)
        stored(local = false, server = false)

        repository()

        assertFalse(isWaiting())
        verify(bucket, never()).sync(any())
    }

    @Test
    fun theWaitGoesOnWhileTheChangeWaitsToBeSent() {
        stored(local = true, server = true)
        val repository = repository()
        repository.setAnalyticsEnabled(false)
        stored(local = false, server = false)

        listener().onLocalQueueChange(bucket, setOf(PREFERENCES_OBJECT_KEY))

        assertTrue(isWaiting())
        listener().onLocalQueueChange(bucket, emptySet())
        assertFalse(isWaiting())
    }

    @Test
    fun theWaitGoesOnUntilBothCopiesSayTheChoice() {
        stored(local = false, server = true)
        val repository = repository()
        repository.setAnalyticsEnabled(false)

        listener().onSyncObject(bucket, PREFERENCES_OBJECT_KEY)
        assertTrue(isWaiting())

        stored(local = true, server = false)
        listener().onLocalQueueChange(bucket, emptySet())
        assertTrue(isWaiting())
    }

    @Test
    fun openingSettingsWithoutAnObjectWhileSharingIsOnCreatesNothing() {
        objectIsMissing()

        assertTrue(repository().openAnalyticsChoice())

        verify(bucket, never()).newObject(PREFERENCES_OBJECT_KEY)
        verify(bucket, never()).sync(any())
    }

    @Test
    fun aChoiceNobodyMadeHereDoesNotWait() {
        stored(local = true, server = true)
        choose(false)

        val repository = repository()
        listener().onSyncObject(bucket, PREFERENCES_OBJECT_KEY)

        assertTrue(repository.openAnalyticsChoice())
        assertFalse(isWaiting())
        verify(bucket, never()).sync(any())
    }

    @Test
    fun onWithoutAServerVersionIsNotHeldAndStoresNothing() {
        objectIsMissing()
        choose(false)
        val repository = repository()

        repository.setAnalyticsEnabled(true)

        assertTrue(keptValue())
        assertFalse(isWaiting())
        assertTrue(repository.analyticsEnabledSnapshot())
        verify(bucket, never()).newObject(PREFERENCES_OBJECT_KEY)
        verify(bucket, never()).sync(any())
    }

    // The save of a first "off" can run after the "on" that took it back
    @Test
    fun anObjectTheServerHasNoVersionOfDoesNotReplaceTheKeptChoice() = runBlocking<Unit> {
        val unsent = preferences(JSONObject().put("analytics_enabled", false))
        doReturn(unsent).whenever(bucket).get(PREFERENCES_OBJECT_KEY)
        choose(true)
        val repository = repository()

        listener().onSaveObject(bucket, unsent)

        assertTrue(repository.analyticsEnabledSnapshot())
        assertTrue(repository.isAnalyticsEnabled())
        assertTrue(keptValue())
    }

    @Test
    fun aFailedFirstReadFollowsTheKeptOff() {
        choose(false)
        doThrow(RuntimeException("unreadable")).whenever(bucket).get(PREFERENCES_OBJECT_KEY)

        assertFalse(repository().analyticsEnabledSnapshot())
    }

    @Test
    fun aFailedLaterReadKeepsWhatWasKnown() {
        synced(false)
        val repository = repository()
        choose(true)
        doThrow(RuntimeException("unreadable")).whenever(bucket).get(PREFERENCES_OBJECT_KEY)

        listener().onNetworkChange(bucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)

        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun aKeptValueThatCannotBeReadDoesNotTurnSharingOn() {
        objectIsMissing()
        kept.edit().putString(PrefUtils.PREF_ANALYTICS, "false").commit()

        assertFalse(repository().analyticsEnabledSnapshot())
    }

    @Test
    fun beforeTheBucketsExistCrashLoggingFollowsTheKeptOff() {
        val app = mock<Simplenote> {
            on { packageName } doReturn context.packageName
            on { getSharedPreferences(anyOrNull(), any()) } doReturn kept
        }
        choose(false)

        val provider = SimplenoteCrashLoggingDataProvider(app, mock(), Provider { mock<PreferencesRepository>() })

        assertFalse(provider.analyticsEnabledForCrashLogging())
    }

    @Test
    fun beforeTheBucketsExistAnalyticsFollowsTheKeptOff() {
        val app = mock<Simplenote> {
            on { baseContext } doReturn context
            on { packageName } doReturn context.packageName
            on { getSharedPreferences(anyOrNull(), any()) } doReturn kept
        }
        val previous = ReflectionHelpers.getStaticField<Simplenote?>(Simplenote::class.java, "sInstance")
        ReflectionHelpers.setStaticField(Simplenote::class.java, "sInstance", app)
        try {
            choose(false)
            assertFalse(Simplenote.analyticsIsEnabled())

            choose(true)
            assertTrue(Simplenote.analyticsIsEnabled())
        } finally {
            ReflectionHelpers.setStaticField(Simplenote::class.java, "sInstance", previous)
        }
    }
}
