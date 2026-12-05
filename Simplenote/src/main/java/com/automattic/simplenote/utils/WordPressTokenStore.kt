package com.automattic.simplenote.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.preference.PreferenceManager

class WordPressTokenStore internal constructor(
    private val preferences: SharedPreferences,
    private val legacyPreferences: SharedPreferences
) {
    // Migration and tombstone-scrub states commit synchronously so the result is trustworthy;
    // steady state (tombstoned, no legacy key) is write-free, making this a one-time cost per
    // transition even on main-thread callers.
    fun getToken(): String {
        synchronized(TOKEN_LOCK) {
            val token = getString(preferences, TOKEN_KEY)
            if (getBoolean(preferences, MIGRATION_COMPLETE_KEY)) {
                persistStateBeforeRemovingLegacyToken(token)
                return token
            }

            val legacyToken = getString(legacyPreferences, LEGACY_TOKEN_KEY)
            val tokenToStore = token.ifEmpty { legacyToken }
            if (commitState(tokenToStore)) {
                removeLegacyToken()
            }

            return tokenToStore
        }
    }

    fun setToken(token: String?): Boolean {
        synchronized(TOKEN_LOCK) {
            if (token.isNullOrEmpty()) {
                return clearTokenLocked()
            }

            if (!commitState(token)) {
                return false
            }

            removeLegacyToken()
            return true
        }
    }

    fun clearToken(): Boolean {
        synchronized(TOKEN_LOCK) {
            return clearTokenLocked()
        }
    }

    fun clearTokenWithRetry(): Boolean = clearToken() || clearToken()

    fun prepareForBackup(): Boolean {
        synchronized(TOKEN_LOCK) {
            if (getBoolean(preferences, MIGRATION_COMPLETE_KEY)) {
                return persistStateBeforeRemovingLegacyToken(getString(preferences, TOKEN_KEY))
            }

            val token = getString(preferences, TOKEN_KEY)
            val legacyToken = getString(legacyPreferences, LEGACY_TOKEN_KEY)
            val tokenToStore = token.ifEmpty { legacyToken }

            return commitState(tokenToStore) && removeLegacyToken()
        }
    }

    private fun clearTokenLocked(): Boolean {
        val stateCommitted = commitState("")
        val legacyRemoved = removeLegacyToken()
        return stateCommitted && legacyRemoved
    }

    private fun persistStateBeforeRemovingLegacyToken(token: String): Boolean {
        if (!legacyPreferences.contains(LEGACY_TOKEN_KEY)) {
            return true
        }

        return commitState(token) && removeLegacyToken()
    }

    private fun commitState(token: String): Boolean {
        val editor = preferences.edit()
        if (token.isEmpty()) {
            editor.remove(TOKEN_KEY)
        } else {
            editor.putString(TOKEN_KEY, token)
        }
        editor.putBoolean(MIGRATION_COMPLETE_KEY, true)
        return editor.commit()
    }

    private fun removeLegacyToken(): Boolean {
        if (!legacyPreferences.contains(LEGACY_TOKEN_KEY)) {
            return true
        }

        return legacyPreferences.edit().remove(LEGACY_TOKEN_KEY).commit()
    }

    companion object {
        @JvmField
        internal val LEGACY_TOKEN_KEY: String = PrefUtils.PREF_WP_TOKEN

        internal const val MIGRATION_COMPLETE_KEY: String = "legacy_migration_complete"

        internal const val PREFERENCES_NAME: String = "wordpress_auth"

        internal const val TOKEN_KEY: String = "access_token"

        private val TOKEN_LOCK = Any()

        @get:VisibleForTesting
        @set:VisibleForTesting
        internal var provider: (Context) -> WordPressTokenStore = { context ->
            val applicationContext = context.applicationContext ?: context
            WordPressTokenStore(
                applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
                PreferenceManager.getDefaultSharedPreferences(applicationContext)
            )
        }

        @JvmStatic
        fun from(context: Context): WordPressTokenStore = provider(context)

        private fun getBoolean(preferences: SharedPreferences, key: String): Boolean {
            return try {
                preferences.getBoolean(key, false)
            } catch (_: ClassCastException) {
                false
            }
        }

        private fun getString(preferences: SharedPreferences, key: String): String {
            return try {
                preferences.getString(key, "") ?: ""
            } catch (_: ClassCastException) {
                ""
            }
        }
    }
}
