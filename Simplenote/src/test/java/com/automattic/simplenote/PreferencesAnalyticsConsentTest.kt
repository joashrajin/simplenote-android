package com.automattic.simplenote

import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** What opening Settings does with the analytics choice, in the synced object and in the locally kept copy. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class PreferencesAnalyticsConsentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferences = mock<Preferences>()
    private val preferencesBucket = mock<Bucket<Preferences>>()
    private val localPreferences =
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())

    private lateinit var repository: SimperiumPreferencesRepository

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.preferencesBucket = preferencesBucket
        ScreenshotDataOverrides.notesRepository = mock()
        ScreenshotDataOverrides.tagsRepository = mock()
        localPreferences.edit().remove(KEY).commit()
    }

    @After
    fun tearDown() {
        SettingsRobot.reset()
    }

    @Test
    fun missingObjectIsCreatedWithTheKeptChoiceToShareNothing() {
        localPreferences.edit().putBoolean(KEY, false).commit()
        objectIsMissing()

        val switch = open()

        assertEquals(false, switch.isChecked)
        verify(preferences).analyticsEnabled = false
        verify(preferences, never()).analyticsEnabled = true
        verify(preferences).save()
    }

    @Test
    fun missingObjectIsLeftMissingWhenNothingWasChosen() {
        objectIsMissing()

        val switch = open()

        assertEquals(true, switch.isChecked)
        verify(preferencesBucket, never()).newObject(PREFERENCES_OBJECT_KEY)
        verify(preferences, never()).save()
    }

    @Test
    fun existingObjectDecidesWhatTheSwitchShows() {
        localPreferences.edit().putBoolean(KEY, false).commit()
        doReturn(preferences).whenever(preferencesBucket).get(PREFERENCES_OBJECT_KEY)
        whenever(preferences.analyticsEnabled).thenReturn(true)

        val switch = open()

        assertEquals(true, switch.isChecked)
        assertEquals(true, localPreferences.getBoolean(KEY, false))
        verify(preferencesBucket, never()).newObject(any())
        verify(preferences, never()).save()
    }

    @Test
    fun aKeylessObjectFromTheNoteListDoesNotTurnSharingBackOn() {
        localPreferences.edit().putBoolean(KEY, false).commit()
        val keyless = keylessObject()

        val switch = open()

        assertEquals(false, switch.isChecked)
        assertEquals(false, localPreferences.getBoolean(KEY, true))
        assertEquals(false, keyless.analyticsEnabled)
    }

    @Test
    fun aKeylessObjectShowsSharingOnWhenNothingWasChosen() {
        val keyless = keylessObject()

        val switch = open()

        assertEquals(true, switch.isChecked)
        assertEquals(true, keyless.lacksAnalyticsChoice)
    }

    @Test
    fun theSwitchChangesWhatTheTrackerReadsWithNoSaveEventFromTheBucket() {
        val synced = keylessObject().apply { analyticsEnabled = true }
        val switch = open()

        switch.callChangeListener(false)

        assertEquals(false, synced.analyticsEnabled)
        assertEquals(false, repository.analyticsEnabledSnapshot())

        switch.callChangeListener(true)

        assertEquals(true, repository.analyticsEnabledSnapshot())
    }

    private fun keylessObject(): Preferences =
        Preferences.Schema().build(PREFERENCES_OBJECT_KEY, JSONObject()).also {
            it.bucket = preferencesBucket
            // Downloaded, so the server has a version of it
            ReflectionHelpers.setField(it, "mGhost", Ghost(PREFERENCES_OBJECT_KEY, 1, JSONObject()))
            doReturn(it).whenever(preferencesBucket).get(PREFERENCES_OBJECT_KEY)
        }

    private fun objectIsMissing() {
        doThrow(BucketObjectMissingException()).whenever(preferencesBucket).get(PREFERENCES_OBJECT_KEY)
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(preferences)
    }

    private fun open(): SwitchPreferenceCompat {
        repository = SimperiumPreferencesRepository(preferencesBucket, localPreferences, Dispatchers.Unconfined, Dispatchers.Unconfined)
        ScreenshotDataOverrides.preferencesRepository = repository
        val controller = Robolectric.buildActivity(PreferencesActivity::class.java).create()
        val fragmentManager = controller.get().supportFragmentManager
        fragmentManager.executePendingTransactions()
        val fragment = fragmentManager.findFragmentByTag("tag_preferences") as PreferencesFragment
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return fragment.findPreference(KEY)!!
    }

    private companion object {
        const val KEY = "pref_key_analytics_switch"
    }
}
