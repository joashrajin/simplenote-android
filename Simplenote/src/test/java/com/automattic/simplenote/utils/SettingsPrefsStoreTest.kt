package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.upgrade.Upstream240
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsPrefsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val store = SettingsPrefsStore(context)
    private val defaultFontSize = context.resources.getInteger(R.integer.default_font_size)

    private class StringBacked(
        val key: String,
        val default: Int,
        val value: Int,
        val get: (SettingsPrefsStore) -> Int,
        val set: (SettingsPrefsStore, Int) -> Unit,
    )

    private class BoolBacked(
        val key: String,
        val default: Boolean,
        val get: (SettingsPrefsStore) -> Boolean,
        val set: (SettingsPrefsStore, Boolean) -> Unit,
    )

    private val stringBacked = listOf(
        StringBacked(PrefUtils.PREF_SORT_ORDER, 0, 4, { it.sortOrder }, { s, v -> s.sortOrder = v }),
        StringBacked(PrefUtils.PREF_THEME, 2, 1, { it.theme }, { s, v -> s.theme = v }),
        StringBacked(PrefUtils.PREF_FONT_SIZE, defaultFontSize, 22, { it.fontSize }, { s, v -> s.fontSize = v }),
    )

    private val boolBacked = listOf(
        BoolBacked(PrefUtils.PREF_CONDENSED_LIST, false, { it.condensedList }, { s, v -> s.condensedList = v }),
        BoolBacked(PrefUtils.PREF_SORT_TAGS_ALPHA, false, { it.sortTagsAlphabetically }, { s, v ->
            s.sortTagsAlphabetically = v
        }),
        BoolBacked(SettingsPrefsStore.KEY_SUSTAINER_ICON, false, { it.sustainerIcon }, { s, v ->
            s.sustainerIcon = v
        }),
        BoolBacked(PrefUtils.PREF_DETECT_LINKS, true, { it.detectLinks }, { s, v -> s.detectLinks = v }),
        BoolBacked(ANALYTICS_KEY, true, { it.analyticsEnabled }, { s, v -> s.analyticsEnabled = v }),
    )

    @Test
    fun defaultsMatchTheValuesPreferencesXmlWouldPersist() {
        PreferenceManager.setDefaultValues(context, R.xml.preferences, true)

        assertEquals("2", prefs.getString(PrefUtils.PREF_THEME, null))
        assertEquals("0", prefs.getString(PrefUtils.PREF_SORT_ORDER, null))
        assertEquals(defaultFontSize.toString(), prefs.getString(PrefUtils.PREF_FONT_SIZE, null))
        assertEquals(true, prefs.getBoolean(PrefUtils.PREF_DETECT_LINKS, false))

        val xmlDefaults = SettingsPrefsStore(context)
        val untouched = SettingsPrefsStore(emptyPrefs(), defaultFontSize, true)

        assertEquals(untouched.condensedList, xmlDefaults.condensedList)
        assertEquals(untouched.sortOrder, xmlDefaults.sortOrder)
        assertEquals(untouched.sortTagsAlphabetically, xmlDefaults.sortTagsAlphabetically)
        assertEquals(untouched.theme, xmlDefaults.theme)
        assertEquals(untouched.sustainerIcon, xmlDefaults.sustainerIcon)
        assertEquals(untouched.fontSize, xmlDefaults.fontSize)
        assertEquals(untouched.detectLinks, xmlDefaults.detectLinks)
        assertEquals(untouched.analyticsEnabled, xmlDefaults.analyticsEnabled)
    }

    @Test
    fun xmlPersistedDefaultsHaveTheStoredTypesTheStoreUses() {
        PreferenceManager.setDefaultValues(context, R.xml.preferences, true)

        stringBacked.forEach { assertTrue(it.key, prefs.all[it.key] is String) }
        boolBacked.forEach { assertTrue(it.key, prefs.all[it.key] is Boolean) }
    }

    @Test
    fun unsetValuesReadAsDefaultsWithoutWritingAnything() {
        assertEquals(false, store.condensedList)
        assertEquals(0, store.sortOrder)
        assertEquals(false, store.sortTagsAlphabetically)
        assertEquals(2, store.theme)
        assertEquals(ThemeUtils.STYLE_DEFAULT, store.styleIndex)
        assertEquals(false, store.sustainerIcon)
        assertEquals(defaultFontSize, store.fontSize)
        assertEquals(true, store.detectLinks)
        assertEquals(true, store.analyticsEnabled)

        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun stringBackedKeysRoundTripAsStrings() {
        stringBacked.forEach {
            it.set(store, it.value)

            assertEquals(it.key, it.value, it.get(store))
            assertEquals(it.key, it.value.toString(), prefs.getString(it.key, null))
        }
    }

    @Test
    fun booleanKeysRoundTripAsBooleans() {
        boolBacked.forEach {
            it.set(store, !it.default)
            assertEquals(it.key, !it.default, it.get(store))
            assertEquals(it.key, !it.default, prefs.all[it.key])

            it.set(store, it.default)
            assertEquals(it.key, it.default, it.get(store))
            assertEquals(it.key, it.default, prefs.all[it.key])
        }
    }

    @Test
    fun styleIndexIsReadFromWhatPrefUtilsWrites() {
        PrefUtils.setStyleIndex(context, ThemeUtils.STYLE_SEPIA)

        assertEquals(ThemeUtils.STYLE_SEPIA, store.styleIndex)
    }

    @Test
    fun storeWritesDoNotTouchOtherKeys() {
        store.theme = 0
        store.detectLinks = false

        assertEquals(setOf(PrefUtils.PREF_THEME, PrefUtils.PREF_DETECT_LINKS), prefs.all.keys)
    }

    @Test
    fun valuesWrittenByTheStoreAreReadByPrefUtils() {
        store.sortOrder = PrefUtils.ALPHABETICAL_DESCENDING
        store.theme = 1
        store.fontSize = 18
        store.condensedList = true
        store.sortTagsAlphabetically = true
        store.detectLinks = false
        store.analyticsEnabled = false

        assertEquals(PrefUtils.ALPHABETICAL_DESCENDING, PrefUtils.getIntPref(context, PrefUtils.PREF_SORT_ORDER))
        assertEquals(1, PrefUtils.getIntPref(context, PrefUtils.PREF_THEME, 2))
        assertEquals(18, PrefUtils.getFontSize(context))
        assertTrue(PrefUtils.getBoolPref(context, PrefUtils.PREF_CONDENSED_LIST))
        assertTrue(PrefUtils.getBoolPref(context, PrefUtils.PREF_SORT_TAGS_ALPHA))
        assertFalse(PrefUtils.getBoolPref(context, PrefUtils.PREF_DETECT_LINKS, true))
        assertFalse(PrefUtils.getBoolPref(context, ANALYTICS_KEY, true))
    }

    @Test
    fun valuesWrittenThroughPrefUtilsAreReadByTheStore() {
        PrefUtils.setStyleIndex(context, ThemeUtils.STYLE_CLASSIC)
        prefs.edit()
            .putString(PrefUtils.PREF_FONT_SIZE, "12")
            .putString(PrefUtils.PREF_SORT_ORDER, "3")
            .putString(PrefUtils.PREF_THEME, "0")
            .putBoolean(PrefUtils.PREF_CONDENSED_LIST, true)
            .putBoolean(PrefUtils.PREF_SORT_TAGS_ALPHA, true)
            .putBoolean(PrefUtils.PREF_DETECT_LINKS, false)
            .putBoolean(ANALYTICS_KEY, false)
            .commit()

        assertEquals(12, store.fontSize)
        assertEquals(ThemeUtils.STYLE_CLASSIC, store.styleIndex)
        assertEquals(3, store.sortOrder)
        assertEquals(0, store.theme)
        assertTrue(store.condensedList)
        assertTrue(store.sortTagsAlphabetically)
        assertFalse(store.detectLinks)
        assertFalse(store.analyticsEnabled)
    }

    @Test
    fun storeAndPrefUtilsAgreeOnDefaults() {
        assertEquals(PrefUtils.getIntPref(context, PrefUtils.PREF_SORT_ORDER), store.sortOrder)
        assertEquals(PrefUtils.getFontSize(context), store.fontSize)
        assertEquals(PrefUtils.getBoolPref(context, PrefUtils.PREF_CONDENSED_LIST), store.condensedList)
        assertEquals(PrefUtils.getBoolPref(context, PrefUtils.PREF_SORT_TAGS_ALPHA), store.sortTagsAlphabetically)
        assertEquals(PrefUtils.getStyleIndexSelected(context), store.styleIndex)
        assertEquals(PrefUtils.isDetectLinksEnabled(context), store.detectLinks)
    }

    @Test
    fun detectLinksDefaultIsReadFromResources() {
        val resources = spy(context.resources)
        doReturn(false).whenever(resources).getBoolean(R.bool.detect_links_default)
        val linksOff = object : ContextWrapper(context) {
            override fun getResources(): Resources = resources
        }

        val offByDefault = SettingsPrefsStore(linksOff)

        assertFalse(offByDefault.detectLinks)
        offByDefault.writeMissingDefaults()
        assertEquals(false, prefs.all[PrefUtils.PREF_DETECT_LINKS])
    }

    @Test
    fun stringBackedKeysFallBackWhenAnotherTypeIsStored() {
        stringBacked.forEach { prefs.edit().putBoolean(it.key, true).commit() }
        stringBacked.forEach { assertEquals(it.key, it.default, it.get(store)) }

        stringBacked.forEach { prefs.edit().putInt(it.key, 3).commit() }
        stringBacked.forEach { assertEquals(it.key, it.default, it.get(store)) }
    }

    @Test
    fun stringBackedKeysFallBackWhenTheStoredStringIsNotANumber() {
        stringBacked.forEach { prefs.edit().putString(it.key, "dark").commit() }

        stringBacked.forEach { assertEquals(it.key, it.default, it.get(store)) }
    }

    @Test
    fun booleanKeysFallBackWhenAnotherTypeIsStored() {
        boolBacked.forEach { prefs.edit().putString(it.key, "true").commit() }
        boolBacked.forEach { assertEquals(it.key, it.default, it.get(store)) }

        boolBacked.forEach { prefs.edit().putInt(it.key, 1).commit() }
        boolBacked.forEach { assertEquals(it.key, it.default, it.get(store)) }
    }

    @Test
    fun styleIndexFallsBackWhenAStringIsStored() {
        prefs.edit().putString(PrefUtils.PREF_STYLE_INDEX, "3").commit()

        assertEquals(ThemeUtils.STYLE_DEFAULT, store.styleIndex)
    }

    @Test
    fun wrongTypeFallbackDoesNotOverwriteTheStoredValue() {
        prefs.edit().putBoolean(PrefUtils.PREF_THEME, true).commit()

        store.theme

        assertEquals(true, prefs.all[PrefUtils.PREF_THEME])
    }

    @Test
    fun writingOverAWrongTypedValueReplacesIt() {
        prefs.edit().putBoolean(PrefUtils.PREF_THEME, true).putString(PrefUtils.PREF_DETECT_LINKS, "x").commit()

        store.theme = 1
        store.detectLinks = false

        assertEquals("1", prefs.all[PrefUtils.PREF_THEME])
        assertEquals(false, prefs.all[PrefUtils.PREF_DETECT_LINKS])
    }

    @Test
    fun changesEmitsForExternalWritesToEachSettingsKey() = runTest {
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        prefs.edit().putString(PrefUtils.PREF_THEME, "0").commit()
        assertEquals(1, emissions.size)

        prefs.edit().putBoolean(PrefUtils.PREF_CONDENSED_LIST, true).commit()
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "22").commit()
        prefs.edit().putInt(PrefUtils.PREF_STYLE_INDEX, 2).commit()
        prefs.edit().putBoolean(SettingsPrefsStore.KEY_SUSTAINER_ICON, true).commit()
        prefs.edit().putString(PrefUtils.PREF_SORT_ORDER, "5").commit()
        prefs.edit().putBoolean(PrefUtils.PREF_SORT_TAGS_ALPHA, true).commit()
        prefs.edit().putBoolean(PrefUtils.PREF_DETECT_LINKS, false).commit()
        prefs.edit().putBoolean(ANALYTICS_KEY, false).commit()

        assertEquals(9, emissions.size)
    }

    @Test
    fun changesEmitsForWritesThroughPrefUtilsAndTheStore() = runTest {
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "18").commit()
        PrefUtils.setStyleIndex(context, ThemeUtils.STYLE_BLACK)
        store.sortOrder = 1

        assertEquals(3, emissions.size)
    }

    @Test
    fun changesIgnoresUnrelatedKeys() = runTest {
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        prefs.edit().putBoolean(PrefUtils.PREF_THEME_MODIFIED, true).commit()
        prefs.edit().putString(PrefUtils.PREF_WP_TOKEN, "token").commit()

        assertTrue(emissions.isEmpty())
    }

    @Test
    fun changesEmitsWhenThePreferencesAreCleared() = runTest {
        prefs.edit().putString(PrefUtils.PREF_THEME, "0").commit()
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        prefs.edit().clear().commit()

        assertEquals(1, emissions.size)
    }

    @Test
    fun changesIsColdAndEmitsNothingBeforeAWrite() = runTest {
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        assertTrue(emissions.isEmpty())
    }

    @Test
    fun writeMissingDefaultsMakesTheSameFileAsTheXmlWhenNothingIsStored() {
        assertSameFileAsTheXml { }
    }

    @Test
    fun writeMissingDefaultsMakesTheSameFileAsTheXmlOnA240File() {
        assertSameFileAsTheXml { Upstream240.seedSettings(context) }
    }

    @Test
    fun writeMissingDefaultsMakesTheSameFileAsTheXmlOnAHalfFilledFile() {
        assertSameFileAsTheXml {
            prefs.edit()
                .putString(PrefUtils.PREF_THEME, "0")
                .putString(PrefUtils.PREF_FONT_SIZE, "20")
                .putBoolean(PrefUtils.PREF_DETECT_LINKS, false)
                .putBoolean(ANALYTICS_KEY, false)
                .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_SEPIA)
                .commit()
        }
    }

    private fun assertSameFileAsTheXml(seed: () -> Unit) {
        seed()
        PreferenceManager.setDefaultValues(context, R.xml.preferences, true)
        val fromXml = prefs.all.toMap()
        prefs.edit().clear().commit()
        seed()

        store.writeMissingDefaults()

        assertEquals(fromXml, prefs.all)
    }

    @Test
    fun writeMissingDefaultsKeepsStoredValues() {
        prefs.edit()
            .putString(PrefUtils.PREF_THEME, "0")
            .putBoolean(PrefUtils.PREF_DETECT_LINKS, false)
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_SEPIA)
            .commit()

        store.writeMissingDefaults()

        assertEquals("0", prefs.all[PrefUtils.PREF_THEME])
        assertEquals(false, prefs.all[PrefUtils.PREF_DETECT_LINKS])
        assertEquals(ThemeUtils.STYLE_SEPIA, prefs.all[PrefUtils.PREF_STYLE_INDEX])
        assertEquals("0", prefs.all[PrefUtils.PREF_SORT_ORDER])
    }

    @Test
    fun writeMissingDefaultsLeavesWrongTypedValuesAlone() {
        prefs.edit().putBoolean(PrefUtils.PREF_THEME, true).commit()

        store.writeMissingDefaults()

        assertEquals(true, prefs.all[PrefUtils.PREF_THEME])
    }

    @Test
    fun writeMissingDefaultsWritesNothingOnceEveryKeyIsSet() = runTest {
        store.writeMissingDefaults()
        val emissions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.changes.collect { emissions += it } }

        store.writeMissingDefaults()

        assertTrue(emissions.isEmpty())
    }

    private fun emptyPrefs(): SharedPreferences =
        context.getSharedPreferences("settings_prefs_store_empty", Context.MODE_PRIVATE)

    private companion object {
        const val ANALYTICS_KEY = "pref_key_analytics_switch"
    }
}
