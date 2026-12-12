package com.automattic.simplenote.upgrade

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WordPressTokenStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upstream 2.40's default SharedPreferences, with upstream's value types, must read back as the
 * same settings in the fork, and opening Settings must not overwrite any of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UpstreamPreferencesUpgradeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        clearAll()
    }

    @After
    fun tearDown() {
        clearAll()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    @Test
    fun upstreamSettingsReadBackAsTheSameChoices() {
        Upstream240.seedSettings(application)

        assertEquals(4, PrefUtils.getIntPref(application, PrefUtils.PREF_SORT_ORDER))
        assertTrue(PrefUtils.getBoolPref(application, PrefUtils.PREF_CONDENSED_LIST))
        assertTrue(PrefUtils.getBoolPref(application, PrefUtils.PREF_SORT_TAGS_ALPHA))
        assertEquals(22, PrefUtils.getFontSize(application))
        assertFalse(PrefUtils.getBoolPref(application, PrefUtils.PREF_DETECT_LINKS, true))
        assertEquals(6, PrefUtils.getStyleIndexSelected(application))
        assertTrue(PrefUtils.getBoolPref(application, PrefUtils.PREF_THEME_MODIFIED))
        assertTrue(PrefUtils.getBoolPref(application, PrefUtils.PREF_MARKDOWN_ENABLED))
        assertFalse(PrefUtils.getBoolPref(application, PrefUtils.PREF_FIRST_LAUNCH, true))
        assertTrue(PrefUtils.getBoolPref(application, PrefUtils.PREF_ACCOUNT_REQUIRED))
        assertEquals(Upstream240.SITES_JSON, PrefUtils.getStringPref(application, PrefUtils.PREF_WORDPRESS_SITES))

        // Only the Settings switches read these two, through the default prefs.
        val prefs = Upstream240.defaultPrefs(application)
        assertTrue(prefs.getBoolean(Upstream240.SUSTAINER_ICON, false))
        assertFalse(prefs.getBoolean(Upstream240.ANALYTICS_SWITCH, true))
    }

    @Test
    fun upstreamThemeValuesMapToTheSameNightMode() {
        val expected = mapOf(
            "0" to AppCompatDelegate.MODE_NIGHT_NO,
            "1" to AppCompatDelegate.MODE_NIGHT_YES,
            "2" to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        )
        for ((upstreamValue, nightMode) in expected) {
            Upstream240.defaultPrefs(application).edit().putString(Upstream240.THEME, upstreamValue).commit()
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_AUTO_BATTERY)

            val activity = Robolectric.buildActivity(Activity::class.java).create().get()
            ThemeUtils.setTheme(activity)

            assertEquals("theme $upstreamValue", nightMode, AppCompatDelegate.getDefaultNightMode())
        }
    }

    @Test
    fun upstreamWordPressTokenIsStillAvailable() {
        Upstream240.defaultPrefs(application).edit().putString(Upstream240.WP_TOKEN, TOKEN).commit()

        assertEquals(TOKEN, WordPressTokenStore.from(application).getToken())
        // A second read after the move to the fork's own file still finds it.
        assertEquals(TOKEN, WordPressTokenStore.from(application).getToken())
    }

    @Test
    fun perNoteScrollPositionsAreReadFromTheSameFile() {
        application.getSharedPreferences(Upstream240.SCROLL_POSITION_FILE, Context.MODE_PRIVATE).edit()
            .putInt(NOTE_KEY, 480)
            .commit()

        assertEquals(Upstream240.SCROLL_POSITION_FILE, Simplenote.SCROLL_POSITION_PREFERENCES)
        assertEquals(
            480,
            application.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)
                .getInt(NOTE_KEY, 0),
        )
        assertEquals(Upstream240.SYNC_TIME_FILE, Simplenote.SYNC_TIME_PREFERENCES)
    }

    @Test
    fun openingSettingsKeepsEveryUpstreamValueAndType() {
        Upstream240.seedSettings(application)
        val before = Upstream240.defaultPrefs(application).all.toMap()

        // What inflating the fork's Settings screen does with defaults for missing keys.
        PreferenceManager.setDefaultValues(application, R.xml.preferences, true)

        val after = Upstream240.defaultPrefs(application).all
        for ((key, value) in before) {
            assertEquals(key, value, after[key])
            assertEquals(key, value!!::class, after[key]!!::class)
        }
    }

    private fun clearAll() {
        Upstream240.defaultPrefs(application).edit().clear().commit()
        application.getSharedPreferences(Upstream240.SCROLL_POSITION_FILE, Context.MODE_PRIVATE)
            .edit().clear().commit()
        application.getSharedPreferences("wordpress_auth", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private companion object {
        const val TOKEN = "upstream-wp-token"
        const val NOTE_KEY = "f8a1c2d3e4b5"
    }
}
