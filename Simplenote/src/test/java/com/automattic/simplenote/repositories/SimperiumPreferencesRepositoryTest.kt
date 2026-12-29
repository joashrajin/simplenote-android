package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import android.database.sqlite.SQLiteFullException
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.di.DataModule
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.crashlogging.SimplenoteCrashLoggingDataProvider
import com.automattic.simplenote.utils.locale.LocaleProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Answers
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.util.ReflectionHelpers
import javax.inject.Provider
import javax.inject.Singleton

@ExperimentalCoroutinesApi
class SimperiumPreferencesRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private lateinit var preferencesBucket: Bucket<Preferences>
    private lateinit var sharedPreferences: SharedPreferences

    @Before
    fun setUp() {
        preferencesBucket = mock()
        sharedPreferences = mock()
        whenever(sharedPreferences.getBoolean(eq(PrefUtils.PREF_ANALYTICS), any()))
            .thenAnswer { invocation -> invocation.arguments[1] }
        whenever(sharedPreferences.edit()).thenReturn(mock(defaultAnswer = Answers.RETURNS_SELF))
    }

    private fun repository() = SimperiumPreferencesRepository(
        preferencesBucket,
        sharedPreferences,
        coroutinesTestRule.testDispatcher,
        Dispatchers.Unconfined,
    )

    private fun preferencesObject(): Preferences =
        Preferences.Schema().build(PREFERENCES_OBJECT_KEY, JSONObject()).also { preferences ->
            preferences.bucket = preferencesBucket
            // One that the server has a version of, as a downloaded object does
            ReflectionHelpers.setField(preferences, "mGhost", Ghost(PREFERENCES_OBJECT_KEY, 1, JSONObject()))
        }

    private fun storedPreferences(): Preferences = preferencesObject().also { preferences ->
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenReturn(preferences)
    }

    @Test
    fun analyticsDefaultsToEnabledWhenThePropertyIsMissing() = runTest {
        storedPreferences()
        val repository = repository()

        assertTrue(repository.isAnalyticsEnabled())
        assertTrue(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun analyticsDefaultsToEnabledWhenThePreferencesObjectIsMissing() = runTest {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        val repository = repository()

        assertTrue(repository.isAnalyticsEnabled())
        assertTrue(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun snapshotDefaultsToEnabledWhenTheBucketReadFails() {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(RuntimeException("bucket unavailable"))

        assertTrue(repository().analyticsEnabledSnapshot())
    }

    @Test
    fun readsTheStoredAnalyticsFlag() = runTest {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()

        assertFalse(repository.isAnalyticsEnabled())
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun snapshotInitializesFromTheBucketAtConstruction() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false

        assertFalse(repository().analyticsEnabledSnapshot())
    }

    @Test
    fun readingAnalyticsRefreshesTheSnapshot() = runTest {
        val preferences = storedPreferences()
        val repository = repository()
        assertTrue(repository.analyticsEnabledSnapshot())

        preferences.analyticsEnabled = false

        assertFalse(repository.isAnalyticsEnabled())
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun setAnalyticsEnabledPersistsAndRefreshesTheSnapshot() = runTest {
        val preferences = storedPreferences()
        val repository = repository()
        assertTrue(repository.analyticsEnabledSnapshot())

        repository.setAnalyticsEnabled(false)

        assertFalse(preferences.analyticsEnabled)
        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket).sync(preferences)
    }

    @Test
    fun recentSearchesOmitsStoredBlankValuesWithoutSaving() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha", " \t", "\u00A0", "\u2003", " beta "))

        assertEquals(listOf("alpha", " beta "), repository().recentSearches())
        verify(preferencesBucket, never()).sync(preferences)
    }

    @Test
    fun recentSearchesCreatesNothingWhileThePreferencesObjectIsMissing() = runTest {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())

        assertEquals(emptyList<String>(), repository().recentSearches())
        assertEquals(-1, repository().removeRecentSearch("alpha"))
        verify(preferencesBucket, never()).newObject(any())
    }

    @Test
    fun addRecentSearchWithNoRoomForNewPreferencesDoesNothing() = runTest {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenAnswer { throw BucketObjectMissingException() }
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY))
            .thenAnswer { throw SQLiteFullException("database or disk is full") }

        repository().addRecentSearch("alpha")
    }

    @Test
    fun addRecentSearchPutsTheNewestFirst() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("beta", "gamma"))

        repository().addRecentSearch("alpha")

        assertEquals(listOf("alpha", "beta", "gamma"), preferences.recentSearches)
        verify(preferencesBucket).sync(preferences)
    }

    @Test
    fun addBlankRecentSearchDoesNotCreatePreferencesObject() = runTest {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        val created = preferencesObject()
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(created)
        val repository = repository()

        repository.addRecentSearch(" \t\n")

        verify(preferencesBucket, never()).newObject(PREFERENCES_OBJECT_KEY)
        verify(preferencesBucket, never()).sync(created)
    }

    @Test
    fun addRecentSearchDropsStoredBlanksBeforeApplyingTheLimit() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("one", "\t", "two", "three", "four"))

        repository().addRecentSearch("zero")

        assertEquals(listOf("zero", "one", "two", "three", "four"), preferences.recentSearches)
        verify(preferencesBucket).sync(preferences)
    }

    @Test
    fun addRecentSearchDeduplicatesAnExistingQuery() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("beta", "gamma"))

        repository().addRecentSearch("gamma")

        assertEquals(listOf("gamma", "beta"), preferences.recentSearches)
    }

    @Test
    fun addRecentSearchRestoresAtTheGivenIndexForUndo() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha", "gamma"))

        repository().addRecentSearch("beta", 1)

        assertEquals(listOf("alpha", "beta", "gamma"), preferences.recentSearches)
    }

    @Test
    fun addRecentSearchClampsAnOutOfRangeIndex() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha"))

        repository().addRecentSearch("beta", 9)

        assertEquals(listOf("alpha", "beta"), preferences.recentSearches)
    }

    @Test
    fun addRecentSearchTrimsToTheMaximum() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("one", "two", "three", "four", "five"))

        repository().addRecentSearch("zero")

        assertEquals(Preferences.MAX_RECENT_SEARCHES, preferences.recentSearches.size)
        assertEquals(listOf("zero", "one", "two", "three", "four"), preferences.recentSearches)
    }

    @Test
    fun removeRecentSearchDropsTheQuery() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha", "beta"))

        repository().removeRecentSearch("alpha")

        assertEquals(listOf("beta"), preferences.recentSearches)
        verify(preferencesBucket).sync(preferences)
    }

    @Test
    fun removeRecentSearchReturnsTheIndexTheQueryOccupiedForUndo() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha", "beta", "gamma"))

        assertEquals(1, repository().removeRecentSearch("beta"))
        assertEquals(listOf("alpha", "gamma"), preferences.recentSearches)
    }

    @Test
    fun removeAndRestoreRecentSearchUsesTheVisibleIndex() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("\t", "alpha", "\u00A0", "beta"))
        val repository = repository()

        val removedIndex = repository.removeRecentSearch("beta")
        assertEquals(1, removedIndex)
        assertEquals(listOf("alpha"), preferences.recentSearches)
        repository.addRecentSearch("beta", removedIndex)
        assertEquals(listOf("alpha", "beta"), preferences.recentSearches)
    }

    @Test
    fun removeRecentSearchReturnsMinusOneForAQueryThatWasNotStored() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha"))

        assertEquals(-1, repository().removeRecentSearch("zed"))
        // The legacy delete path saved unconditionally, even when nothing was removed.
        assertEquals(listOf("alpha"), preferences.recentSearches)
        verify(preferencesBucket).sync(preferences)
    }

    @Test
    fun sortOrderMapsTheStoredPreference() = runTest {
        whenever(sharedPreferences.getString(eq(PrefUtils.PREF_SORT_ORDER), any()))
            .thenReturn(PrefUtils.DATE_CREATED_DESCENDING.toString())

        assertEquals(SortOrder.CREATED_DESC, repository().sortOrder())
    }

    @Test
    fun sortOrderFallsBackToModifiedNewestFirst() = runTest {
        whenever(sharedPreferences.getString(eq(PrefUtils.PREF_SORT_ORDER), any()))
            .thenAnswer { invocation -> invocation.arguments[1] }

        assertEquals(SortOrder.MODIFIED_DESC, repository().sortOrder())
    }

    @Test
    fun sortOrderSurvivesANonStringStoredPreference() = runTest {
        whenever(sharedPreferences.getString(eq(PrefUtils.PREF_SORT_ORDER), any()))
            .thenThrow(ClassCastException())

        assertEquals(SortOrder.MODIFIED_DESC, repository().sortOrder())
    }

    @Test
    fun preferencesChangedEmitsOnBucketCallbacksAndUnregistersOnCancel() = runTest {
        val repository = repository()
        val emissions = mutableListOf<Unit>()
        val job = launch(coroutinesTestRule.testDispatcher) {
            repository.preferencesChanged().collect { emissions.add(it) }
        }
        advanceUntilIdle()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Preferences>>().run {
            verify(preferencesBucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Preferences>>().run {
            verify(preferencesBucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Preferences>>().run {
            verify(preferencesBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        val preferences = preferencesObject()
        saveListener.onSaveObject(preferencesBucket, preferences)
        advanceUntilIdle()
        assertEquals(1, emissions.size)

        networkListener.onNetworkChange(preferencesBucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)
        advanceUntilIdle()
        assertEquals(2, emissions.size)

        deleteListener.onDeleteObject(preferencesBucket, preferences)
        advanceUntilIdle()
        assertEquals(3, emissions.size)

        verify(preferencesBucket, never()).removeOnSaveObjectListener(any())
        job.cancel()
        advanceUntilIdle()

        verify(preferencesBucket).removeOnSaveObjectListener(saveListener)
        verify(preferencesBucket).removeOnDeleteObjectListener(deleteListener)
        verify(preferencesBucket).removeOnNetworkChangeListener(networkListener)
    }

    private fun captureBucketListener(): Bucket.Listener<Preferences> =
        argumentCaptor<Bucket.Listener<Preferences>>().run {
            verify(preferencesBucket).addListener(capture())
            firstValue
        }

    @Test
    fun setAnalyticsEnabledCreatesTheMissingPreferencesObject() = runTest {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        val created = preferencesObject()
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(created)
        val repository = repository()

        repository.setAnalyticsEnabled(false)

        assertFalse(created.analyticsEnabled)
        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, atLeastOnce()).sync(created)
    }

    @Test
    fun snapshotUpdatesOnLocalSaveWithoutReadingBucket() {
        val preferences = storedPreferences()
        val repository = repository()
        val listener = captureBucketListener()
        assertTrue(repository.analyticsEnabledSnapshot())

        preferences.analyticsEnabled = false
        listener.onSaveObject(preferencesBucket, preferences)

        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun snapshotIgnoresSaveAndDeleteForUnrelatedKeys() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()
        val listener = captureBucketListener()
        val other = Preferences.Schema().build("other_key", JSONObject()).also {
            it.analyticsEnabled = true
        }

        listener.onSaveObject(preferencesBucket, other)
        assertFalse(repository.analyticsEnabledSnapshot())

        listener.onDeleteObject(preferencesBucket, other)
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun snapshotResetsToEnabledOnDeleteObject() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()
        val listener = captureBucketListener()
        assertFalse(repository.analyticsEnabledSnapshot())

        listener.onDeleteObject(preferencesBucket, preferences)

        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun snapshotResetsToEnabledOnNetworkRemoveForPreferencesKey() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()
        val listener = captureBucketListener()

        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.REMOVE, "other_key")
        assertFalse(repository.analyticsEnabledSnapshot())

        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.REMOVE, PREFERENCES_OBJECT_KEY)
        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun snapshotResetsToEnabledOnNetworkReset() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()
        val listener = captureBucketListener()
        assertFalse(repository.analyticsEnabledSnapshot())

        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.RESET, null)

        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun snapshotRefreshesOnNetworkInsertModifyAndIndex() {
        val preferences = storedPreferences()
        val repository = repository()
        val listener = captureBucketListener()
        assertTrue(repository.analyticsEnabledSnapshot())

        preferences.analyticsEnabled = false
        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.INSERT, "other_key")
        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)

        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.INSERT, PREFERENCES_OBJECT_KEY)
        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(2)).get(PREFERENCES_OBJECT_KEY)

        preferences.analyticsEnabled = true
        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.MODIFY, "other_key")
        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(2)).get(PREFERENCES_OBJECT_KEY)

        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)
        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(3)).get(PREFERENCES_OBJECT_KEY)

        preferences.analyticsEnabled = false
        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.INDEX, null)
        assertFalse(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, times(4)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun aMissingObjectEnablesByDefaultAndAFailedRefreshKeepsWhatWasKnown() {
        val preferences = storedPreferences()
        preferences.analyticsEnabled = false
        val repository = repository()
        val listener = captureBucketListener()
        assertFalse(repository.analyticsEnabledSnapshot())

        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)
        assertTrue(repository.analyticsEnabledSnapshot())

        listener.onSaveObject(preferencesBucket, preferences)
        assertFalse(repository.analyticsEnabledSnapshot())

        doThrow(RuntimeException("bucket unavailable"))
            .whenever(preferencesBucket)
            .get(PREFERENCES_OBJECT_KEY)
        listener.onNetworkChange(preferencesBucket, Bucket.ChangeType.INDEX, null)
        assertFalse(repository.analyticsEnabledSnapshot())
    }

    @Test
    fun bindsPreferencesRepositoryIsScopedAsSingleton() {
        val method = DataModule::class.java.getDeclaredMethod(
            "bindsPreferencesRepository",
            SimperiumPreferencesRepository::class.java,
        )

        assertTrue(
            "DataModule.bindsPreferencesRepository must be @Singleton",
            method.isAnnotationPresent(Singleton::class.java),
        )
    }

    @Test
    fun repeatedSnapshotReadsDoNotQueryBucket() {
        storedPreferences()
        val repository = repository()

        repeat(100) {
            assertTrue(repository.analyticsEnabledSnapshot())
        }

        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun hotPathAnalyticsAndCrashLoggingChecksPerformZeroBucketReadsAfterSingletonCreation() {
        storedPreferences()
        val repository = repository()
        val app = mock<Simplenote>()
        whenever(app.bucketsAreInitialized()).thenReturn(true)
        val crashLoggingDataProvider = SimplenoteCrashLoggingDataProvider(
            app,
            mock<LocaleProvider>(),
            Provider { repository },
        )

        // Initial construction performs 1 bucket read.
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)

        val previousCheck = AnalyticsTracker.isAnalyticsEnabled
        AnalyticsTracker.isAnalyticsEnabled = { repository.analyticsEnabledSnapshot() }
        try {
            repeat(100) {
                AnalyticsTracker.track(AnalyticsTracker.Stat.LIST_NOTE_OPENED)
                assertTrue(crashLoggingDataProvider.analyticsEnabledForCrashLogging())
            }
        } finally {
            AnalyticsTracker.isAnalyticsEnabled = previousCheck
        }

        // 0 additional bucket reads across 100 track() and 100 crash logging checks.
        verify(preferencesBucket, times(1)).get(PREFERENCES_OBJECT_KEY)
    }
}
