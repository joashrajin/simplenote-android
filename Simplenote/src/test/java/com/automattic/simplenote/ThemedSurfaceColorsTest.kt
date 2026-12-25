package com.automattic.simplenote

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [31, 35])
class ThemedSurfaceColorsTest {
    @Test
    @Config(qualifiers = "w400dp-h900dp-notnight-mdpi")
    fun drawerIsOneColorInTheLightStyles() {
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Default, 0xFFFFFFFF)
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Matrix, 0xFFFFFFFF)
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Sepia, 0xFFFDF9F2)
    }

    @Test
    @Config(qualifiers = "w400dp-h900dp-night-mdpi")
    fun drawerIsOneColorInTheDarkStyles() {
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Default, 0xFF2A2C2E)
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Black, 0xFF121416)
        assertDrawer(R.style.ThemeOverlay_Simplestyle_Style_Sepia, 0xFF23211F)
    }

    @Test
    @Config(qualifiers = "notnight-mdpi")
    fun switchesKeepTheirColorsInTheLightStyles() {
        LIGHT_ACCENTS.forEach { (style, accent) -> assertSwitch(style, LIGHT_THUMB_OFF, accent, Color.BLACK) }
    }

    @Test
    @Config(qualifiers = "night-mdpi")
    fun switchesKeepTheirColorsInTheDarkStyles() {
        DARK_ACCENTS.forEach { (style, accent) -> assertSwitch(style, DARK_THUMB_OFF, accent, Color.WHITE) }
    }

    private fun activity(style: Int): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        controller.get().theme.applyStyle(style, true)
        return controller.setup().get()
    }

    private fun assertDrawer(style: Int, expected: Long) {
        val activity = activity(style)
        activity.setContentView(R.layout.activity_notes)
        val menu = activity.findViewById<View>(R.id.navigation_view)
        val drawer = menu.parent as View
        layOut(drawer, 320, 800)
        val bitmap = draw(drawer)
        val x = drawer.width - 2

        assertEquals("menu of $style", hex(expected.toInt()), hex(bitmap.getPixel(x, menu.top + 2)))
        assertEquals("below the menu of $style", hex(expected.toInt()), hex(bitmap.getPixel(x, drawer.height - 2)))
    }

    private fun assertSwitch(style: Int, thumbOff: Int, accent: Long, foreground: Int) {
        val activity = activity(style)
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val switch = LayoutInflater.from(activity)
            .inflate(androidx.preference.R.layout.preference_widget_switch_compat, parent, false) as SwitchCompat
        parent.addView(switch)

        listOf(false, true).forEach { checked ->
            switch.isChecked = checked
            switch.jumpDrawablesToCurrentState()
            layOut(switch, 100, 48)
            draw(switch)
            val thumb = center(switch.thumbDrawable)
            val track = center(switch.trackDrawable)
            val expectedThumb = if (checked) accent.toInt() else thumbOff
            val expectedTrack = if (checked) accent.toInt() else foreground
            val label = "style $style checked $checked"

            assertNear("thumb, $label", expectedThumb, thumb)
            // The track is translucent: only its hue is compared.
            assertNear("track, $label", expectedTrack, track or OPAQUE)
        }
    }

    // Drawn alone, so that neither part of the switch covers the other.
    private fun center(drawable: Drawable): Int {
        val bounds = drawable.bounds
        val bitmap = Bitmap.createBitmap(bounds.right, bounds.bottom, Bitmap.Config.ARGB_8888)
        drawable.draw(Canvas(bitmap))
        return bitmap.getPixel(bounds.centerX(), bounds.centerY())
    }

    private fun layOut(view: View, width: Int, height: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(view.left, view.top, view.left + width, view.top + height)
    }

    private fun draw(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    // Bitmaps shade a tint, and round translucent colors, by a few levels.
    private fun assertNear(label: String, expected: Int, actual: Int) {
        val far = listOf(24, 16, 8, 0).any { abs((expected shr it and 0xFF) - (actual shr it and 0xFF)) > 8 }
        assertFalse("$label: expected ${hex(expected)} but was ${hex(actual)}", far)
    }

    private fun hex(color: Int) = Integer.toHexString(color)

    private companion object {
        val OPAQUE = 0xFF000000.toInt()
        val LIGHT_THUMB_OFF = 0xFFF5F5F5.toInt()
        val DARK_THUMB_OFF = 0xFFBDBDBD.toInt()
        val LIGHT_ACCENTS = mapOf(
            R.style.ThemeOverlay_Simplestyle_Style_Default to 0xFF3361CC,
            R.style.ThemeOverlay_Simplestyle_Style_Classic to 0xFF2271B1,
            R.style.ThemeOverlay_Simplestyle_Style_Sepia to 0xFFB26200,
        )
        val DARK_ACCENTS = mapOf(
            R.style.ThemeOverlay_Simplestyle_Style_Default to 0xFF84A4F0,
            R.style.ThemeOverlay_Simplestyle_Style_Black to 0xFFFFFFFF,
            R.style.ThemeOverlay_Simplestyle_Style_Sepia to 0xFFFAA754,
        )
    }
}
