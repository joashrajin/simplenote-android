package com.automattic.simplenote.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ThemeUtils.STYLE_DEFAULT
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Typed access to the settings screen's preferences in the default SharedPreferences, with the storage types and
 * defaults of res/xml/preferences.xml and PrefUtils: theme, sort order and font size are string-backed, the style
 * index is an Int, the rest are Booleans. Reads never write, and a value of an unexpected type reads as its default.
 */
class SettingsPrefsStore(
    private val preferences: SharedPreferences,
    private val defaultFontSize: Int,
    private val defaultDetectLinks: Boolean,
) {
    constructor(context: Context) : this(
        PreferenceManager.getDefaultSharedPreferences(context),
        context.resources.getInteger(R.integer.default_font_size),
        context.resources.getBoolean(R.bool.detect_links_default),
    )

    var condensedList: Boolean
        get() = bool(PrefUtils.PREF_CONDENSED_LIST, DEFAULT_CONDENSED_LIST)
        set(value) = putBool(PrefUtils.PREF_CONDENSED_LIST, value)

    var sortOrder: Int
        get() = stringInt(PrefUtils.PREF_SORT_ORDER, DEFAULT_SORT_ORDER)
        set(value) = putStringInt(PrefUtils.PREF_SORT_ORDER, value)

    var sortTagsAlphabetically: Boolean
        get() = bool(PrefUtils.PREF_SORT_TAGS_ALPHA, DEFAULT_SORT_TAGS_ALPHA)
        set(value) = putBool(PrefUtils.PREF_SORT_TAGS_ALPHA, value)

    var theme: Int
        get() = stringInt(PrefUtils.PREF_THEME, DEFAULT_THEME)
        set(value) = putStringInt(PrefUtils.PREF_THEME, value)

    // Only StyleActivity writes the style
    val styleIndex: Int
        get() = try {
            preferences.getInt(PrefUtils.PREF_STYLE_INDEX, DEFAULT_STYLE_INDEX)
        } catch (e: ClassCastException) {
            DEFAULT_STYLE_INDEX
        }

    var sustainerIcon: Boolean
        get() = bool(KEY_SUSTAINER_ICON, DEFAULT_SUSTAINER_ICON)
        set(value) = putBool(KEY_SUSTAINER_ICON, value)

    var fontSize: Int
        get() = stringInt(PrefUtils.PREF_FONT_SIZE, defaultFontSize)
        set(value) = putStringInt(PrefUtils.PREF_FONT_SIZE, value)

    var detectLinks: Boolean
        get() = bool(PrefUtils.PREF_DETECT_LINKS, defaultDetectLinks)
        set(value) = putBool(PrefUtils.PREF_DETECT_LINKS, value)

    /** The locally kept copy of the synced analytics choice. */
    var analyticsEnabled: Boolean
        get() = bool(KEY_ANALYTICS, DEFAULT_ANALYTICS)
        set(value) = putBool(KEY_ANALYTICS, value)

    /**
     * Writes the XML default of every settings key that has no stored value, as the androidx settings screen does the
     * first time it shows its preferences: detect links becomes detect_links_default, theme "2", sort order "0",
     * font size the default_font_size integer, share analytics true, and the condensed list, tag sort and sustainer
     * icon switches false. Stored values, including ones of an unexpected type, are kept. The style index has no XML
     * default and is never written.
     */
    fun writeMissingDefaults() {
        val missing = mapOf(
            PrefUtils.PREF_CONDENSED_LIST to DEFAULT_CONDENSED_LIST,
            PrefUtils.PREF_SORT_ORDER to DEFAULT_SORT_ORDER.toString(),
            PrefUtils.PREF_SORT_TAGS_ALPHA to DEFAULT_SORT_TAGS_ALPHA,
            PrefUtils.PREF_THEME to DEFAULT_THEME.toString(),
            KEY_SUSTAINER_ICON to DEFAULT_SUSTAINER_ICON,
            PrefUtils.PREF_FONT_SIZE to defaultFontSize.toString(),
            PrefUtils.PREF_DETECT_LINKS to defaultDetectLinks,
            KEY_ANALYTICS to DEFAULT_ANALYTICS,
        ).filterKeys { !preferences.contains(it) }
        if (missing.isEmpty()) {
            return
        }

        val editor = preferences.edit()
        missing.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                else -> editor.putString(key, value.toString())
            }
        }
        editor.apply()
    }

    /** Emits after any of the settings keys is written, including by other code, and when the file is cleared. */
    val changes: Flow<Unit> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in KEYS) {
                trySend(Unit)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    private fun bool(key: String, default: Boolean): Boolean = try {
        preferences.getBoolean(key, default)
    } catch (e: ClassCastException) {
        default
    }

    private fun stringInt(key: String, default: Int): Int {
        val stored = try {
            preferences.getString(key, default.toString())
        } catch (e: ClassCastException) {
            default.toString()
        }
        return StrUtils.strToInt(stored, default)
    }

    private fun putBool(key: String, value: Boolean) {
        preferences.edit().putBoolean(key, value).apply()
    }

    private fun putStringInt(key: String, value: Int) {
        preferences.edit().putString(key, value.toString()).apply()
    }

    companion object {
        const val KEY_SUSTAINER_ICON = "pref_key_sustainer_icon"
        const val KEY_ANALYTICS = "pref_key_analytics_switch"

        const val DEFAULT_CONDENSED_LIST = false
        const val DEFAULT_SORT_ORDER = PrefUtils.DATE_MODIFIED_DESCENDING
        const val DEFAULT_SORT_TAGS_ALPHA = false
        const val DEFAULT_THEME = 2
        const val DEFAULT_STYLE_INDEX = STYLE_DEFAULT
        const val DEFAULT_SUSTAINER_ICON = false
        const val DEFAULT_ANALYTICS = true

        private val KEYS = setOf(
            PrefUtils.PREF_CONDENSED_LIST,
            PrefUtils.PREF_SORT_ORDER,
            PrefUtils.PREF_SORT_TAGS_ALPHA,
            PrefUtils.PREF_THEME,
            PrefUtils.PREF_STYLE_INDEX,
            KEY_SUSTAINER_ICON,
            PrefUtils.PREF_FONT_SIZE,
            PrefUtils.PREF_DETECT_LINKS,
            KEY_ANALYTICS,
        )
    }
}
