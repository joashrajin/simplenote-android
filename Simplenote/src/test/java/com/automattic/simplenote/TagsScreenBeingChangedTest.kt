package com.automattic.simplenote

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.compose.TagsScreen
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotTagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.viewmodels.TagsViewModel
import com.simperium.client.Bucket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tag's row and its delete button are disabled while the tag is renamed or deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TagsScreenBeingChangedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun onlyTheRowsOfTagsBeingChangedAreDisabled() {
        val tagsBeingChanged = MutableStateFlow(setOf("work"))
        val repository = object : TagsRepository by ScreenshotTagsRepository() {
            override suspend fun allTags(sortAlphabetically: Boolean) = listOf(TagItem(tag("home"), 2), TagItem(tag("work"), 400))

            override fun tagsBeingChanged(): Flow<Set<String>> = tagsBeingChanged
        }
        val viewModel = TagsViewModel(repository, GetTagsUseCase(repository, ScreenshotCollaboratorsRepository()))
        viewModel.start()
        viewModel.startListeningTagChanges()

        composeRule.setContent { SimplenoteTheme { TagsScreen(viewModel) } }

        composeRule.onNodeWithText("home").assertIsEnabled()
        composeRule.onNodeWithText("work").assertIsNotEnabled()
        deleteButtons()[0].assertIsEnabled()
        deleteButtons()[1].assertIsNotEnabled()

        tagsBeingChanged.value = emptySet()

        composeRule.onNodeWithText("work").assertIsEnabled()
        deleteButtons()[1].assertIsEnabled()
    }

    private fun tag(name: String) = Tag(name).apply { bucket = mock<Bucket<Tag>>() }

    private fun deleteButtons() =
        composeRule.onAllNodesWithContentDescription(composeRule.activity.getString(R.string.delete_tag))
}
