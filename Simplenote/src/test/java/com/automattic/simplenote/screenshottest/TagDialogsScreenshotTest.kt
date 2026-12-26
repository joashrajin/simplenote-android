package com.automattic.simplenote.screenshottest

import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.TagsActivity
import com.automattic.simplenote.viewmodels.AddTagViewModel
import com.automattic.simplenote.viewmodels.TagDialogEvent
import com.automattic.simplenote.viewmodels.TagDialogViewModel
import com.automattic.simplenote.viewmodels.TagsViewModel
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
 * Goldens for the Compose Material 3 AddTagDialog and RenameTagDialog hosted in [TagsActivity]
 * under [com.automattic.simplenote.compose.SimplenoteTheme].
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class TagDialogsScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun addTagLightDefault() = captureAddTag(
        style = AppStyle.DEFAULT,
        darkMode = false,
        initialInput = null,
        goldenName = "add_tag_dialog_light_default",
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun addTagDarkDefault() = captureAddTag(
        style = AppStyle.DEFAULT,
        darkMode = true,
        initialInput = null,
        goldenName = "add_tag_dialog_dark_default",
    )

    @Test
    fun addTagLightErrorSpaces() = captureAddTag(
        style = AppStyle.DEFAULT,
        darkMode = false,
        initialInput = "project plan",
        goldenName = "add_tag_dialog_light_error",
    )

    @Test
    fun renameTagLightDefault() = captureRenameTag(
        style = AppStyle.DEFAULT,
        darkMode = false,
        showConflict = false,
        goldenName = "rename_tag_dialog_light_default",
    )

    @Test
    fun renameTagConflictLightDefault() = captureRenameTag(
        style = AppStyle.DEFAULT,
        darkMode = false,
        showConflict = true,
        goldenName = "rename_tag_conflict_dialog_light_default",
    )

    private fun captureAddTag(
        style: AppStyle,
        darkMode: Boolean,
        initialInput: String?,
        goldenName: String,
    ) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, style, darkMode).use { scenario ->
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[TagsViewModel::class.java].clickAddTag()
            }
            ScreenshotHarness.settle()
            if (initialInput != null) {
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[AddTagViewModel::class.java].updateUiState(initialInput)
                }
                ScreenshotHarness.settle()
            }
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }

    private fun captureRenameTag(
        style: AppStyle,
        darkMode: Boolean,
        showConflict: Boolean,
        goldenName: String,
    ) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, style, darkMode).use { scenario ->
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[TagsViewModel::class.java]
                    .clickEditTag(ScreenshotHarness.SAMPLE_TAG_ITEMS.first())
            }
            ScreenshotHarness.settle()
            if (showConflict) {
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[TagDialogViewModel::class.java]
                    val field = TagDialogViewModel::class.java.getDeclaredField("_event").apply {
                        isAccessible = true
                    }
                    @Suppress("UNCHECKED_CAST")
                    (field.get(vm) as androidx.lifecycle.MutableLiveData<TagDialogEvent>)
                        .postValue(TagDialogEvent.ConflictEvent("Travel", "Recipes"))
                }
                ScreenshotHarness.settle()
            }
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }
}
