package com.automattic.simplenote

import android.os.Bundle
import android.os.Looper
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.PasscodePreferenceFragmentCompat

/** PreferencesActivity restoring saved state, including state saved by a screen that used no fragments. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class PreferencesActivityRestoreTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferencesBucket = mock<Bucket<Preferences>> {
        on { get(PREFERENCES_OBJECT_KEY) } doReturn mock<Preferences>()
    }

    private val localPreferences =
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.preferencesBucket = preferencesBucket
        ScreenshotDataOverrides.notesRepository = mock()
        ScreenshotDataOverrides.tagsRepository = mock()
        ScreenshotDataOverrides.preferencesRepository =
            SimperiumPreferencesRepository(
                preferencesBucket,
                localPreferences,
                Dispatchers.Unconfined,
                Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        SettingsRobot.reset()
    }

    @Test
    fun savedStateWithoutFragmentsOpensSettings() {
        val controller = Robolectric.buildActivity(PreferencesActivity::class.java).create(Bundle())
        start(controller)

        assertSettingsAreWired(controller.get())
    }

    @Test
    fun recreationKeepsOneOfEachFragment() {
        val controller = Robolectric.buildActivity(PreferencesActivity::class.java).create()
        start(controller)
        val state = Bundle()
        controller.saveInstanceState(state).pause().stop().destroy()

        val restored = Robolectric.buildActivity(PreferencesActivity::class.java).create(state)
        start(restored)

        assertSettingsAreWired(restored.get())
    }

    private fun start(controller: ActivityController<PreferencesActivity>) {
        val fragmentManager = controller.get().supportFragmentManager
        fragmentManager.executePendingTransactions()
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertSettingsAreWired(activity: PreferencesActivity) {
        val fragments = activity.supportFragmentManager.fragments
        assertEquals(listOf("tag_preferences", "tag_passcode"), fragments.map { it.tag })
        val preferences = fragments[0] as PreferencesFragment
        val passcode = fragments[1] as PasscodePreferenceFragmentCompat
        val toggle = preferences.findPreference<Preference>(activity.getString(R.string.pref_key_passcode_toggle))!!
        assertSame(passcode, toggle.onPreferenceClickListener)
    }
}
