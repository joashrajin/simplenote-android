package com.automattic.simplenote.upgrade

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.PreferencesActivity
import com.automattic.simplenote.PreferencesFragment
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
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
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock

/**
 * What an update from 2.40 must keep: the keys, types and defaults Settings stores, its rows and their choices. Keys,
 * values and texts are literals on purpose, so that a renamed app constant or resource fails here.
 *
 * PreferencesFragmentTest already pins the first-open values of detect links, theme, font size and sort order, and
 * that stored values are kept, so this adds only what it leaves out.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SettingsContractTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val stored: SharedPreferences =
        context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val synced = mock<Preferences> { on { analyticsEnabled } doReturn true }
    private val preferencesBucket = mock<Bucket<Preferences>> { on { get(any()) } doReturn synced }

    @Before
    fun setUp() {
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.preferencesBucket = preferencesBucket
        AppLockManager.getInstance().setCurrentAppLock(DefaultAppLock(context))
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.preferencesBucket = null
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    // Nothing else: not the rows that only act, and not the style, which only the style picker writes.
    @Test
    fun theFirstOpenStoresTheseKeysAndNothingElse() {
        assertEquals(emptyMap<String, Any>(), stored.all)

        open()

        assertEquals(FIRST_OPEN_KEYS, stored.all.keys)
        assertEquals(false, stored.all["pref_key_condensed_note_list"])
        assertEquals(false, stored.all["pref_key_sort_tags_alpha"])
        assertEquals(false, stored.all["pref_key_sustainer_icon"])
    }

    @Test
    fun openingSettingsCreatesNoDefaultValuesFile() {
        open()

        val marker = context.getSharedPreferences("_has_set_default_values", Context.MODE_PRIVATE)
        assertEquals(emptyMap<String, Any>(), marker.all)
    }

    @Test
    fun theAnalyticsCopyFollowsTheSyncedObjectWhenItIsOff() {
        synced.stub { on { analyticsEnabled } doReturn false }
        stored.edit().putBoolean("pref_key_analytics_switch", true).commit()

        open()

        assertEquals(false, stored.all["pref_key_analytics_switch"])
    }

    @Test
    fun theAnalyticsCopyFollowsTheSyncedObjectWhenItIsOn() {
        stored.edit().putBoolean("pref_key_analytics_switch", false).commit()

        open()

        assertEquals(true, stored.all["pref_key_analytics_switch"])
    }

    @Test
    fun aMissingSyncedObjectLeavesTheAnalyticsDefaultOn() {
        preferencesBucket.stub { on { get(any()) } doThrow BucketObjectMissingException() }
        whenever(preferencesBucket.newObject(any())).thenReturn(synced)

        open()

        assertEquals(true, stored.all["pref_key_analytics_switch"])
    }

    @Test
    fun headersAndRowsKeepTheirOrder() {
        val screen = open().preferenceScreen

        val shown = screen.children().flatMap { header ->
            listOf("# ${header.title}") + (header as PreferenceGroup).children().map { it.describe() }
        }

        assertEquals(ROWS, shown)
    }

    @Test
    fun listsOfferTheSameChoices() {
        val fragment = open()

        assertEquals(SORT_CHOICES, fragment.choices("pref_key_sort_order"))
        assertEquals(THEME_CHOICES, fragment.choices("pref_key_theme"))
        assertEquals(FONT_CHOICES, fragment.choices("pref_key_font_size"))
    }

    @Test
    fun everyValueStoredBy240KeepsItsValueAndType() {
        Upstream240.seedSettings(context)
        // The stored analytics value is only a copy of the synced one, which was off where it was stored as off.
        synced.stub { on { analyticsEnabled } doReturn false }
        val before = stored.all.toMap()

        open()

        val after = stored.all
        before.forEach { (key, value) ->
            assertEquals(key, value, after[key])
            assertEquals(key, value!!::class, after[key]!!::class)
        }
    }

    // Android 10 and later list a fourth theme value without a name, in 2.40 too.
    @Test
    fun theStoredThemeWithoutANameShowsAsSystemDefaultAndStays() {
        stored.edit().putString("pref_key_theme", "3").commit()

        val fragment = open()

        assertEquals("System default", fragment.findPreference<Preference>("pref_key_theme")!!.summary.toString())
        assertEquals("3", stored.all["pref_key_theme"])
    }

    private fun open(): PreferencesFragment {
        val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity.supportFragmentManager.findFragmentByTag("tag_preferences") as PreferencesFragment
    }

    private fun PreferenceGroup.children(): List<Preference> = (0 until preferenceCount).map(::getPreference)

    // The cookie row has no title.
    private fun Preference.describe(): String {
        val name = (title ?: summary).toString()
        return if (isVisible) name else "$name (hidden)"
    }

    private fun PreferencesFragment.choices(key: String): List<Pair<String, String>> {
        val list = findPreference<ListPreference>(key)!!
        return list.entries.map { it.toString() }.zip(list.entryValues.map { it.toString() })
    }

    private companion object {
        // The same eight keys as 2.40.
        val FIRST_OPEN_KEYS = setOf(
            "pref_key_condensed_note_list",
            "pref_key_sort_order",
            "pref_key_sort_tags_alpha",
            "pref_key_theme",
            "pref_key_sustainer_icon",
            "pref_key_font_size",
            "pref_key_detect_links",
            "pref_key_analytics_switch",
        )

        // Signed in, without a passcode. App language and Unlock with fingerprint are new since 2.40.
        val ROWS = listOf(
            "# Notes",
            "Condensed note list",
            "Sort order",
            "# Tags",
            "Sort alphabetically",
            "# Appearance",
            "Theme",
            "Style",
            "App language",
            "Sustainer app icon (hidden)",
            "# Editor",
            "Font size",
            "Detect links",
            "# Passcode Lock",
            "Turn passcode lock on",
            "Change passcode",
            "Unlock with fingerprint (hidden)",
            "# Account",
            "Log out",
            "Import data",
            "Export data",
            "Delete account",
            "# Privacy",
            "Share analytics",
            "Help us improve Simplenote by sharing usage data with our analytics tool. Learn more",
            "# More",
            "About",
            "Get help",
            "Send logs",
            "Visit website",
        )

        val SORT_CHOICES = listOf(
            "Modified: Newest" to "0",
            "Modified: Oldest" to "1",
            "Created: Newest" to "2",
            "Created: Oldest" to "3",
            "Name: A-Z" to "4",
            "Name: Z-A" to "5",
        )

        val THEME_CHOICES = listOf("Light" to "0", "Dark" to "1", "System default" to "2")

        val FONT_CHOICES = listOf(
            "Extra small" to "12",
            "Small" to "14",
            "Normal" to "16",
            "Large" to "18",
            "Extra large" to "22",
        )
    }
}
