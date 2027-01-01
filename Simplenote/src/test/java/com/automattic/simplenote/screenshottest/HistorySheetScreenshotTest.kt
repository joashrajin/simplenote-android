package com.automattic.simplenote.screenshottest

import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.HistoryBottomSheetDialog
import com.automattic.simplenote.HistorySheetRobot
import com.automattic.simplenote.TagsActivity
import com.automattic.simplenote.holdSheetAnimations
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar
import java.util.TimeZone

/**
 * The history sheet over TagsActivity, with four older versions and the slider on the second, where Restore is enabled.
 * The time zone is pinned because DateTimeUtils formats in it.
 */
@OptIn(ExperimentalRoborazziApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class HistorySheetScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var defaultTimeZone: TimeZone

    @Before
    fun pinTimeZone() {
        holdSheetAnimations()
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun lightDefault() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "history_sheet_light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture(AppStyle.DEFAULT, darkMode = true, goldenName = "history_sheet_dark_default")

    @Test
    fun lightClassic() = capture(AppStyle.CLASSIC, darkMode = false, goldenName = "history_sheet_light_classic")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlack() = capture(AppStyle.BLACK, darkMode = true, goldenName = "history_sheet_dark_black")

    @Test
    fun lightBlack() = capture(AppStyle.BLACK, darkMode = false, goldenName = "history_sheet_light_black")

    @Test
    fun lightSepia() = capture(AppStyle.SEPIA, darkMode = false, goldenName = "history_sheet_light_sepia")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkMatrix() = capture(AppStyle.MATRIX, darkMode = true, goldenName = "history_sheet_dark_matrix")

    @Test
    fun lightDefaultNewestVersion() = capture(
        AppStyle.DEFAULT,
        darkMode = false,
        goldenName = "history_sheet_light_default_newest",
        position = 4,
    )

    @Test
    fun lightDefaultLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        capture(AppStyle.DEFAULT, darkMode = false, goldenName = "history_sheet_light_default_large_font")
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    fun lightDefaultLandscapeLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        capture(AppStyle.DEFAULT, darkMode = false, goldenName = "history_sheet_light_default_landscape_large_font")
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w360dp-h740dp-xhdpi")
    fun rightToLeft() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "history_sheet_light_default_rtl")

    @Test
    fun lightDefaultFocused() = capture(
        AppStyle.DEFAULT,
        darkMode = false,
        goldenName = "history_sheet_light_default_focused",
        keyboard = true,
    )

    @Test
    fun loading() = capture(
        AppStyle.DEFAULT,
        darkMode = false,
        goldenName = "history_sheet_light_default_loading",
        result = null,
    )

    @Test
    fun error() = capture(
        AppStyle.DEFAULT,
        darkMode = false,
        goldenName = "history_sheet_light_default_error",
        result = RevisionsResult.Failure,
    )

    private fun capture(
        style: AppStyle,
        darkMode: Boolean,
        goldenName: String,
        result: RevisionsResult? = versions(),
        position: Int = 1,
        keyboard: Boolean = false,
    ) {
        // Opened by touch, as from the menu, unless a keyboard then takes the slider
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ScreenshotHarness.launchSettled(TagsActivity::class.java, style, darkMode).use { scenario ->
            lateinit var sheet: HistoryBottomSheetDialog
            scenario.onActivity { activity ->
                sheet = HistoryBottomSheetDialog()
                sheet.show(activity.supportFragmentManager, version(5), noteVersion = 5)
                val gen = sheet.beginRevisionsRequest()
                result?.let { sheet.onRevisionsResult(gen, it) }
            }
            ScreenshotHarness.settle()
            if (result is RevisionsResult.Success) {
                scenario.onActivity {
                    val robot = HistorySheetRobot(sheet)
                    robot.moveTo(position)
                    if (keyboard) {
                        robot.focusSlider()
                    }
                }
                ScreenshotHarness.settle()
            }
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }

    private fun versions() = RevisionsResult.Success((1..4).map(::version))

    private fun version(day: Int): Note = Note("screenshot-history-note").apply {
        content = "Version $day"
        modificationDate = Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(2024, Calendar.FEBRUARY, day, 18, 45)
        }
    }
}
