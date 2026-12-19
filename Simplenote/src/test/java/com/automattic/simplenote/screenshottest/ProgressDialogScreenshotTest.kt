package com.automattic.simplenote.screenshottest

import com.automattic.simplenote.TagsActivity
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the indeterminate progress dialog (progressbar_dialog.xml inside a
 * MaterialAlertDialog), shown with a message over TagsActivity. Pinned so layout refactors of the
 * progress view are provably render-neutral. Proof matrix: {light, dark} x Default.
 */
@OptIn(ExperimentalRoborazziApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class ProgressDialogScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun lightDefault() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "progress_dialog_light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture(AppStyle.DEFAULT, darkMode = true, goldenName = "progress_dialog_dark_default")

    private fun capture(style: AppStyle, darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, style, darkMode).use { scenario ->
            scenario.onActivity { activity ->
                SimplenoteProgressDialogFragment.newInstance("Logging in")
                    .showNow(activity.supportFragmentManager, SimplenoteProgressDialogFragment.TAG)
            }
            ScreenshotHarness.settle()
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }
}
