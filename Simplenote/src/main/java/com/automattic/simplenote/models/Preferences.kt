package com.automattic.simplenote.models

import com.simperium.client.BucketObject
import com.simperium.client.BucketSchema
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class Preferences private constructor(key: String?, properties: JSONObject?) : BucketObject(key, properties) {
    var analyticsEnabled: Boolean
        get() {
            val isEnabled = getProperty(ANALYTICS_ENABLED_KEY) ?: return true
            return if (isEnabled is Boolean) {
                isEnabled
            } else {
                // Simperium-iOS sets booleans as integer values (0 or 1)
                isEnabled is Int && isEnabled > 0
            }
        }
        set(enabled) {
            try {
                properties.put(ANALYTICS_ENABLED_KEY, enabled)
            } catch (e: JSONException) {
                e.printStackTrace()
            }
        }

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

    // These are legacy "Simplenote sustainer" methods. Keeping around for testing purposes.
    fun setActiveSubscription(purchaseTime: Long) {
        setSubscriptionPlatform(SubscriptionPlatform.ANDROID)
        setSubscriptionLevel(SubscriptionLevel.SUSTAINER)
        setSubscriptionDate(purchaseTime)
        save()
    }

    fun removeActiveSubscription() {
        setSubscriptionPlatform(SubscriptionPlatform.NONE)
        setSubscriptionLevel(SubscriptionLevel.NONE)
        setSubscriptionDate(null)
        save()
    }

    val currentSubscriptionPlatform: SubscriptionPlatform?
        get() {
            val subscriptionPlatform = getProperty(SUBSCRIPTION_PLATFORM_KEY) ?: return null
            return if (subscriptionPlatform is String) {
                SubscriptionPlatform.fromString(subscriptionPlatform)
            } else {
                null
            }
        }

    fun setSubscriptionDate(subscriptionDate: Long?) {
        setProperty(SUBSCRIPTION_DATE_KEY, subscriptionDate)
    }

    fun setSubscriptionPlatform(subscriptionPlatform: SubscriptionPlatform) {
        setProperty(SUBSCRIPTION_PLATFORM_KEY, subscriptionPlatform.getName())
    }

    fun setSubscriptionLevel(subscriptionLevel: SubscriptionLevel) {
        setProperty(SUBSCRIPTION_LEVEL_KEY, subscriptionLevel.getName())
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

    enum class SubscriptionPlatform(private val platformName: String?) {
        ANDROID("android"),
        IOS("iOS"),
        WEB("WEB"),
        NONE(null);

        fun getName(): String? = platformName

        companion object {
            @JvmStatic
            fun fromString(platformName: String?): SubscriptionPlatform? {
                if (platformName != null) {
                    for (platform in entries) {
                        if (platformName.equals(platform.getName(), ignoreCase = true)) {
                            return platform
                        }
                    }
                }
                return null
            }
        }
    }

    enum class SubscriptionLevel(private val subscriptionLevel: String?) {
        SUSTAINER("sustainer"),
        NONE(null);

        fun getName(): String? = subscriptionLevel

        companion object {
            @JvmStatic
            fun fromString(level: String?): SubscriptionLevel? {
                if (level != null) {
                    for (item in entries) {
                        if (level.equals(item.getName(), ignoreCase = true)) {
                            return item
                        }
                    }
                }
                return null
            }
        }
    }

    companion object {
        const val BUCKET_NAME = "preferences"
        const val PREFERENCES_OBJECT_KEY = "preferences-key"
        const val MAX_RECENT_SEARCHES = 5

        private const val ANALYTICS_ENABLED_KEY = "analytics_enabled"
        private const val RECENT_SEARCHES_KEY = "recent_searches"
        private const val SUBSCRIPTION_LEVEL_KEY = "subscription_level"
        private const val SUBSCRIPTION_PLATFORM_KEY = "subscription_platform"
        private const val SUBSCRIPTION_DATE_KEY = "subscription_date"
        private const val WAS_SUSTAINER_KEY = "was_sustainer"
    }
}
