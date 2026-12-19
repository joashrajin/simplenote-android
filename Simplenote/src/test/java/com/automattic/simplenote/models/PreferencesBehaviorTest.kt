package com.automattic.simplenote.models

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesBehaviorTest {
    @Test
    fun analyticsEnabledDefaultsTrueAndHandlesBooleanAndIntegerValues() {
        val prefs = preferences(JSONObject())
        assertTrue(prefs.analyticsEnabled)

        prefs.analyticsEnabled = false
        assertFalse(prefs.analyticsEnabled)

        val iosZero = preferences(JSONObject().put("analytics_enabled", 0))
        assertFalse(iosZero.analyticsEnabled)

        val iosOne = preferences(JSONObject().put("analytics_enabled", 1))
        assertTrue(iosOne.analyticsEnabled)
    }

    @Test
    fun wasSustainerDefaultsFalseAndHandlesBooleanAndIntegerValues() {
        val prefs = preferences(JSONObject())
        assertFalse(prefs.wasSustainer)

        val boolTrue = preferences(JSONObject().put("was_sustainer", true))
        assertTrue(boolTrue.wasSustainer)

        val iosZero = preferences(JSONObject().put("was_sustainer", 0))
        assertFalse(iosZero.wasSustainer)

        val iosOne = preferences(JSONObject().put("was_sustainer", 1))
        assertTrue(iosOne.wasSustainer)
    }

    @Test
    fun setRecentSearchesWithNullClearsStoredSearches() {
        val prefs = preferences(JSONObject())
        prefs.setRecentSearches(listOf("alpha", "beta"))
        assertEquals(listOf("alpha", "beta"), prefs.recentSearches)

        prefs.setRecentSearches(null)
        assertTrue(prefs.recentSearches.isEmpty())
    }

    @Test
    fun legacySubscriptionKeysDoNotBreakPreferencesLoading() {
        val properties = JSONObject()
            .put("subscription_level", "sustainer")
            .put("subscription_platform", "android")
            .put("subscription_date", 1_700_000_000L)
            .put("was_sustainer", true)

        val prefs = preferences(properties)

        assertTrue(prefs.wasSustainer)
        assertEquals("sustainer", prefs.properties.getString("subscription_level"))
        assertEquals("android", prefs.properties.getString("subscription_platform"))
        assertEquals(1_700_000_000L, prefs.properties.getLong("subscription_date"))
    }

    private fun preferences(properties: JSONObject): Preferences =
        Preferences.Schema().build(Preferences.PREFERENCES_OBJECT_KEY, properties)
}
