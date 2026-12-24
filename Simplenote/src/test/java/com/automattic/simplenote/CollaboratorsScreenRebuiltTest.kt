package com.automattic.simplenote

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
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

/** What the Collaborators screen still shows once it is built again from its saved state. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class CollaboratorsScreenRebuiltTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val intent = Intent(context, CollaboratorsActivity::class.java)
        .putExtra(CollaboratorsActivity.NOTE_ID_ARG, ScreenshotCollaboratorsRepository.NOTE_WITH_COLLABORATORS)
    private lateinit var controller: ActivityController<CollaboratorsActivity>

    @Before
    fun open() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        controller = Robolectric.buildActivity(CollaboratorsActivity::class.java, intent).setup()
        composeRule.waitForIdle()
    }

    @After
    fun close() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun theTypedAddressIsBackAfterTheProcessIsKilled() {
        typeAddress()
        returnAfterKill()
        composeRule.onNode(hasSetTextAction() and hasText(ADDRESS)).assertIsDisplayed()
    }

    @Test
    fun theTypedAddressIsBackAfterARebuild() {
        typeAddress()
        controller.recreate()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction() and hasText(ADDRESS)).assertIsDisplayed()
    }

    @Test
    fun theQuestionBeforeRemovingIsBackAfterARebuild() {
        composeRule.onAllNodesWithContentDescription(context.getString(R.string.remove_collaborator))[0].performClick()
        composeRule.onNodeWithText(context.getString(R.string.remove_collaborator_message)).assertIsDisplayed()
        controller.recreate()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.remove_collaborator_message)).assertIsDisplayed()
    }

    @Test
    fun theListIsBackAfterTheProcessIsKilled() {
        returnAfterKill()
        composeRule.onNodeWithText(ScreenshotHarness.SAMPLE_COLLABORATORS.first()).assertIsDisplayed()
    }

    private fun typeAddress() {
        composeRule.onNodeWithContentDescription(context.getString(R.string.add_collaborator)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(ADDRESS)
        composeRule.waitForIdle()
    }

    private fun returnAfterKill() {
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state).destroy()
        val parcel = Parcel.obtain()
        parcel.writeBundle(state)
        val bytes = parcel.marshall()
        val restored = Parcel.obtain()
        restored.unmarshall(bytes, 0, bytes.size)
        restored.setDataPosition(0)
        controller = Robolectric.buildActivity(CollaboratorsActivity::class.java, intent)
            .setup(restored.readBundle(context.classLoader))
        composeRule.waitForIdle()
    }

    private companion object {
        const val ADDRESS = "someone@example.com"
    }
}
