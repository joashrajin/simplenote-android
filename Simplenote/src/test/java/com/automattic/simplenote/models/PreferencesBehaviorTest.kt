package com.automattic.simplenote.models

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun subscriptionEnumsParseCaseInsensitivelyAndFallbackToNull() {
        assertEquals(
            Preferences.SubscriptionPlatform.ANDROID,
            Preferences.SubscriptionPlatform.fromString("ANDROID"),
        )
        assertEquals(
            Preferences.SubscriptionPlatform.IOS,
            Preferences.SubscriptionPlatform.fromString("ios"),
        )
        assertNull(Preferences.SubscriptionPlatform.fromString("unknown"))
        assertNull(Preferences.SubscriptionPlatform.fromString(null))

        assertEquals(
            Preferences.SubscriptionLevel.SUSTAINER,
            Preferences.SubscriptionLevel.fromString("SUSTAINER"),
        )
        assertNull(Preferences.SubscriptionLevel.fromString("unknown"))
        assertNull(Preferences.SubscriptionLevel.fromString(null))
    }

    private fun preferences(properties: JSONObject): Preferences =
        Preferences.Schema().build(Preferences.PREFERENCES_OBJECT_KEY, properties)
}
