package com.automattic.simplenote

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SearchScopeChipContrastTest {
    private val styles = listOf(
        R.style.ThemeOverlay_Simplestyle_Style_Default,
        R.style.ThemeOverlay_Simplestyle_Style_Classic,
        R.style.ThemeOverlay_Simplestyle_Style_Black,
        R.style.ThemeOverlay_Simplestyle_Style_Matrix,
        R.style.ThemeOverlay_Simplestyle_Style_Mono,
        R.style.ThemeOverlay_Simplestyle_Style_Publication,
        R.style.ThemeOverlay_Simplestyle_Style_Sepia,
    )

    @Test
    @Config(qualifiers = "notnight")
    fun theSelectedPlaceChipIsReadableInEveryLightStyle() = assertReadable()

    @Test
    @Config(qualifiers = "night")
    fun theSelectedPlaceChipIsReadableInEveryDarkStyle() = assertReadable()

    private fun assertReadable() {
        for (style in styles) {
            // As ThemedAppCompatActivity themes a screen.
            val context = ContextThemeWrapper(
                ApplicationProvider.getApplicationContext<Application>(),
                R.style.Theme_Simplestyle,
            )
            context.theme.applyStyle(style, true)
            val chip = LayoutInflater.from(context)
                .inflate(R.layout.search_scope_chip, FrameLayout(context), false) as Chip
            val surface = MaterialColors.getColor(context, R.attr.colorSurface, "SearchScopeChipContrastTest")
            val background = ColorUtils.compositeColors(chip.chipBackgroundColor!!.defaultColor, surface)

            val contrast = ColorUtils.calculateContrast(chip.currentTextColor, background)

            assertTrue("${context.resources.getResourceEntryName(style)}: $contrast", contrast >= 4.5)
        }
    }
}
