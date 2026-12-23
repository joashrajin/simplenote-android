package com.automattic.simplenote

import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.viewmodels.AddTagViewModel
import com.automattic.simplenote.viewmodels.TagsViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The add-tag FAB opens the Compose AddTagDialog, and only a confirmed save reloads the tag list. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class TagsActivityAddTagResultTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    @Test
    fun onlyAConfirmedAddTagSaveReloadsTheTags() {
        val controller = Robolectric.buildActivity(TagsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val tagsViewModel = ViewModelProvider(activity)[TagsViewModel::class.java]
            val addTagViewModel = ViewModelProvider(activity)[AddTagViewModel::class.java]
            var emissions = 0
            tagsViewModel.uiState.observe(activity) { emissions++ }
            idle()
            val baseline = emissions

            tagsViewModel.clickAddTag()
            idle()
            assertNull(shadowOf(activity).nextStartedActivityForResult)

            addTagViewModel.close()
            idle()
            assertEquals(baseline, emissions)

            tagsViewModel.clickAddTag()
            idle()
            addTagViewModel.updateUiState("new-tag")
            addTagViewModel.saveTag()
            idle()
            assertEquals(baseline + 1, emissions)
        } finally {
            controller.pause().stop().destroy()
            idle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
