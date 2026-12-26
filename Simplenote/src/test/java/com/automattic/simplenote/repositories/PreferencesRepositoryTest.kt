package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.MAX_RECENT_SEARCHES
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Answers
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Characterization tests for the [PreferencesRepository] contract's failure, clamping and mapping edges. */
@ExperimentalCoroutinesApi
class PreferencesRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val preferencesBucket = mock<Bucket<Preferences>>()
    private val sharedPreferences = mock<SharedPreferences>()

    private fun repository() = SimperiumPreferencesRepository(
        preferencesBucket,
        sharedPreferences,
        coroutinesTestRule.testDispatcher,
        Dispatchers.Unconfined,
    )

    @Before
    fun setUp() {
        whenever(sharedPreferences.getBoolean(eq(PrefUtils.PREF_ANALYTICS), any()))
            .thenAnswer { invocation -> invocation.arguments[1] }
        whenever(sharedPreferences.edit()).thenReturn(mock(defaultAnswer = Answers.RETURNS_SELF))
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
    }

    private fun storedPreferences(): Preferences = Preferences.Schema()
        .build(PREFERENCES_OBJECT_KEY, JSONObject())
        .also { preferences ->
            preferences.bucket = preferencesBucket
            doReturn(preferences).whenever(preferencesBucket).get(PREFERENCES_OBJECT_KEY)
        }

    private fun rejectCreation() {
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectNameInvalid("invalid"))
    }

    @Test
    fun addRecentSearchClampsANegativeIndexToTheStart() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("alpha", "beta"))

        repository().addRecentSearch("zero", -3)

        assertEquals(listOf("zero", "alpha", "beta"), preferences.recentSearches)
    }

    @Test
    fun addRecentSearchDoesNothingWhenThePreferencesObjectCannotBeCreated() = runTest {
        rejectCreation()
        val repository = repository()

        repository.addRecentSearch("alpha")

        verify(preferencesBucket).newObject(PREFERENCES_OBJECT_KEY)
        verify(preferencesBucket, never()).sync(any())
        assertEquals(emptyList<String>(), repository.recentSearches())
    }

    @Test
    fun removeRecentSearchReturnsMinusOneWhenThePreferencesObjectCannotBeCreated() = runTest {
        rejectCreation()

        assertEquals(-1, repository().removeRecentSearch("alpha"))
        verify(preferencesBucket, never()).sync(any())
    }

    @Test
    fun setAnalyticsEnabledKeepsTheSnapshotWhenThePreferencesObjectCannotBeCreated() = runTest {
        rejectCreation()
        val repository = repository()

        repository.setAnalyticsEnabled(false)

        assertTrue(repository.analyticsEnabledSnapshot())
        verify(preferencesBucket, never()).sync(any())
    }

    @Test
    fun isAnalyticsEnabledDoesNotCreateThePreferencesObject() = runTest {
        assertTrue(repository().isAnalyticsEnabled())
        verify(preferencesBucket, never()).newObject(any())
    }

    @Test
    fun sortOrderMapsEveryStoredPreference() = runTest {
        listOf(
            PrefUtils.DATE_MODIFIED_DESCENDING to SortOrder.MODIFIED_DESC,
            PrefUtils.DATE_MODIFIED_ASCENDING to SortOrder.MODIFIED_ASC,
            PrefUtils.DATE_CREATED_DESCENDING to SortOrder.CREATED_DESC,
            PrefUtils.DATE_CREATED_ASCENDING to SortOrder.CREATED_ASC,
            PrefUtils.ALPHABETICAL_ASCENDING to SortOrder.CONTENT_ASC,
            PrefUtils.ALPHABETICAL_DESCENDING to SortOrder.CONTENT_DESC,
        ).forEach { (prefValue, expected) ->
            whenever(sharedPreferences.getString(eq(PrefUtils.PREF_SORT_ORDER), any()))
                .thenReturn(prefValue.toString())

            assertEquals(expected, repository().sortOrder())
        }
    }

    @Test
    fun sortOrderFallsBackToModifiedDescForAnUnknownStoredNumber() = runTest {
        whenever(sharedPreferences.getString(eq(PrefUtils.PREF_SORT_ORDER), any())).thenReturn("99")

        assertEquals(SortOrder.MODIFIED_DESC, repository().sortOrder())
    }

    @Test
    fun addRecentSearchDropsANewQueryAppendedPastTheMaximum() = runTest {
        val preferences = storedPreferences()
        preferences.setRecentSearches(listOf("one", "two", "three", "four", "five"))

        repository().addRecentSearch("zero", MAX_RECENT_SEARCHES + 4)

        assertEquals(MAX_RECENT_SEARCHES, preferences.recentSearches.size)
        assertEquals(listOf("one", "two", "three", "four", "five"), preferences.recentSearches)
    }
}
