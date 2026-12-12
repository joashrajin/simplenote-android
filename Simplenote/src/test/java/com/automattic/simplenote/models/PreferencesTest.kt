package com.automattic.simplenote.models

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesTest {
    @Test
    fun nonStringRecentSearchEntriesAreIgnored() {
        val recents = JSONArray()
            .put("alpha")
            .put(7)
            .put("7")
            .put(true)
            .put(JSONObject().put("key", "value"))
            .put(JSONObject.NULL)
            .put("")
            .put("beta")

        assertEquals(listOf("alpha", "7", "beta"), preferences(recents).recentSearches)
    }

    @Test
    fun stringRecentSearchEntriesPreserveValuesAndOrder() {
        val recents = JSONArray()
            .put(" first ")
            .put("repeat")
            .put("")
            .put("repeat")
            .put("7")

        assertEquals(listOf(" first ", "repeat", "repeat", "7"), preferences(recents).recentSearches)
    }

    @Test
    fun savedRecentSearchesAreStoredAsAJsonArrayOfStrings() {
        val preferences = preferences(JSONArray().put("alpha").put(7))

        preferences.setRecentSearches(preferences.recentSearches)

        val stored = preferences.properties.getJSONArray("recent_searches")
        assertEquals(1, stored.length())
        assertEquals("alpha", stored.getString(0))
    }

    private fun preferences(recents: JSONArray): Preferences {
        val properties = JSONObject().put("recent_searches", recents)
        return Preferences.Schema().build(Preferences.PREFERENCES_OBJECT_KEY, properties)
    }
}
