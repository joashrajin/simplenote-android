package com.automattic.simplenote.models

import com.automattic.simplenote.savingInOrder
import com.simperium.client.BucketObject
import com.simperium.client.BucketSchema
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class Preferences private constructor(key: String?, properties: JSONObject?) : BucketObject(key, properties) {
    // The object is stored as a whole, so the last save has to be written last.
    override fun save() = savingInOrder { super.save() }

    var analyticsEnabled: Boolean
        get() {
            val isEnabled = getProperty(ANALYTICS_ENABLED_KEY) ?: return true
            return asChoice(isEnabled)
        }
        set(enabled) {
            try {
                properties.put(ANALYTICS_ENABLED_KEY, enabled)
            } catch (e: JSONException) {
                e.printStackTrace()
            }
        }

    /** True in an object nobody has chosen in, such as one made for recent searches. [analyticsEnabled] says on. */
    val lacksAnalyticsChoice: Boolean
        get() = getProperty(ANALYTICS_ENABLED_KEY) == null

    fun clearAnalyticsChoice() {
        properties.remove(ANALYTICS_ENABLED_KEY)
    }

    /** The choice in the last version the server sent or accepted, or null if that states none. */
    val serverAnalyticsChoice: Boolean?
        get() = unmodifiedValue.opt(ANALYTICS_ENABLED_KEY)?.let(::asChoice)

    // Simperium-iOS sets booleans as integer values (0 or 1)
    private fun asChoice(value: Any): Boolean = value as? Boolean ?: (value is Int && value > 0)

    val recentSearches: ArrayList<String>
        get() {
            val value = getProperty(RECENT_SEARCHES_KEY)
            if (value is JSONArray) {
                val recentsList = ArrayList<String>(value.length())
                for (i in 0 until value.length()) {
                    val recent = value.opt(i)
                    if (recent is String && recent.isNotEmpty()) {
                        recentsList.add(recent)
                    }
                }
                return recentsList
            }
            return ArrayList()
        }

    fun setRecentSearches(recents: List<String>?) {
        setProperty(RECENT_SEARCHES_KEY, JSONArray(recents ?: emptyList<String>()))
    }

    val wasSustainer: Boolean
        get() {
            val stored = getProperty(WAS_SUSTAINER_KEY) ?: return false
            return if (stored is Boolean) {
                stored
            } else {
                stored is Int && stored > 0
            }
        }

    class Schema : BucketSchema<Preferences>() {
        init {
            autoIndex()
        }

        override fun getRemoteName(): String = BUCKET_NAME

        override fun build(key: String?, properties: JSONObject?): Preferences = Preferences(key, properties)

        override fun update(prefs: Preferences, properties: JSONObject) {
            prefs.properties = properties
        }
    }

    companion object {
        const val BUCKET_NAME = "preferences"
        const val PREFERENCES_OBJECT_KEY = "preferences-key"
        const val MAX_RECENT_SEARCHES = 5

        private const val ANALYTICS_ENABLED_KEY = "analytics_enabled"
        private const val RECENT_SEARCHES_KEY = "recent_searches"
        private const val WAS_SUSTAINER_KEY = "was_sustainer"
    }
}
