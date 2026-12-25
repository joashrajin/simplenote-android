package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Insets
import android.graphics.Rect
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
    fun getDisplayPixelSizeSubtractsNavigationBarAndCutoutInsets() {
        val bounds = Rect(0, 0, 1080, 2400)
        val windowInsets = WindowInsets.Builder()
            .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 120))
            .setInsetsIgnoringVisibility(WindowInsets.Type.displayCutout(), Insets.of(0, 60, 0, 0))
            .build()
        val windowManager = mock(WindowManager::class.java)
        `when`(windowManager.currentWindowMetrics).thenReturn(WindowMetrics(bounds, windowInsets, 1.0f))
        val mockContext = mock(Context::class.java)
        `when`(mockContext.getSystemService(Context.WINDOW_SERVICE)).thenReturn(windowManager)

        val size = DisplayUtils.getDisplayPixelSize(mockContext)

        assertEquals(1080, size.x)
        assertEquals(2220, size.y)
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
        assertFalse(DisplayUtils.isTwoPane(context))
    }

    @Test
    fun isTwoPaneReturnsFalseAt599dpInPortrait() {
        RuntimeEnvironment.setQualifiers("w599dp-h900dp-port")
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(DisplayUtils.isTwoPane(activity))
    }

    @Test
    fun isTwoPaneReturnsFalseAt599dpInLandscape() {
        RuntimeEnvironment.setQualifiers("w599dp-h400dp-land")
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(DisplayUtils.isTwoPane(activity))
    }

    @Test
    fun isTwoPaneReturnsTrueAt600dpInPortrait() {
        RuntimeEnvironment.setQualifiers("w600dp-h900dp-port")
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(DisplayUtils.isTwoPane(activity))
    }

    @Test
    fun isTwoPaneReturnsTrueAt600dpInLandscape() {
        RuntimeEnvironment.setQualifiers("w600dp-h400dp-land")
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(DisplayUtils.isTwoPane(activity))
    }

    @Test
    fun isTwoPaneEvaluatesNonActivityContextUsingScreenWidthDp() {
        val narrowPortrait = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                screenWidthDp = 599
                orientation = Configuration.ORIENTATION_PORTRAIT
            }
        )
        val narrowLandscape = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                screenWidthDp = 599
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
        )
        val widePortrait = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                screenWidthDp = 600
                orientation = Configuration.ORIENTATION_PORTRAIT
            }
        )
        val wideLandscape = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                screenWidthDp = 600
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
        )

        assertFalse(DisplayUtils.isTwoPane(narrowPortrait))
        assertFalse(DisplayUtils.isTwoPane(narrowLandscape))
        assertTrue(DisplayUtils.isTwoPane(widePortrait))
        assertTrue(DisplayUtils.isTwoPane(wideLandscape))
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
}
