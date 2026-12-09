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
        val preferences = preferences(recents)

        assertEquals(listOf("alpha", "7", "beta"), preferences.recentSearches)
    }

    @Test
    fun stringRecentSearchEntriesPreserveValuesAndOrder() {
        val recents = JSONArray()
            .put(" first ")
            .put("repeat")
            .put("")
            .put("repeat")
            .put("7")
        val preferences = preferences(recents)

        assertEquals(listOf(" first ", "repeat", "repeat", "7"), preferences.recentSearches)
    }

    private fun preferences(recents: JSONArray): Preferences {
        val properties = JSONObject().put("recent_searches", recents)
        return Preferences.Schema().build(Preferences.PREFERENCES_OBJECT_KEY, properties)
    }
}
