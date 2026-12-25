package com.automattic.simplenote.utils

import android.app.Activity
import android.content.Context
import android.content.res.Configuration.UI_MODE_NIGHT_MASK
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.automattic.simplenote.R
import kotlin.math.min

object ThemeUtils {
    const val STYLE_BLACK = 2
    const val STYLE_CLASSIC = 1
    const val STYLE_DEFAULT = 0
    const val STYLE_MONO = 4
    const val STYLE_PUBLICATION = 5
    const val STYLE_MATRIX = 3
    const val STYLE_SEPIA = 6

    @JvmField
    val STYLE_ARRAY = intArrayOf(
        STYLE_DEFAULT,
        STYLE_CLASSIC,
        STYLE_BLACK,
        STYLE_MATRIX,
        STYLE_MONO,
        STYLE_PUBLICATION,
        STYLE_SEPIA,
    )

    private const val PREFERENCES_URI_AUTHORITY = "preferences"
    private const val URI_SEGMENT_THEME = "theme"
    private const val THEME_DARK = 1
    private const val THEME_LIGHT = 0
    private const val THEME_SYSTEM = 3

    @JvmStatic
    fun setTheme(activity: Activity) {
        // if we have a data uri that sets the theme let's do it here
        val data = activity.intent.data
        if (data != null && data.authority == PREFERENCES_URI_AUTHORITY) {
            val segments = data.pathSegments
            // check if we have reached /preferences/theme
            if (segments.isNotEmpty() && segments[0] == URI_SEGMENT_THEME) {
                // activate the theme preference
                val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
                preferences.edit {
                    putBoolean(PrefUtils.PREF_THEME_MODIFIED, true)
                }
            }
        }

        applyNightMode(activity)
    }

    /** Sets the night mode the Theme setting asks for, for every screen attached from now on. */
    @JvmStatic
    fun applyNightMode(context: Context) = AppCompatDelegate.setDefaultNightMode(getNightMode(context))

    /** The night mode the Theme setting asks for. Settings that mean the same, or none, give the same one. */
    @JvmStatic
    fun getNightMode(context: Context): Int =
        when (PrefUtils.getIntPref(context, PrefUtils.PREF_THEME, THEME_SYSTEM)) {
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }

    @JvmStatic
    fun isLightTheme(context: Context): Boolean =
        (context.resources.configuration.uiMode and UI_MODE_NIGHT_MASK) != UI_MODE_NIGHT_YES

    /*
     * returns the optimal pixel width to use for the menu drawer based on:
     * http://www.google.com/design/spec/layout/structure.html#structure-side-nav
     * http://www.google.com/design/spec/patterns/navigation-drawer.html
     * http://android-developers.blogspot.co.uk/2014/10/material-design-on-android-checklist.html
     * https://medium.com/sebs-top-tips/material-navigation-drawer-sizing-558aea1ad266
     */
    @JvmStatic
    fun getOptimalDrawerWidth(context: Context): Int {
        val displaySize = DisplayUtils.getDisplayPixelSize(context)
        val appBarHeight = DisplayUtils.getActionBarHeight(context)
        val drawerWidth = min(displaySize.x, displaySize.y) - appBarHeight
        val maxDp = if (DisplayUtils.isXLarge(context)) 400 else 320
        val maxPx = DisplayUtils.dpToPx(context, maxDp)
        return min(drawerWidth, maxPx)
    }

    @JvmStatic
    fun getThemeTextColorId(context: Context?): Int {
        if (context == null) {
            return 0
        }

        return getResourceIdFromAttribute(context, R.attr.colorOnSurface)
    }

    @JvmStatic
    fun getColorFromAttribute(context: Context, @AttrRes attribute: Int): Int =
        context.getColor(getColorResourceFromAttribute(context, attribute))

    @JvmStatic
    fun getColorResourceFromAttribute(context: Context, @AttrRes attribute: Int): Int =
        getResourceIdFromAttribute(context, attribute)

    private fun getResourceIdFromAttribute(context: Context, @AttrRes attribute: Int): Int {
        val attributes = context.obtainStyledAttributes(intArrayOf(attribute))
        var failure: Throwable? = null
        try {
            return attributes.getResourceId(0, android.R.color.black)
        } catch (exception: RuntimeException) {
            failure = exception
            throw exception
        } catch (error: Error) {
            failure = error
            throw error
        } finally {
            try {
                attributes.recycle()
            } catch (recycleFailure: RuntimeException) {
                if (failure != null) {
                    failure.addSuppressed(recycleFailure)
                } else {
                    throw recycleFailure
                }
            } catch (recycleFailure: Error) {
                if (failure != null) {
                    failure.addSuppressed(recycleFailure)
                } else {
                    throw recycleFailure
                }
            }
        }
    }

    @JvmStatic
    fun getCssFromStyle(context: Context): String {
        val isLight = isLightTheme(context)

        return when (PrefUtils.getStyleIndexSelected(context)) {
            STYLE_BLACK -> if (isLight) "light_black.css" else "dark_black.css"
            STYLE_CLASSIC -> if (isLight) "light_classic.css" else "dark_classic.css"
            STYLE_MATRIX -> if (isLight) "light_matrix.css" else "dark_matrix.css"
            STYLE_MONO -> if (isLight) "light_mono.css" else "dark_mono.css"
            STYLE_PUBLICATION -> if (isLight) "light_publication.css" else "dark_publication.css"
            STYLE_SEPIA -> if (isLight) "light_sepia.css" else "dark_sepia.css"
            else -> if (isLight) "light_default.css" else "dark_default.css"
        }
    }

    @JvmStatic
    fun getStyle(context: Context): Int =
        when (PrefUtils.getStyleIndexSelected(context)) {
            STYLE_BLACK -> R.style.Style_Black
            STYLE_CLASSIC -> R.style.Style_Classic
            STYLE_MATRIX -> R.style.Style_Matrix
            STYLE_MONO -> R.style.Style_Mono
            STYLE_PUBLICATION -> R.style.Style_Publication
            STYLE_SEPIA -> R.style.Style_Sepia
            else -> R.style.Style_Default
        }
}
