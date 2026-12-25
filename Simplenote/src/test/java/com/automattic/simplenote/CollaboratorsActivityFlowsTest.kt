package com.automattic.simplenote

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.viewmodels.AddCollaboratorViewModel
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Pins CollaboratorsActivity's wiring on top of the Hilt screenshot fakes: the missing-note guard, the add dialog
 * (which the fake always rejects as invalid) and the remove confirmation it hosts, and the toasts and finish its
 * events trigger. The composables themselves are covered in CollaboratorsComposablesTest.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class CollaboratorsActivityFlowsTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var controller: ActivityController<CollaboratorsActivity>? = null

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
    }

    @Test
    fun withoutANoteIdTheScreenFinishesImmediately() {
        val activity = Robolectric.buildActivity(CollaboratorsActivity::class.java).also { controller = it }
            .setup().get()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun rejectedCollaboratorShowsTheErrorUntilTheUserTypes() {
        launch()
        composeRule.onNodeWithContentDescription(text(R.string.add_collaborator)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("someone@example.com")

        node(R.string.accept).performClick()
        composeRule.waitForIdle()

        node(R.string.invalid_collaborator).assertIsDisplayed()
        node(R.string.accept).assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextInput("x")
        node(R.string.invalid_collaborator).assertDoesNotExist()

        node(R.string.cancel).performClick()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aStaleCloseDoesNotDismissADialogWithNothingInFlight() {
        val activity = launch()
        composeRule.onNodeWithContentDescription(text(R.string.add_collaborator)).performClick()

        composeRule.runOnUiThread { ViewModelProvider(activity)[AddCollaboratorViewModel::class.java].close() }
        composeRule.waitForIdle()

        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
    }

    @Test
    fun removeAsksFirstAndOnlyConfirmedRemovalsLeaveTheList() {
        launch()
        val expectedMessage = context.getString(R.string.remove_collaborator_message_with_email, FIRST_COLLABORATOR)

        removeButtonFor(0).performClick()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        node(R.string.cancel).performClick()
        composeRule.onNodeWithText(expectedMessage).assertDoesNotExist()
        composeRule.onNodeWithText(FIRST_COLLABORATOR).assertIsDisplayed()

        removeButtonFor(0).performClick()
        node(R.string.remove).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedMessage).assertDoesNotExist()
        composeRule.onNodeWithText(FIRST_COLLABORATOR).assertDoesNotExist()
    }

    @Test
    fun addDialogPreservesTypedEmailAndErrorAcrossActivityRecreation() {
        launch()
        composeRule.onNodeWithContentDescription(text(R.string.add_collaborator)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("someone@example.com")
        node(R.string.accept).performClick()
        composeRule.waitForIdle()

        node(R.string.invalid_collaborator).assertIsDisplayed()

        controller?.recreate()
        composeRule.waitForIdle()

        node(R.string.add_collaborator).assertIsDisplayed()
        composeRule.onNodeWithText("someone@example.com").assertIsDisplayed()
        node(R.string.invalid_collaborator).assertIsDisplayed()
    }

    @Test
    fun removeDialogPreservesSelectedEmailAcrossActivityRecreation() {
        launch()
        val expectedMessage = context.getString(R.string.remove_collaborator_message_with_email, FIRST_COLLABORATOR)

        removeButtonFor(0).performClick()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()

        controller?.recreate()
        composeRule.waitForIdle()

        node(R.string.remove_collaborator).assertIsDisplayed()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
    }

    @Test
    fun longPressesExplainTheirActionsInAToast() {
        val activity = launch()
        val viewModel = ViewModelProvider(activity)[CollaboratorsViewModel::class.java]

        viewModel.longClickAddCollaborator()
        idle()
        assertEquals(text(R.string.add_collaborator), ShadowToast.getTextOfLatestToast())

        viewModel.longClickRemoveCollaborator()
        idle()
        assertEquals(text(R.string.remove_collaborator), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun closeFinishesTheScreen() {
        val activity = launch()
        assertFalse(activity.isFinishing)

        composeRule.onNodeWithContentDescription(
            context.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
        ).performClick()

        assertTrue(activity.isFinishing)
    }

    private fun launch(): CollaboratorsActivity {
        val intent = Intent(context, CollaboratorsActivity::class.java)
            .putExtra(CollaboratorsActivity.NOTE_ID_ARG, ScreenshotCollaboratorsRepository.NOTE_WITH_COLLABORATORS)
        val activityController = Robolectric.buildActivity(CollaboratorsActivity::class.java, intent)
        controller = activityController
        val activity = activityController.setup().get()
        composeRule.waitForIdle()
        return activity
    }

    private fun removeButtonFor(index: Int) =
        composeRule.onAllNodesWithContentDescription(text(R.string.remove_collaborator))[index]

    private fun node(@StringRes res: Int) = composeRule.onNodeWithText(text(res))

    private fun text(@StringRes res: Int) = context.getString(res)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        val FIRST_COLLABORATOR = ScreenshotHarness.SAMPLE_COLLABORATORS.first()
    }
}
