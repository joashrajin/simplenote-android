package com.automattic.simplenote.screenshottest

import androidx.fragment.app.Fragment
import com.automattic.simplenote.ShareBottomSheetDialog
import com.automattic.simplenote.TagsActivity
import com.automattic.simplenote.models.Note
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
 * Goldens for the share bottom sheet (bottom_sheet_share.xml) shown over TagsActivity, pinned so
 * layout refactors of the sheet's root view are provably render-neutral. The fixture note is
 * unpublished, so the Publish row shows and Unpublish hides — the same visibility fork
 * NoteEditorFragment drives in the real flow. Proof matrix: {light, dark} x Default.
 */
@OptIn(ExperimentalRoborazziApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class ShareSheetScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun lightDefault() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "share_sheet_light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture(AppStyle.DEFAULT, darkMode = true, goldenName = "share_sheet_dark_default")

    private fun capture(style: AppStyle, darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, style, darkMode).use { scenario ->
            scenario.onActivity { activity ->
                val host = Fragment()
                activity.supportFragmentManager.beginTransaction().add(host, "screenshot-host").commitNow()
                ShareBottomSheetDialog(host, NoOpShareSheetListener)
                    .show(activity.supportFragmentManager, Note("screenshot-share-note"))
            }
            ScreenshotHarness.settle()
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }

    private object NoOpShareSheetListener : ShareBottomSheetDialog.ShareSheetListener {
        override fun onShareCollaborateClicked() {}
        override fun onShareDismissed() {}
        override fun onShareOtherClicked() {}
        override fun onSharePublishClicked() {}
        override fun onShareUnpublishClicked() {}
        override fun onWordPressPostClicked() {}
    }
}
