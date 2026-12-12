package com.automattic.simplenote.compose

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.viewmodels.TagsViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class TagsScreenTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val state = MutableLiveData<TagsViewModel.UiState>()
    private val viewModel: TagsViewModel = mock {
        on { uiState } doReturn state
    }

    private val recipes = TagItem(tag("recipes", "Recipes"), 12)
    private val work = TagItem(tag("work", "Work"), 0)

    private fun tag(key: String, name: String) = Tag(key).apply { this.name = name }

    private fun show() {
        composeRule.setContent { SimplenoteTheme { TagsScreen(viewModel) } }
    }

    @Test
    fun nullStateShowsEmptyTagsView() {
        show()
        composeRule.onNodeWithText("No tags").assertIsDisplayed()
    }

    @Test
    fun emptyListWithoutQueryShowsNoTags() {
        state.value = TagsViewModel.UiState(emptyList())
        show()
        composeRule.onNodeWithText("No tags").assertIsDisplayed()
        composeRule.onNodeWithText("No tags found").assertDoesNotExist()
    }

    @Test
    fun emptyListWithQueryShowsSearchEmptyView() {
        state.value = TagsViewModel.UiState(emptyList(), searchQuery = "zzz")
        show()
        composeRule.onNodeWithText("No tags found").assertIsDisplayed()
    }

    @Test
    fun rendersTagNamesAndOnlyPositiveCounts() {
        state.value = TagsViewModel.UiState(listOf(recipes, work))
        show()
        composeRule.onNodeWithText("Recipes").assertIsDisplayed()
        composeRule.onNodeWithText("Work").assertIsDisplayed()
        composeRule.onNodeWithText("12").assertIsDisplayed()
        composeRule.onNodeWithText("0").assertDoesNotExist()
        composeRule.onAllNodesWithContentDescription("Delete Tag").assertCountEquals(2)
    }

    @Test
    fun titleShownInitially() {
        show()
        composeRule.onNodeWithText("Edit Tags").assertIsDisplayed()
    }

    @Test
    fun tagRowClickEditsTag() {
        state.value = TagsViewModel.UiState(listOf(recipes, work))
        show()
        composeRule.onNodeWithText("Work").performClick()
        verify(viewModel).clickEditTag(work)
    }

    @Test
    fun deleteIconClickDeletesTag() {
        state.value = TagsViewModel.UiState(listOf(recipes))
        show()
        composeRule.onNodeWithContentDescription("Delete Tag").performClick()
        verify(viewModel).clickDeleteTag(recipes)
        verify(viewModel, never()).clickEditTag(any())
    }

    @Test
    fun deleteIconLongClickLongDeletesTag() {
        state.value = TagsViewModel.UiState(listOf(recipes))
        show()
        composeRule.onNodeWithContentDescription("Delete Tag").performTouchInput { longClick() }
        verify(viewModel).longClickDeleteTag(recipes)
        verify(viewModel, never()).clickDeleteTag(any())
    }

    @Test
    fun fabClickAddsTag() {
        show()
        composeRule.onNodeWithContentDescription("Add Tag").performClick()
        verify(viewModel).clickAddTag()
    }

    @Test
    fun fabLongClickTriggersLongAdd() {
        show()
        composeRule.onNodeWithContentDescription("Add Tag").performTouchInput { longClick() }
        verify(viewModel).longClickAddTag()
        verify(viewModel, never()).clickAddTag()
    }

    @Test
    fun navigateBackClosesWhenSearchCollapsed() {
        show()
        composeRule.onNodeWithContentDescription("Navigate up").performClick()
        verify(viewModel).close()
    }

    @Test
    fun searchExpandShowsFieldAndHidesTitleAndSearchIcon() {
        show()
        composeRule.onNodeWithContentDescription("Search Tags").performClick()
        composeRule.onNodeWithText("Search tags").assertIsDisplayed()
        composeRule.onNodeWithText("Edit Tags").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Search Tags").assertDoesNotExist()
    }

    @Test
    fun typingInSearchForwardsQuery() {
        show()
        composeRule.onNodeWithContentDescription("Search Tags").performClick()
        composeRule.onNodeWithText("Search tags").performTextInput("rec")
        verify(viewModel).search("rec")
    }

    @Test
    fun clearButtonResetsQueryToEmpty() {
        show()
        composeRule.onNodeWithContentDescription("Search Tags").performClick()
        composeRule.onNodeWithText("Search tags").performTextInput("rec")
        composeRule.onNodeWithContentDescription("Clear query").performClick()
        verify(viewModel).search("")
        composeRule.onNodeWithContentDescription("Clear query").assertDoesNotExist()
    }

    @Test
    fun navigateBackWhileSearchingCollapsesInsteadOfClosing() {
        show()
        composeRule.onNodeWithContentDescription("Search Tags").performClick()
        composeRule.onNodeWithContentDescription("Navigate up").performClick()
        verify(viewModel).closeSearch()
        verify(viewModel, never()).close()
        composeRule.onNodeWithText("Edit Tags").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Search Tags").assertIsDisplayed()
    }

    @Test
    fun emptyListWithBlankQueryStillShowsSearchEmptyView() {
        state.value = TagsViewModel.UiState(emptyList(), searchQuery = "")
        show()
        composeRule.onNodeWithText("No tags found").assertIsDisplayed()
        composeRule.onNodeWithText("No tags").assertDoesNotExist()
    }

    @Test
    fun uiStateUpdateSwapsListForEmptyView() {
        state.value = TagsViewModel.UiState(listOf(recipes))
        show()
        composeRule.onNodeWithText("Recipes").assertIsDisplayed()
        composeRule.runOnIdle { state.value = TagsViewModel.UiState(emptyList()) }
        composeRule.onNodeWithText("Recipes").assertDoesNotExist()
        composeRule.onNodeWithText("No tags").assertIsDisplayed()
    }

    @Test
    fun systemBackWhileSearchingCollapsesSearch() {
        val dispatcher = OnBackPressedDispatcher()
        val owner = object : OnBackPressedDispatcherOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val onBackPressedDispatcher = dispatcher
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                SimplenoteTheme { TagsScreen(viewModel) }
            }
        }
        composeRule.onNodeWithContentDescription("Search Tags").performClick()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        verify(viewModel).closeSearch()
        verify(viewModel, never()).close()
        composeRule.onNodeWithText("Edit Tags").assertIsDisplayed()
    }

    @Test
    fun searchUpdateScrollsListBackToTop() {
        val many = (0 until 40).map { TagItem(tag("k$it", "Tag %02d".format(it)), 1) }
        state.value = TagsViewModel.UiState(many)
        show()
        composeRule.onNodeWithText("Tag 00").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(35)
        composeRule.onNodeWithText("Tag 00").assertDoesNotExist()
        composeRule.runOnIdle { state.value = TagsViewModel.UiState(many, searchUpdate = true) }
        composeRule.onNodeWithText("Tag 00").assertIsDisplayed()
    }

    @Test
    fun nonSearchUpdateKeepsScrollPosition() {
        val many = (0 until 40).map { TagItem(tag("k$it", "Tag %02d".format(it)), 1) }
        state.value = TagsViewModel.UiState(many)
        show()
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(35)
        composeRule.runOnIdle { state.value = TagsViewModel.UiState(many, searchUpdate = false) }
        composeRule.onNodeWithText("Tag 00").assertDoesNotExist()
    }

    @Test
    fun deleteDialogShowsStringsAndRoutesButtons() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            SimplenoteTheme { DeleteTagDialog(onConfirm = { confirmed++ }, onDismiss = { dismissed++ }) }
        }
        composeRule.onNodeWithText("Delete Tag").assertIsDisplayed()
        composeRule.onNodeWithText("Are you sure you want to delete this tag?").assertIsDisplayed()
        composeRule.onNodeWithText("Yes").performClick()
        composeRule.onNodeWithText("No").performClick()
        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }
}
