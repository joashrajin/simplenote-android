package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ThemeUtilsBehaviorTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun getStyleAndGetCssFromStyleMapSelectedStyleAndDayNight() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_BLACK).commit()

        assertEquals(R.style.Style_Black, ThemeUtils.getStyle(context))
        assertTrue(ThemeUtils.isLightTheme(context))
        assertEquals("light_black.css", ThemeUtils.getCssFromStyle(context))

        val nightConfig = Configuration(context.resources.configuration).apply {
            uiMode = Configuration.UI_MODE_NIGHT_YES
        }
        val nightContext = context.createConfigurationContext(nightConfig)
        assertFalse(ThemeUtils.isLightTheme(nightContext))
        assertEquals("dark_black.css", ThemeUtils.getCssFromStyle(nightContext))
    }

    @Test
    fun setThemeSetsNightModeAndMarksThemeModifiedForDeepLink() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString(PrefUtils.PREF_THEME, "1").commit()

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("simplenote://preferences/theme"))
        val activity = Robolectric.buildActivity(Activity::class.java, intent).create().get()

        ThemeUtils.setTheme(activity)

        assertTrue(prefs.getBoolean(PrefUtils.PREF_THEME_MODIFIED, false))
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
    }
}
