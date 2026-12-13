package com.automattic.simplenote.utils

import android.app.Application
import android.graphics.Color
import android.view.View
import androidx.activity.ComponentActivity
import com.automattic.simplenote.AboutActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Edge to edge keeps transparent bars, but the navigation bar keeps the platform's contrast
 * enforcement, so three-button navigation gets the system scrim while gesture navigation, which
 * the platform never scrims, keeps its transparent bar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35])
class SystemBarEdgeToEdgeTest {
    @Test
    fun lightBarsKeepNavigationBarContrastEnforced() {
        val window = edgeToEdge(lightSystemBars = true).window

        assertTrue(window.isNavigationBarContrastEnforced)
        assertFalse(window.isStatusBarContrastEnforced)
        @Suppress("DEPRECATION")
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
    }

    @Test
    fun darkBarsKeepNavigationBarContrastEnforced() {
        val window = edgeToEdge(lightSystemBars = false).window

        assertTrue(window.isNavigationBarContrastEnforced)
        assertFalse(window.isStatusBarContrastEnforced)
        @Suppress("DEPRECATION")
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
    }

    @Test
    fun aboutScreenKeepsItsBlueUnderThreeButtonNavigation() {
        val window = Robolectric.buildActivity(AboutActivity::class.java).create().get().window

        assertFalse(window.isNavigationBarContrastEnforced)
        @Suppress("DEPRECATION")
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
    }

    @Test
    @Config(sdk = [28])
    fun edgeToEdgeBeforeContrastEnforcementApiStillLaysOutBehindTheBars() {
        val decorView = edgeToEdge(lightSystemBars = true).window.decorView

        @Suppress("DEPRECATION")
        val layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        @Suppress("DEPRECATION")
        assertEquals(layoutFlags, decorView.systemUiVisibility and layoutFlags)
    }

    private fun edgeToEdge(lightSystemBars: Boolean): ComponentActivity {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        SystemBarUtils.applyEdgeToEdge(activity, lightSystemBars)
        return activity
    }
}
