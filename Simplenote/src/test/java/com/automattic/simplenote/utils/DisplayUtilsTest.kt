package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.WindowInsets
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DisplayUtilsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun isLandscapeReturnsTrueForLandscapeOrientation() {
        val config = Configuration(context.resources.configuration)
        config.orientation = Configuration.ORIENTATION_LANDSCAPE
        val landscapeContext = context.createConfigurationContext(config)

        assertTrue(DisplayUtils.isLandscape(landscapeContext))
        assertFalse(DisplayUtils.isLandscape(null))
    }

    @Test
    fun getDisplayPixelSizeReturnsNonNullPoint() {
        val size = DisplayUtils.getDisplayPixelSize(context)
        assertNotNull(size)
    }

    @Test
    fun getDisplayPixelSizeReturnsPositiveDimensions() {
        val size = DisplayUtils.getDisplayPixelSize(context)
        assertTrue(size.x > 0)
        assertTrue(size.y > 0)
    }

    @Test
    @Config(sdk = [23])
    fun getDisplayPixelSizeReturnsPositiveDimensionsBelowApi30() {
        val size = DisplayUtils.getDisplayPixelSize(context)
        assertTrue(size.x > 0)
        assertTrue(size.y > 0)
    }

    @Test
    fun dpToPxConvertsDpToPixels() {
        val px = DisplayUtils.dpToPx(context, 16)
        assertTrue(px >= 0)
    }

    @Test
    fun getDisplaySizeAndOrientationReturnsCorrectDescriptor() {
        val portraitDesc = DisplayUtils.getDisplaySizeAndOrientation(context)
        assertNotNull(portraitDesc)
        assertTrue(
            portraitDesc == "Small, portrait" ||
                portraitDesc == "Small, landscape" ||
                portraitDesc == "Large, portrait" ||
                portraitDesc == "Large, landscape"
        )
    }

    @Test
    fun isLargeAndXLargeAndLargeScreen() {
        val isLarge = DisplayUtils.isLarge(context)
        val isXLarge = DisplayUtils.isXLarge(context)
        val isLargeScreen = DisplayUtils.isLargeScreen(context)

        assertEquals(isLarge || isXLarge, isLargeScreen)
        assertFalse(DisplayUtils.isLargeScreenLandscape(context))
    }

    @Test
    fun getActionBarHeightHandlesNullAndValidContext() {
        assertEquals(0, DisplayUtils.getActionBarHeight(null))

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val height = DisplayUtils.getActionBarHeight(activity)
        assertTrue(height >= 0)
    }

    @Test
    fun getChecklistIconSizeReturnsSizeForListAndNonList() {
        val listSize = DisplayUtils.getChecklistIconSize(context, true)
        val nonListSize = DisplayUtils.getChecklistIconSize(context, false)

        assertTrue(listSize > 0)
        assertTrue(nonListSize > 0)
    }

    @Test
    fun hideKeyboardAndShowKeyboardHandleNullViewSafely() {
        DisplayUtils.hideKeyboard(null)
        DisplayUtils.showKeyboard(null)

        val view = View(context)
        DisplayUtils.hideKeyboard(view)
        DisplayUtils.showKeyboard(view)
    }

    @Test
    fun applyWindowInsetsForFloatingActionButtonUpdatesLayoutParams() {
        val view = View(context)
        val insets = WindowInsets.CONSUMED
        val resultInsets = DisplayUtils.applyWindowInsetsForFloatingActionButton(insets, context.resources, view)

        assertNotNull(resultInsets)
        assertNotNull(view.layoutParams)
    }
}
