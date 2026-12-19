package com.automattic.simplenote

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Pins TagsActivity's delete-tag flows on top of the Hilt screenshot fakes: zero-note tag deletion
 * shows the Undo snackbar without blocking subsequent interactions, and tagged-note deletion uses
 * the pluralized confirmation copy with Cancel/Delete actions.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class TagsActivityFlowsTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var controller: ActivityController<TagsActivity>? = null

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
    }

    @Test
    fun deleteTagShowsUndoSnackbarForZeroNoteTagAndPluralizedDialogWithCancelDeleteForTaggedTag() {
        launch()

        // Delete zero-note tag ("Work"): no confirmation dialog, Undo snackbar shown.
        composeRule.onNode(trashButtonForTag("Work")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.delete_tag)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.tag_deleted_message, "Work")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.undo)).assertIsDisplayed()

        // Try deleting tagged tag ("Recipes", 12 notes), dismissing with Cancel.
        val expectedMessage = context.resources.getQuantityString(
            R.plurals.confirm_delete_tag_notes,
            12,
            "Recipes",
            12,
        )
        composeRule.onNode(trashButtonForTag("Recipes")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.delete_tag)).assertIsDisplayed()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.confirm_delete_tag)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.no)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.yes)).assertDoesNotExist()

        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.delete_tag)).assertDoesNotExist()

        // Confirm deleting "Recipes" with Delete.
        composeRule.onNode(trashButtonForTag("Recipes")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.delete)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.delete_tag)).assertDoesNotExist()
    }

    private fun trashButtonForTag(tagName: String) =
        hasContentDescription(context.getString(R.string.delete_tag)) and hasAnyAncestor(hasText(tagName))

    private fun launch(): TagsActivity {
        val activityController = Robolectric.buildActivity(TagsActivity::class.java)
        controller = activityController
        val activity = activityController.setup().get()
        composeRule.waitForIdle()
        return activity
    }
}
