package com.automattic.simplenote

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.StyleOverlayUtils
import com.automattic.simplenote.utils.SystemBarUtils
import com.automattic.simplenote.utils.ThemeUtils

/**
 * Abstract class to apply theme based on [PrefUtils.PREF_STYLE_INDEX]
 * to any [AppCompatActivity] that extends it.
 */
abstract class ThemedAppCompatActivity :
    AppCompatActivity(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    @StyleRes
    private var styleOverlay: Int = 0
    private var nightMode: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeUtils.setTheme(this)
        super.onCreate(savedInstanceState)
        setTheme(R.style.Theme_Simplestyle)
        nightMode = ThemeUtils.getNightMode(this)
        styleOverlay = StyleOverlayUtils.getStyleOverlay(this)
        applyStyleOverlay()
        SystemBarUtils.applyEdgeToEdge(this)
        PreferenceManager.getDefaultSharedPreferences(this).registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStart() {
        super.onStart()
        applyStyleOverlay()
    }

    override fun onResume() {
        super.onResume()
        DisplayUtils.disableScreenshotsIfLocked(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyStyleOverlay()
    }

    override fun onRestart() {
        super.onRestart()
        if (isThemeOutdated()) {
            restart()
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val isThemeKey = key == PrefUtils.PREF_THEME || key == PrefUtils.PREF_STYLE_INDEX
        // A screen that is not in front finds out in onRestart.
        if (isThemeKey && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && isThemeOutdated()) {
            restart()
        }
    }

    // A preference can be written without changing what shows: the first visit to Settings saves the Theme default.
    private fun isThemeOutdated() =
        ThemeUtils.getNightMode(this) != nightMode || StyleOverlayUtils.getStyleOverlay(this) != styleOverlay

    /**
     * Rebuilds the screen from a new intent after a theme or style change. This is not [recreate], which AppCompat also
     * calls on stopped screens, where [Intent.FLAG_ACTIVITY_CLEAR_TOP] would close the screens above them.
     */
    protected open fun restart() {
        // The alternate icon disables the note list's own component, so it starts by the launcher's.
        val target = if (this is NotesActivity) IntentUtils.maybeAliasedIntent(this) else Intent(this, javaClass)
        val intent = target.apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            this@ThemedAppCompatActivity.intent.extras?.let { putExtras(it) }
        }
        val options = ActivityOptionsCompat.makeCustomAnimation(
            this,
            android.R.anim.fade_in,
            android.R.anim.fade_out,
        ).toBundle()
        startActivity(intent, options)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        PreferenceManager.getDefaultSharedPreferences(this).unregisterOnSharedPreferenceChangeListener(this)
    }

    private fun applyStyleOverlay() {
        if (styleOverlay == 0) {
            return
        }

        val activityTheme = theme
        activityTheme.applyStyle(styleOverlay, true)

        val decorTheme = window.decorView.context.theme
        if (decorTheme !== activityTheme) {
            decorTheme.applyStyle(styleOverlay, true)
        }

        val backgroundValue = TypedValue()
        if (!activityTheme.resolveAttribute(android.R.attr.windowBackground, backgroundValue, true)) {
            return
        }

        val background: Drawable? = when {
            backgroundValue.resourceId != 0 ->
                ResourcesCompat.getDrawable(resources, backgroundValue.resourceId, activityTheme)
            backgroundValue.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT ->
                ColorDrawable(backgroundValue.data)
            else -> null
        }

        if (background != null) {
            window.setBackgroundDrawable(background)
        }
    }
}
