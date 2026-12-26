package com.automattic.simplenote.compose

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.DeleteAccountUiState
import com.automattic.simplenote.viewmodels.SettingsDialog
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The settings dialogs: what each shows and sends, and that all of it stays in reach with large text. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsDialogsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** Events and actions in the order they were sent. */
    private val sent = mutableListOf<Any>()
    private var state by mutableStateOf(STATE)
    private var deleteAccount by mutableStateOf<DeleteAccountUiState>(DeleteAccountUiState.Idle)

    private fun setDialogs(
        openDialog: SettingsDialog? = null,
        delete: DeleteAccountUiState = DeleteAccountUiState.Idle,
        sortOrder: Int = STATE.sortOrder,
    ) {
        state = STATE.copy(openDialog = openDialog, sortOrder = sortOrder)
        deleteAccount = delete
        composeRule.setContent {
            SimplenoteTheme {
                SettingsDialogs(state, deleteAccount, onEvent = { sent += it }, onAction = { sent += it })
            }
        }
    }

    @Test
    fun nothingIsOpenByDefault() {
        setDialogs()

        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test
    fun aRetryThatFailsOpensANewOfflineDialog() =
        assertNewWindow(DeleteAccountUiState.Offline(1), DeleteAccountUiState.Offline(2))

    @Test
    fun aRetryThatFailsOpensANewErrorDialog() =
        assertNewWindow(DeleteAccountUiState.Error(1), DeleteAccountUiState.Error(2))

    private fun assertNewWindow(first: DeleteAccountUiState, second: DeleteAccountUiState) {
        setDialogs(delete = first)
        composeRule.waitForIdle()
        val before = ShadowDialog.getLatestDialog()

        deleteAccount = second
        composeRule.waitForIdle()

        val after = ShadowDialog.getLatestDialog()
        assertNotSame(before, after)
        assertFalse(before.isShowing)
        assertTrue(after.isShowing)
    }

    @Test
    fun theListDialogsShowTheirChoicesWithTheStoredOneSelected() {
        setDialogs(SettingsDialog.SORT_ORDER)
        assertChoices(SortOrderChoices, selected = R.string.sort_alphabetical)

        state = STATE.copy(openDialog = SettingsDialog.THEME)
        assertChoices(ThemeChoices, selected = R.string.theme_dark)

        state = STATE.copy(openDialog = SettingsDialog.FONT_SIZE)
        assertChoices(FontSizeChoices, selected = R.string.font_size_large)
    }

    @Test
    fun aStoredValueWithNoChoiceSelectsNothing() {
        setDialogs()
        state = STATE.copy(theme = 3, openDialog = SettingsDialog.THEME)

        for (choice in ThemeChoices) {
            composeRule.onNodeWithText(string(choice.label)).assertIsNotSelected()
        }
    }

    @Test
    fun aChoiceClosesTheDialogBeforeItIsSent() {
        setDialogs(SettingsDialog.THEME)
        composeRule.onNodeWithText(string(R.string.theme_light)).performClick()

        state = STATE.copy(openDialog = SettingsDialog.SORT_ORDER)
        composeRule.onNodeWithText(string(R.string.sort_oldest_created)).performClick()

        state = STATE.copy(openDialog = SettingsDialog.FONT_SIZE)
        // The same value again is still sent
        composeRule.onNodeWithText(string(R.string.font_size_large)).performClick()

        assertEquals(
            listOf(
                SettingsAction.DialogDismissed,
                SettingsEvent.ThemeChanged(0),
                SettingsAction.DialogDismissed,
                SettingsEvent.SortOrderChanged(PrefUtils.DATE_CREATED_ASCENDING),
                SettingsAction.DialogDismissed,
                SettingsEvent.FontSizeChanged(18),
            ),
            sent,
        )
    }

    @Test
    fun aListDialogHasOnlyCancel() {
        setDialogs(SettingsDialog.FONT_SIZE)

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(FontSizeChoices.size + 1)
        composeRule.onNodeWithText(string(R.string.cancel)).performClick()

        assertEquals(listOf<Any>(SettingsAction.DialogDismissed), sent)
    }

    @Test
    fun theUnsyncedNotesDialogSendsOneActionPerButton() {
        setDialogs(SettingsDialog.UNSYNCED_NOTES)
        composeRule.onNodeWithText(string(R.string.unsynced_notes)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.unsynced_notes_message)).assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.log_out_anyway)).performClick()
        composeRule.onNodeWithText(string(R.string.export_unsynced_notes)).performClick()
        composeRule.onNodeWithText(string(R.string.cancel)).performClick()

        assertEquals(
            listOf<Any>(
                SettingsAction.DialogDismissed,
                SettingsAction.LogOutAnywayClicked,
                SettingsAction.DialogDismissed,
                SettingsAction.ExportUnsyncedNotesClicked,
                SettingsAction.DialogDismissed,
            ),
            sent,
        )
    }

    @Test
    fun deletingAsksFirstAndNamesTheAccount() {
        setDialogs(delete = DeleteAccountUiState.Confirming(EMAIL))
        composeRule.onNodeWithText(string(R.string.delete_account_email_message, EMAIL)).assertIsDisplayed()

        button(R.string.delete_account).performClick()
        button(R.string.cancel).performClick()

        assertEquals(
            listOf<Any>(SettingsAction.DeleteAccountConfirmed, SettingsAction.DeleteAccountDismissed),
            sent,
        )
    }

    @Test
    fun whileTheRequestRunsThereIsNothingToTapAndBackKeepsItOpen() {
        setDialogs(delete = DeleteAccountUiState.Submitting)

        composeRule.onNodeWithText(string(R.string.requesting_message)).assertIsDisplayed()
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(0)
        composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        pressBack()

        composeRule.onNodeWithText(string(R.string.requesting_message)).assertIsDisplayed()
        assertEquals(emptyList<Any>(), sent)
    }

    @Test
    fun backDismissesTheOtherDeleteDialogs() {
        setDialogs(delete = DeleteAccountUiState.Offline())

        pressBack()

        assertEquals(listOf<Any>(SettingsAction.DeleteAccountDismissed), sent)
    }

    @Test
    fun offlineOffersRetryAndCancel() {
        setDialogs(delete = DeleteAccountUiState.Offline())
        composeRule.onNodeWithText(string(R.string.simperium_dialog_message_network)).assertIsDisplayed()

        button(R.string.retry).performClick()
        button(R.string.cancel).performClick()

        assertEquals(
            listOf<Any>(SettingsAction.DeleteAccountRetryClicked, SettingsAction.DeleteAccountDismissed),
            sent,
        )
    }

    @Test
    fun theErrorOffersRetryAndCancelAndTheSupportAddressIsALink() {
        setDialogs(delete = DeleteAccountUiState.Error())
        val message = composeRule.onNode(hasText(SUPPORT, substring = true)).fetchSemanticsNode()
        val text = message.config[SemanticsProperties.Text].single()

        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals("mailto:$SUPPORT", (link.item as LinkAnnotation.Url).url)
        assertEquals(SUPPORT, text.substring(link.start, link.end))
        assertTrue(text.text, "%" !in text.text && "<" !in text.text)

        val box = layout(message).getBoundingBox(link.start + 2)
        composeRule.onNode(hasText(SUPPORT, substring = true)).performTouchInput { click(box.center) }
        val opened = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals("mailto:$SUPPORT", opened.dataString)

        button(R.string.retry).performClick()
        button(R.string.cancel).performClick()
        assertEquals(
            listOf<Any>(SettingsAction.DeleteAccountRetryClicked, SettingsAction.DeleteAccountDismissed),
            sent,
        )
    }

    @Test
    fun successHasOnlyOk() {
        setDialogs(delete = DeleteAccountUiState.Success(EMAIL))
        composeRule.onNodeWithText(string(R.string.account_deletion_message, EMAIL)).assertIsDisplayed()

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        button(android.R.string.ok).performClick()

        assertEquals(listOf<Any>(SettingsAction.DeleteAccountDismissed), sent)
    }

    @Test
    fun theScreenShowsTheDialogsOfItsState() {
        composeRule.setContent {
            SimplenoteTheme {
                SettingsScreen(
                    uiState = STATE.copy(openDialog = SettingsDialog.SORT_ORDER),
                    appLanguage = "Deutsch",
                    onEvent = {},
                    onAction = {},
                    onNavigateUp = {},
                )
            }
        }

        composeRule.onAllNodes(isDialog()).assertCountEquals(1)
    }

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeTheUnsyncedDialogKeepsItsTextAndButtonsInReach() = assertInReach(
        SettingsDialog.UNSYNCED_NOTES,
        DeleteAccountUiState.Idle,
        R.string.log_out_anyway,
        R.string.export_unsynced_notes,
        R.string.cancel,
    )

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeTheConfirmationKeepsItsTextAndButtonsInReach() = assertInReach(
        null,
        DeleteAccountUiState.Confirming(EMAIL),
        R.string.delete_account,
        R.string.cancel,
    )

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeTheOfflineDialogKeepsItsTextAndButtonsInReach() =
        assertInReach(null, DeleteAccountUiState.Offline(), R.string.retry, R.string.cancel)

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeTheErrorKeepsItsTextAndButtonsInReach() =
        assertInReach(null, DeleteAccountUiState.Error(), R.string.retry, R.string.cancel)

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeSuccessKeepsItsTextAndButtonInReach() =
        assertInReach(null, DeleteAccountUiState.Success(EMAIL), android.R.string.ok)

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun atDoubleFontSizeEveryChoiceAndCancelAreInReach() {
        RuntimeEnvironment.setFontScale(2f)
        setDialogs(SettingsDialog.SORT_ORDER)

        scrollToTheEnd()

        val last = composeRule.onNodeWithText(string(R.string.sort_alphabetical_reverse))
        last.assertIsDisplayed()
        assertFullyShown(last.fetchSemanticsNode())
        assertButton(R.string.cancel)
    }

    @Test
    @Config(qualifiers = SHORT_LANDSCAPE)
    fun theSortDialogOpensWithTheSelectedChoiceInView() {
        setDialogs(SettingsDialog.SORT_ORDER, sortOrder = PrefUtils.ALPHABETICAL_DESCENDING)

        val selected = composeRule.onNodeWithText(string(R.string.sort_alphabetical_reverse))
        selected.assertIsDisplayed()
        assertFullyShown(selected.fetchSemanticsNode())
    }

    private fun assertInReach(dialog: SettingsDialog?, delete: DeleteAccountUiState, vararg buttons: Int) {
        RuntimeEnvironment.setFontScale(2f)
        setDialogs(dialog, delete)

        scrollToTheEnd()

        val viewport = composeRule.onNodeWithTag(SettingsDialogTags.TEXT).fetchSemanticsNode()
        val message = viewport.children.single()
        val line = layout(message).let { it.getLineBottom(0) - it.getLineTop(0) }
        assertTrue("Only ${viewport.size.height}px of text", viewport.size.height >= line)
        val messageBottom = message.positionInRoot.y + message.size.height
        val viewportBottom = viewport.positionInRoot.y + viewport.size.height
        assertTrue("Text ends at $messageBottom, below $viewportBottom", messageBottom <= viewportBottom + 1)
        buttons.forEach(::assertButton)
    }

    private fun scrollToTheEnd() {
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
        composeRule.waitForIdle()
    }

    private fun assertButton(@StringRes label: Int) {
        val button = button(label)
        button.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val node = button.fetchSemanticsNode()
        // mdpi: one pixel is one dp
        assertTrue("${string(label)} is ${node.size.height} tall", node.size.height >= 48)
        assertFullyShown(node)
    }

    private fun assertFullyShown(node: SemanticsNode) {
        assertEquals("Clipped", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        assertEquals("Clipped", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
    }

    private fun assertChoices(choices: List<SettingsChoice>, @StringRes selected: Int) {
        for (choice in choices) {
            val row = composeRule.onNodeWithText(string(choice.label))
            row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            if (choice.label == selected) row.assertIsSelected() else row.assertIsNotSelected()
        }
    }

    private fun button(@StringRes label: Int) = composeRule.onNode(hasText(string(label)) and hasClickAction())

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    private fun pressBack() {
        composeRule.onNode(isDialog()).assertExists()
        composeRule.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun string(@StringRes id: Int, vararg args: Any): String = composeRule.activity.getString(id, *args)

    private companion object {
        const val EMAIL = "you@example.com"
        const val SUPPORT = "support@simplenote.com"
        const val SHORT_LANDSCAPE = "w640dp-h320dp-land-mdpi"

        val STATE = SettingsUiState(
            condensedList = false,
            sortOrder = PrefUtils.ALPHABETICAL_ASCENDING,
            sortTagsAlphabetically = false,
            theme = 1,
            styleIndex = 0,
            fontSize = 18,
            detectLinks = true,
            sustainerIcon = false,
            showSustainerIcon = false,
            analyticsEnabled = true,
            isSignedIn = true,
            accountEmail = EMAIL,
        )
    }
}
