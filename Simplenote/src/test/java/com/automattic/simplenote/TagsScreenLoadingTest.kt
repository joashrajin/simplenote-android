package com.automattic.simplenote

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.compose.TagsScreen
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotTagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.viewmodels.TagsViewModel
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TagsScreenLoadingTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    // Counting the notes of each tag can take a while, and "No tags" meanwhile would look like lost tags.
    @Test
    fun untilTheTagsAreReadTheScreenDoesNotSayThereAreNone() {
        val tags = CompletableDeferred<List<TagItem>>()
        val repository = object : TagsRepository by ScreenshotTagsRepository() {
            override suspend fun allTags(sortAlphabetically: Boolean) = tags.await()
        }
        val viewModel = TagsViewModel(repository, GetTagsUseCase(repository, ScreenshotCollaboratorsRepository()))
        viewModel.start()
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent { SimplenoteTheme { TagsScreen(viewModel) } }

        composeRule.onNodeWithText(string(R.string.empty_tags)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.loading_tags)).assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.onNodeWithContentDescription(string(R.string.loading_tags)).assertExists()
        composeRule.onNodeWithText(string(R.string.empty_tags)).assertDoesNotExist()

        tags.complete(emptyList())
        composeRule.mainClock.autoAdvance = true

        composeRule.onNodeWithText(string(R.string.empty_tags)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.loading_tags)).assertDoesNotExist()
    }

    private fun string(id: Int) = composeRule.activity.getString(id)
}
