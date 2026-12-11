package com.automattic.simplenote.viewmodels

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.automattic.simplenote.utils.ThemeUtils
import com.simperium.Simperium
import com.simperium.client.User
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsViewModelTest {
    @get:Rule
    val coroutineTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val prefsStore = SettingsPrefsStore(context)
    private val defaultFontSize = context.resources.getInteger(R.integer.default_font_size)
    private val preferencesRepository = FakePreferencesRepository()
    private val user = mock<User> { on { email } doReturn EMAIL }
    private val simperium = mock<Simperium> { on { user } doReturn user }

    // Tracking and preference writes in the order they happen.
    private val events = mutableListOf<String>()
    private val writeRecorder = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> events += "write $key" }
    private lateinit var tracker: MockedStatic<AnalyticsTracker>

    @Before
    fun setUp() {
        tracker = mockStatic(AnalyticsTracker::class.java)
        tracker.`when`<Any> { AnalyticsTracker.track(any<Stat>(), anyOrNull(), anyOrNull()) }
            .thenAnswer { events += "track ${it.getArgument<Stat>(0)}"; null }
        prefs.registerOnSharedPreferenceChangeListener(writeRecorder)
    }

    @After
    fun tearDown() {
        prefs.unregisterOnSharedPreferenceChangeListener(writeRecorder)
        tracker.close()
    }

    @Test
    fun openingWritesTheXmlDefaultOfEveryUnsetSettingsKey() {
        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertEquals(false, prefs.all[PrefUtils.PREF_CONDENSED_LIST])
        assertEquals("0", prefs.all[PrefUtils.PREF_SORT_ORDER])
        assertEquals(false, prefs.all[PrefUtils.PREF_SORT_TAGS_ALPHA])
        assertEquals("2", prefs.all[PrefUtils.PREF_THEME])
        assertEquals(false, prefs.all[SettingsPrefsStore.KEY_SUSTAINER_ICON])
        assertEquals(defaultFontSize.toString(), prefs.all[FONT_SIZE_KEY])
        assertEquals(true, prefs.all[PrefUtils.PREF_DETECT_LINKS])
        assertFalse(prefs.contains(PrefUtils.PREF_STYLE_INDEX))
        assertTrue(PrefUtils.getBoolPref(context, PrefUtils.PREF_DETECT_LINKS))

        with(viewModel.uiState.value) {
            assertFalse(condensedList)
            assertEquals(PrefUtils.DATE_MODIFIED_DESCENDING, sortOrder)
            assertFalse(sortTagsAlphabetically)
            assertEquals(2, theme)
            assertEquals(ThemeUtils.STYLE_DEFAULT, styleIndex)
            assertEquals(defaultFontSize, fontSize)
            assertTrue(detectLinks)
            assertFalse(sustainerIcon)
        }
    }

    @Test
    fun openingKeepsValuesAlreadyStored() {
        prefs.edit()
            .putString(PrefUtils.PREF_THEME, "0")
            .putBoolean(PrefUtils.PREF_DETECT_LINKS, false)
            .putString(PrefUtils.PREF_SORT_ORDER, "3")
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_SEPIA)
            .commit()

        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertEquals("0", prefs.all[PrefUtils.PREF_THEME])
        assertEquals(false, prefs.all[PrefUtils.PREF_DETECT_LINKS])
        assertEquals("3", prefs.all[PrefUtils.PREF_SORT_ORDER])
        with(viewModel.uiState.value) {
            assertEquals(0, theme)
            assertFalse(detectLinks)
            assertEquals(3, sortOrder)
            assertEquals(ThemeUtils.STYLE_SEPIA, styleIndex)
        }
    }

    @Test
    fun openingWritesDefaultsOnlyOnceAndTracksNothing() {
        SettingsViewModel(prefsStore, preferencesRepository, simperium)
        val firstOpenWrites = events.toList()
        events.clear()

        SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertEquals(7, firstOpenWrites.size)
        assertTrue(firstOpenWrites.all { it.startsWith("write ") })
        assertTrue(events.isEmpty())
    }

    @Test
    fun openingCreatesTheAnalyticsObjectBeforeReadingIt() {
        preferencesRepository.analyticsEnabled = false
        preferencesRepository.wasSustainer = true

        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertEquals(listOf("ensure", "isAnalyticsEnabled", "wasSustainer"), preferencesRepository.calls)
        assertFalse(viewModel.uiState.value.analyticsEnabled)
        assertTrue(viewModel.uiState.value.showSustainerIcon)
    }

    @Test
    fun sustainerIconRowIsHiddenForNonSustainers() {
        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertFalse(viewModel.uiState.value.showSustainerIcon)
    }

    @Test
    @Config(sdk = [23])
    fun sustainerIconRowIsHiddenBeforeAndroidP() {
        preferencesRepository.wasSustainer = true

        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        assertFalse(viewModel.uiState.value.showSustainerIcon)
    }

    @Test
    fun accountStateIsReadWhenTheScreenOpens() {
        val signedIn = SettingsViewModel(prefsStore, preferencesRepository, simperium).uiState.value
        simperium.stub { on { needsAuthorization() } doReturn true }
        user.stub { on { email } doReturn null }
        val signedOut = SettingsViewModel(prefsStore, preferencesRepository, simperium).uiState.value

        assertTrue(signedIn.isSignedIn)
        assertEquals(EMAIL, signedIn.accountEmail)
        assertFalse(signedOut.isSignedIn)
        assertNull(signedOut.accountEmail)
    }

    @Test
    fun themeChangesAreTrackedBeforeTheyAreWritten() {
        val viewModel = openAndClearEvents()

        viewModel.onEvent(SettingsEvent.ThemeChanged(0))

        assertEquals(listOf("track ${Stat.SETTINGS_THEME_UPDATED}", "write ${PrefUtils.PREF_THEME}"), events)
        tracker.verify {
            AnalyticsTracker.track(Stat.SETTINGS_THEME_UPDATED, AnalyticsTracker.CATEGORY_USER, "theme_preference")
        }
        assertEquals(0, viewModel.uiState.value.theme)
    }

    @Test
    fun themeIsTrackedEvenWhenTheValueDoesNotChange() {
        val viewModel = openAndClearEvents()

        viewModel.onEvent(SettingsEvent.ThemeChanged(2))

        assertEquals(listOf("track ${Stat.SETTINGS_THEME_UPDATED}"), events)
    }

    @Test
    fun sortOrderIsTrackedWithItsLabelOnlyWhenItChanges() {
        val viewModel = openAndClearEvents()

        viewModel.onEvent(SettingsEvent.SortOrderChanged(PrefUtils.ALPHABETICAL_ASCENDING))
        viewModel.onEvent(SettingsEvent.SortOrderChanged(PrefUtils.ALPHABETICAL_ASCENDING))

        assertEquals(
            listOf("track ${Stat.SETTINGS_SEARCH_SORT_MODE}", "write ${PrefUtils.PREF_SORT_ORDER}"),
            events,
        )
        tracker.verify(
            {
                AnalyticsTracker.track(
                    Stat.SETTINGS_SEARCH_SORT_MODE,
                    AnalyticsTracker.CATEGORY_SETTING,
                    PrefUtils.ALPHABETICAL_ASCENDING_LABEL,
                )
            },
            times(1),
        )
        assertEquals(PrefUtils.ALPHABETICAL_ASCENDING, viewModel.uiState.value.sortOrder)
    }

    @Test
    fun everySortOrderHasTheLabelTheFragmentSent() {
        val viewModel = openAndClearEvents()
        val labels = listOf(
            PrefUtils.ALPHABETICAL_ASCENDING to PrefUtils.ALPHABETICAL_ASCENDING_LABEL,
            PrefUtils.ALPHABETICAL_DESCENDING to PrefUtils.ALPHABETICAL_DESCENDING_LABEL,
            PrefUtils.DATE_CREATED_ASCENDING to PrefUtils.DATE_CREATED_ASCENDING_LABEL,
            PrefUtils.DATE_CREATED_DESCENDING to PrefUtils.DATE_CREATED_DESCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_ASCENDING to PrefUtils.DATE_MODIFIED_ASCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_DESCENDING to PrefUtils.DATE_MODIFIED_DESCENDING_LABEL,
        )

        labels.forEach { (sortOrder, _) -> viewModel.onEvent(SettingsEvent.SortOrderChanged(sortOrder)) }

        labels.forEach { (_, label) ->
            tracker.verify {
                AnalyticsTracker.track(Stat.SETTINGS_SEARCH_SORT_MODE, AnalyticsTracker.CATEGORY_SETTING, label)
            }
        }
    }

    @Test
    fun condensedListIsTrackedWhenTheStoredValueIsTrueBeforeTheChange() {
        val viewModel = openAndClearEvents()

        viewModel.onEvent(SettingsEvent.CondensedListChanged(true))
        assertEquals(listOf("write ${PrefUtils.PREF_CONDENSED_LIST}"), events)
        assertTrue(viewModel.uiState.value.condensedList)
        events.clear()

        viewModel.onEvent(SettingsEvent.CondensedListChanged(false))

        assertEquals(
            listOf("track ${Stat.SETTINGS_LIST_CONDENSED_ENABLED}", "write ${PrefUtils.PREF_CONDENSED_LIST}"),
            events,
        )
        tracker.verify {
            AnalyticsTracker.track(
                Stat.SETTINGS_LIST_CONDENSED_ENABLED,
                AnalyticsTracker.CATEGORY_USER,
                "condensed_list_preference",
            )
        }
        assertFalse(viewModel.uiState.value.condensedList)
    }

    @Test
    fun otherChangesAreWrittenWithoutAnalytics() {
        val viewModel = openAndClearEvents()

        viewModel.onEvent(SettingsEvent.FontSizeChanged(22))
        viewModel.onEvent(SettingsEvent.DetectLinksChanged(false))
        viewModel.onEvent(SettingsEvent.SortTagsAlphabeticallyChanged(true))
        viewModel.onEvent(SettingsEvent.SustainerIconChanged(true))
        viewModel.onEvent(SettingsEvent.AnalyticsChanged(false))

        assertEquals("22", prefs.all[FONT_SIZE_KEY])
        assertEquals(false, prefs.all[PrefUtils.PREF_DETECT_LINKS])
        assertEquals(true, prefs.all[PrefUtils.PREF_SORT_TAGS_ALPHA])
        assertEquals(true, prefs.all[SettingsPrefsStore.KEY_SUSTAINER_ICON])
        assertEquals(listOf(false), preferencesRepository.analyticsWrites)
        with(viewModel.uiState.value) {
            assertEquals(22, fontSize)
            assertFalse(detectLinks)
            assertTrue(sortTagsAlphabetically)
            assertTrue(sustainerIcon)
            assertFalse(analyticsEnabled)
        }
        assertFalse(events.any { it.startsWith("track") })
        verifyNothingTracked()
    }

    @Test
    fun stateFollowsWritesMadeOutsideTheViewModel() {
        val viewModel = SettingsViewModel(prefsStore, preferencesRepository, simperium)

        prefs.edit().putString(PrefUtils.PREF_THEME, "1").commit()
        PrefUtils.setStyleIndex(context, ThemeUtils.STYLE_MONO)
        PrefUtils.setFontSize(context, 12)

        with(viewModel.uiState.value) {
            assertEquals(1, theme)
            assertEquals(ThemeUtils.STYLE_MONO, styleIndex)
            assertEquals(12, fontSize)
        }
    }

    @Test
    fun takesOverBothSimperiumListenersAndNeverHandsThemBack() {
        val owner = ViewModelStore()
        val viewModel = createIn(owner)

        owner.clear()

        verify(simperium).setUserStatusChangeListener(viewModel)
        verify(simperium).setOnUserCreatedListener(viewModel)
        verify(simperium, times(1)).setUserStatusChangeListener(anyOrNull())
        verify(simperium, times(1)).setOnUserCreatedListener(anyOrNull())
    }

    @Test
    fun signInTracksAndRefreshesMetadataButLeavesTheEmailAsItWas() {
        simperium.stub { on { needsAuthorization() } doReturn true }
        user.stub { on { email } doReturn null }
        val viewModel = openAndClearEvents()
        user.stub { on { email } doReturn EMAIL }

        viewModel.onUserStatusChange(User.Status.AUTHORIZED)

        assertTrue(viewModel.uiState.value.isSignedIn)
        assertNull(viewModel.uiState.value.accountEmail)
        tracker.verify { AnalyticsTracker.refreshMetadata(EMAIL) }
        tracker.verify {
            AnalyticsTracker.track(
                Stat.USER_SIGNED_IN,
                AnalyticsTracker.CATEGORY_USER,
                "signed_in_from_preferences_activity",
            )
        }
    }

    @Test
    fun otherUserStatusesAreIgnored() {
        simperium.stub { on { needsAuthorization() } doReturn true }
        val viewModel = openAndClearEvents()

        viewModel.onUserStatusChange(User.Status.NOT_AUTHORIZED)

        assertFalse(viewModel.uiState.value.isSignedIn)
        tracker.verify({ AnalyticsTracker.refreshMetadata(anyOrNull()) }, never())
        verifyNothingTracked()
    }

    @Test
    fun signInIsIgnoredOnceTheViewModelIsCleared() {
        val owner = ViewModelStore()
        val viewModel = createIn(owner)
        owner.clear()

        viewModel.onUserStatusChange(User.Status.AUTHORIZED)

        tracker.verify({ AnalyticsTracker.refreshMetadata(anyOrNull()) }, never())
        verifyNothingTracked()
    }

    @Test
    fun accountCreationIsTrackedEvenOnceTheViewModelIsCleared() {
        val owner = ViewModelStore()
        val viewModel = createIn(owner)
        owner.clear()

        viewModel.onUserCreated(user)

        tracker.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_CREATED,
                AnalyticsTracker.CATEGORY_USER,
                "account_created_from_preferences_activity",
            )
        }
    }

    private fun openAndClearEvents(): SettingsViewModel =
        SettingsViewModel(prefsStore, preferencesRepository, simperium).also { events.clear() }

    private fun createIn(owner: ViewModelStore): SettingsViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SettingsViewModel(prefsStore, preferencesRepository, simperium) as T
        }
        return ViewModelProvider(owner, factory)[SettingsViewModel::class.java]
    }

    private fun verifyNothingTracked() {
        tracker.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull(), anyOrNull()) }, never())
        tracker.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull(), anyOrNull(), anyOrNull()) }, never())
        tracker.verify({ AnalyticsTracker.track(any<Stat>()) }, never())
        tracker.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull<Map<String, *>>()) }, never())
    }

    private class FakePreferencesRepository : PreferencesRepository {
        var analyticsEnabled = true
        var wasSustainer = false
        val calls = mutableListOf<String>()
        val analyticsWrites = mutableListOf<Boolean>()

        override suspend fun ensureAnalyticsPreferences() {
            calls += "ensure"
        }

        override suspend fun isAnalyticsEnabled(): Boolean = analyticsEnabled.also { calls += "isAnalyticsEnabled" }

        override suspend fun wasSustainer(): Boolean = wasSustainer.also { calls += "wasSustainer" }

        override suspend fun setAnalyticsEnabled(enabled: Boolean) {
            analyticsWrites += enabled
        }

        override fun analyticsEnabledSnapshot(): Boolean = analyticsEnabled
        override suspend fun recentSearches(): List<String> = emptyList()
        override suspend fun addRecentSearch(query: String, index: Int) = Unit
        override suspend fun removeRecentSearch(query: String): Int = -1
        override fun preferencesChanged(): Flow<Unit> = emptyFlow()
        override suspend fun sortOrder(): SortOrder = SortOrder.MODIFIED_DESC
    }

    private companion object {
        const val EMAIL = "test@example.com"
        const val FONT_SIZE_KEY = "pref_key_font_size"
    }
}
