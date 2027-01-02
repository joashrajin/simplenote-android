package com.automattic.simplenote.compose

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.automattic.simplenote.R
import com.automattic.simplenote.ShortcutDialogFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortcutDialogTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val phoneContext: Context
        get() = contextWithConfig(Configuration.SCREENLAYOUT_SIZE_NORMAL, Configuration.ORIENTATION_PORTRAIT)

    private val tabletLandscapeContext: Context
        get() = contextWithConfig(Configuration.SCREENLAYOUT_SIZE_LARGE, Configuration.ORIENTATION_LANDSCAPE)

    @Test
    fun shortcutGroupsMatchDialogLabelsOneToOne() {
        var mode by mutableStateOf(ShortcutDialogFragment.Mode.LIST)
        composeRule.setContent {
            SimplenoteTheme {
                ShortcutDialog(mode = mode, onDismiss = {})
            }
        }

        assertDialogLabelsMatchGroup(
            phoneContext,
            ShortcutDialogFragment.Mode.LIST,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, false, false),
        ) { mode = it }
        assertDialogLabelsMatchGroup(
            phoneContext,
            ShortcutDialogFragment.Mode.EDITOR_EDIT,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, false),
        ) { mode = it }
        assertDialogLabelsMatchGroup(
            phoneContext,
            ShortcutDialogFragment.Mode.EDITOR_PREVIEW,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, true),
        ) { mode = it }
        assertDialogLabelsMatchGroup(
            tabletLandscapeContext,
            ShortcutDialogFragment.Mode.ALL,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(tabletLandscapeContext, false, false),
        ) { mode = it }
    }

    @Test
    fun listModeShowsNewNoteAndSearch() {
        show(ShortcutDialogFragment.Mode.LIST)

        assertLabels(
            R.string.item_action_note_new,
            R.string.item_action_open_search,
        )
    }

    @Test
    fun editorEditModeShowsEditorShortcuts() {
        show(ShortcutDialogFragment.Mode.EDITOR_EDIT)

        assertLabels(
            R.string.item_action_undo,
            R.string.item_action_redo,
            R.string.item_action_toggle_checklist,
            R.string.item_action_toggle_preview,
            R.string.item_action_find_in_note,
            R.string.item_action_show_information,
            R.string.item_action_show_history,
            R.string.item_action_show_share,
        )
    }

    @Test
    fun editorPreviewModeShowsPreviewShortcuts() {
        show(ShortcutDialogFragment.Mode.EDITOR_PREVIEW)

        assertLabels(
            R.string.item_action_toggle_preview,
            R.string.item_action_find_in_note,
            R.string.item_action_show_information,
            R.string.item_action_show_history,
            R.string.item_action_show_share,
        )
    }

    @Test
    fun allModeShowsEveryShortcut() {
        show(ShortcutDialogFragment.Mode.ALL)

        assertLabels(
            R.string.item_action_note_new,
            R.string.item_action_open_search,
            R.string.item_action_undo,
            R.string.item_action_redo,
            R.string.item_action_toggle_checklist,
            R.string.item_action_toggle_preview,
            R.string.item_action_toggle_list,
            R.string.item_action_find_in_note,
            R.string.item_action_show_information,
            R.string.item_action_show_history,
            R.string.item_action_show_share,
        )
    }

    @Test
    fun okDismissesTheDialog() {
        var dismissed = false
        composeRule.setContent {
            SimplenoteTheme {
                ShortcutDialog(mode = ShortcutDialogFragment.Mode.LIST, onDismiss = { dismissed = true })
            }
        }

        composeRule.onNodeWithTag(ShortcutDialogTags.OK).performClick()

        assertTrue(dismissed)
    }

    @Test
    fun largeFontKeepsEveryShortcutReachable() {
        RuntimeEnvironment.setFontScale(2f)
        show(ShortcutDialogFragment.Mode.ALL)

        composeRule.onNodeWithTag(ShortcutDialogTags.LIST).assert(hasScrollAction())
        composeRule.onNodeWithText(string(R.string.item_action_show_share))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(ShortcutDialogTags.OK).assertIsDisplayed()
    }

    private fun show(mode: ShortcutDialogFragment.Mode) {
        composeRule.setContent {
            SimplenoteTheme {
                ShortcutDialog(mode = mode, onDismiss = {})
            }
        }
    }

    private fun assertLabels(vararg labels: Int) {
        composeRule.onNodeWithText(string(R.string.action)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(ShortcutDialogTags.ROW).assertCountEquals(labels.size)
        labels.forEach { label ->
            composeRule.onNodeWithText(string(label)).assertIsDisplayed()
        }
    }

    private fun assertDialogLabelsMatchGroup(
        context: Context,
        mode: ShortcutDialogFragment.Mode,
        group: android.view.KeyboardShortcutGroup,
        setMode: (ShortcutDialogFragment.Mode) -> Unit,
    ) {
        setMode(mode)
        composeRule.waitForIdle()
        val dialogLabels = ShortcutDialogFragment.getShortcuts(mode).map { context.getString(it.labelRes) }
        dialogLabels.forEach { label ->
            composeRule.onNode(hasText(label)).assertIsDisplayed()
        }
        assertEquals(dialogLabels, group.items.map { it.label.toString() })
    }

    private fun string(id: Int) = composeRule.activity.getString(id)

    private fun contextWithConfig(screenLayoutSize: Int, orientation: Int): Context {
        val base = RuntimeEnvironment.getApplication()
        val config = Configuration(base.resources.configuration).apply {
            this.screenLayout = (this.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or screenLayoutSize
            this.orientation = orientation
        }
        return base.createConfigurationContext(config)
    }
}
