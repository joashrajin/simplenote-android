package com.automattic.simplenote.compose

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsPasscodeState
import com.automattic.simplenote.viewmodels.SettingsUiState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

/**
 * The Compose settings screen: section order, the summaries the XML rows showed, the rows hidden by
 * state, and the events and actions each row sends. Runs on API 35, so the values-v29 arrays apply,
 * as on most devices. The window is tall enough to tap every row without scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h2400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<SettingsEvent>()
    private val actions = mutableListOf<SettingsAction>()
    private var navigatedUp = 0
    private var state by mutableStateOf(SAMPLE_STATE)
    private val snackbars = SnackbarHostState()

    private fun setScreen(
        uiState: SettingsUiState = SAMPLE_STATE,
        passcodeState: SettingsPasscodeState = PASSCODE_OFF,
    ) {
        state = uiState.copy(passcode = passcodeState)
        composeRule.setContent {
            SimplenoteTheme {
                SettingsScreen(
                    uiState = state,
                    appLanguage = APP_LANGUAGE,
                    onEvent = { events += it },
                    onAction = { actions += it },
                    onNavigateUp = { navigatedUp++ },
                    snackbarHostState = snackbars,
                )
            }
        }
    }

    @Test
    fun sectionsFollowPreferencesXmlOrder() {
        setScreen(passcodeState = PASSCODE_ON)
        val headings = listOf(
            R.string.notes,
            R.string.tags,
            R.string.appearance,
            R.string.editor,
            R.string.passcode_preference_title,
            R.string.account,
            R.string.privacy,
            R.string.more,
        )
        val tops = headings.map { id ->
            composeRule.onNodeWithText(string(id))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals(tops.sorted(), tops)

        val rowTops = ROW_ORDER.map { composeRule.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(rowTops.sorted(), rowTops)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun aRowFocusedByKeysStaysBetweenTheTopBarAndTheNavigationBar() {
        lateinit var focus: FocusManager
        lateinit var inputMode: InputModeManager
        composeRule.setContent {
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            SimplenoteTheme {
                SettingsScreen(SAMPLE_STATE, APP_LANGUAGE, onEvent = {}, onAction = {}, onNavigateUp = {})
            }
        }
        composeRule.runOnIdle {
            val bars = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAVIGATION_BAR))
                .build()
            val content = composeRule.activity.findViewById<ViewGroup>(android.R.id.content)
            ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), bars)
            inputMode.requestInputMode(InputMode.Keyboard)
        }

        moveFocusTo(SettingsScreenTags.WEBSITE, FocusDirection.Down) { focus }
        moveFocusTo(SettingsScreenTags.CONDENSED_LIST, FocusDirection.Up) { focus }
    }

    private fun moveFocusTo(tag: String, direction: FocusDirection, focus: () -> FocusManager) {
        val height = composeRule.onRoot().fetchSemanticsNode().size.height
        repeat(ROW_ORDER.size + 2) {
            composeRule.runOnIdle { focus().moveFocus(direction) }
            composeRule.waitForIdle()
            val row = composeRule.onNode(isFocused()).fetchSemanticsNode()
            val rowTag = row.config.getOrNull(SemanticsProperties.TestTag) ?: return@repeat
            val top = row.positionInRoot.y
            val bottom = top + row.size.height
            assert(top >= STATUS_BAR + TOP_BAR) { "$rowTag starts at $top, behind the top bar" }
            assert(bottom <= height - NAVIGATION_BAR) { "$rowTag ends at $bottom of $height, behind the bar" }
            if (rowTag == tag) return
        }
        fail("Focus never reached $tag")
    }

    @Test
    fun topBarShowsSettingsAndNavigatesUp() {
        setScreen()
        composeRule.onNodeWithText(string(R.string.settings)).assertExists()
        composeRule.onNodeWithContentDescription(
            string(androidx.appcompat.R.string.abc_action_bar_up_description)
        ).performClick()
        assertEquals(1, navigatedUp)
    }

    @Test
    fun switchesShowTheStateAndSendTheirEvents() {
        setScreen(SAMPLE_STATE.copy(condensedList = true, showSustainerIcon = true))

        composeRule.onNodeWithTag(SettingsScreenTags.CONDENSED_LIST).assertIsOn().performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.SORT_TAGS).assertIsOff().performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.SUSTAINER_ICON).assertIsOff().performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.DETECT_LINKS).assertIsOn().performClick()

        assertEquals(
            listOf(
                SettingsEvent.CondensedListChanged(false),
                SettingsEvent.SortTagsAlphabeticallyChanged(true),
                SettingsEvent.SustainerIconChanged(true),
                SettingsEvent.DetectLinksChanged(false),
            ),
            events,
        )
        assertEquals(emptyList<SettingsAction>(), actions)
    }

    @Test
    fun valueRowsShowTheCurrentChoiceAndSendTheirActions() {
        setScreen()

        assertSummary(SettingsScreenTags.SORT_ORDER, R.string.sort_order, string(R.string.sort_alphabetical))
        assertSummary(SettingsScreenTags.THEME, R.string.theme, string(R.string.theme_dark))
        assertSummary(SettingsScreenTags.STYLE, R.string.style, string(R.string.style_black))
        assertSummary(SettingsScreenTags.APP_LANGUAGE, R.string.app_language, APP_LANGUAGE)
        assertSummary(SettingsScreenTags.FONT_SIZE, R.string.font_size, string(R.string.font_size_large))

        for (tag in VALUE_ROWS) {
            composeRule.onNodeWithTag(tag).performClick()
        }
        assertEquals(
            listOf(
                SettingsAction.SortOrderClicked,
                SettingsAction.ThemeClicked,
                SettingsAction.StyleClicked,
                SettingsAction.AppLanguageClicked,
                SettingsAction.FontSizeClicked,
            ),
            actions,
        )
        assertEquals(emptyList<SettingsEvent>(), events)
    }

    @Test
    fun themeWithoutANameShowsTheSystemDefault() {
        // values-v29 lists a fourth theme value with no name; SafeThemeListPreference fell back to System default.
        setScreen(SAMPLE_STATE.copy(theme = 3))
        assertSummary(SettingsScreenTags.THEME, R.string.theme, string(R.string.theme_system))

        state = SAMPLE_STATE.copy(theme = 7)
        assertSummary(SettingsScreenTags.THEME, R.string.theme, string(R.string.theme_system))
    }

    @Test
    fun sortOrderAndFontSizeWithoutAnEntryShowNoSummary() {
        setScreen(SAMPLE_STATE.copy(sortOrder = 9, fontSize = 15))
        composeRule.onNodeWithTag(SettingsScreenTags.SORT_ORDER).assertTextEquals(string(R.string.sort_order))
        composeRule.onNodeWithTag(SettingsScreenTags.FONT_SIZE).assertTextEquals(string(R.string.font_size))
    }

    @Test
    fun sustainerIconRowOnlyShowsForFormerSustainers() {
        setScreen(SAMPLE_STATE.copy(showSustainerIcon = false))
        composeRule.onNodeWithTag(SettingsScreenTags.SUSTAINER_ICON).assertDoesNotExist()
        composeRule.onAllNodesWithText(string(R.string.sustainer_app_icon)).assertCountEquals(0)

        state = SAMPLE_STATE.copy(showSustainerIcon = true)
        composeRule.onNodeWithTag(SettingsScreenTags.SUSTAINER_ICON)
            .assert(hasText(string(R.string.sustainer_app_icon)))
    }

    @Test
    fun passcodeOffOffersToTurnItOnAndDisablesChangePasscode() {
        setScreen(passcodeState = PASSCODE_OFF)

        assertSummary(SettingsScreenTags.PASSCODE_TOGGLE, R.string.passcode_turn_on, string(R.string.passcode_summary))
        composeRule.onNodeWithTag(SettingsScreenTags.CHANGE_PASSCODE)
            .assertTextEquals(string(R.string.passcode_change_passcode))
            .assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertDoesNotExist()

        composeRule.onNodeWithTag(SettingsScreenTags.PASSCODE_TOGGLE).performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.CHANGE_PASSCODE).performClick()
        assertEquals(listOf<SettingsAction>(SettingsAction.PasscodeToggleClicked), actions)
    }

    @Test
    fun passcodeOnOffersToTurnItOffAndEnablesChangePasscode() {
        setScreen(passcodeState = PASSCODE_ON)

        assertSummary(SettingsScreenTags.PASSCODE_TOGGLE, R.string.passcode_turn_off, string(R.string.passcode_summary))
        composeRule.onNodeWithTag(SettingsScreenTags.CHANGE_PASSCODE).assertIsEnabled()

        composeRule.onNodeWithTag(SettingsScreenTags.PASSCODE_TOGGLE).performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.CHANGE_PASSCODE).performClick()
        assertEquals(
            listOf(SettingsAction.PasscodeToggleClicked, SettingsAction.ChangePasscodeClicked),
            actions,
        )
    }

    @Test
    fun availableFingerprintShowsItsStateAndSendsChanges() {
        setScreen(passcodeState = PASSCODE_ON)
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK)
            .assertTextEquals(string(R.string.passcode_fingerprint_unlock))
            .assertIsEnabled()
            .assertIsOn()
            .performClick()

        state = state.copy(passcode = PASSCODE_ON.copy(fingerprint = FingerprintRow.Available(isChecked = false)))
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertIsOff().performClick()

        assertEquals(
            listOf(
                SettingsAction.FingerprintUnlockChanged(false),
                SettingsAction.FingerprintUnlockChanged(true),
            ),
            actions,
        )
        assertEquals(emptyList<SettingsEvent>(), events)
    }

    @Test
    fun noEnrolledFingerprintShowsADisabledSwitchWithTheSummary() {
        setScreen(passcodeState = PASSCODE_ON.copy(fingerprint = FingerprintRow.NoneEnrolled))

        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK)
            .assertTextEquals(
                string(R.string.passcode_fingerprint_unlock),
                string(R.string.passcode_fingerprint_none_enrolled),
            )
            .assertIsNotEnabled()
            .assertIsOff()
            .performClick()
        assertEquals(emptyList<SettingsAction>(), actions)
    }

    @Test
    fun fingerprintRowIsHiddenWithoutBiometricsOrWithoutAPasscode() {
        setScreen(passcodeState = PASSCODE_ON.copy(fingerprint = FingerprintRow.Hidden))
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertDoesNotExist()

        // PasscodePreferenceFragmentCompat hid the row whenever the passcode was off.
        state = state.copy(passcode = PASSCODE_ON.copy(isPasscodeEnabled = false))
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertDoesNotExist()
        composeRule.onAllNodesWithText(string(R.string.passcode_fingerprint_unlock)).assertCountEquals(0)
    }

    @Test
    fun accountRowLogsOutWhenSignedInAndInWhenSignedOut() {
        setScreen(SAMPLE_STATE.copy(isSignedIn = true, accountEmail = "you@example.com"))
        assertSummary(SettingsScreenTags.AUTHENTICATE, R.string.log_out, "you@example.com")
        composeRule.onNodeWithTag(SettingsScreenTags.DELETE_ACCOUNT).assertExists()

        state = SAMPLE_STATE.copy(isSignedIn = false, accountEmail = null)
        composeRule.onNodeWithTag(SettingsScreenTags.AUTHENTICATE).assertTextEquals(string(R.string.log_in))
        composeRule.onNodeWithTag(SettingsScreenTags.DELETE_ACCOUNT).assertDoesNotExist()
        composeRule.onAllNodesWithText(string(R.string.delete_account)).assertCountEquals(0)

        // androidx hid an empty summary.
        state = SAMPLE_STATE.copy(isSignedIn = false, accountEmail = "")
        composeRule.onNodeWithTag(SettingsScreenTags.AUTHENTICATE).assertTextEquals(string(R.string.log_in))
    }

    @Test
    fun actionRowsSendTheirActions() {
        setScreen()
        for (tag in ACTION_ROWS) {
            composeRule.onNodeWithTag(tag).performClick()
        }
        assertEquals(
            listOf(
                SettingsAction.AuthenticateClicked,
                SettingsAction.ImportClicked,
                SettingsAction.ExportClicked,
                SettingsAction.DeleteAccountClicked,
                SettingsAction.AboutClicked,
                SettingsAction.HelpClicked,
                SettingsAction.SendLogsClicked,
                SettingsAction.WebsiteClicked,
            ),
            actions,
        )
        assertEquals(emptyList<SettingsEvent>(), events)
    }

    @Test
    fun accountAndMoreRowsShowTheXmlTitles() {
        setScreen()
        assertSummary(SettingsScreenTags.IMPORT, R.string.import_setting, string(R.string.import_setting_summary))
        assertSummary(SettingsScreenTags.EXPORT, R.string.export_setting, string(R.string.export_setting_summary))
        composeRule.onNodeWithTag(SettingsScreenTags.DELETE_ACCOUNT).assertTextEquals(string(R.string.delete_account))
        composeRule.onNodeWithTag(SettingsScreenTags.ABOUT).assertTextEquals(string(R.string.about))
        composeRule.onNodeWithTag(SettingsScreenTags.HELP).assertTextEquals(string(R.string.settings_item_get_help))
        composeRule.onNodeWithTag(SettingsScreenTags.SEND_LOGS).assertTextEquals(string(R.string.send_logs))
        composeRule.onNodeWithTag(SettingsScreenTags.WEBSITE).assertTextEquals(string(R.string.website))
    }

    @Test
    fun analyticsSwitchShowsTheStateAndSendsItsEvent() {
        setScreen(SAMPLE_STATE.copy(analyticsEnabled = true))
        composeRule.onNodeWithTag(SettingsScreenTags.ANALYTICS)
            .assertTextEquals(string(R.string.share_analytics))
            .assertIsOn()
            .performClick()

        state = SAMPLE_STATE.copy(analyticsEnabled = false)
        composeRule.onNodeWithTag(SettingsScreenTags.ANALYTICS).assertIsOff().performClick()

        assertEquals(
            listOf(SettingsEvent.AnalyticsChanged(false), SettingsEvent.AnalyticsChanged(true)),
            events,
        )
        assertEquals(emptyList<SettingsAction>(), actions)
    }

    @Test
    fun theWholeCookieRowOpensTheCookiePolicy() {
        setScreen()
        val summary = composeRule.activity.getString(R.string.share_analytics_summary, "", "")
        composeRule.onNodeWithTag(SettingsScreenTags.COOKIE_POLICY)
            .assertTextEquals(summary)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction()
            .performClick()

        assertEquals(listOf<SettingsAction>(SettingsAction.CookiePolicyClicked), actions)
        assertEquals("https://automattic.com/cookies", SettingsAction.CookiePolicyClicked.URL)
    }

    @Test
    fun theCookieRowIsOneTargetAlsoOnTheLinkWords() {
        setScreen()
        val row = composeRule.onNodeWithTag(SettingsScreenTags.COOKIE_POLICY)
        val node = row.fetchSemanticsNode()

        composeRule.onAllNodes(
            hasAnyAncestor(hasTestTag(SettingsScreenTags.COOKIE_POLICY)) and hasClickAction(),
            useUnmergedTree = true,
        ).assertCountEquals(0)
        val text = node.config[SemanticsProperties.Text].single()
        assertEquals(0, text.getLinkAnnotations(0, text.length).size)

        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val link = layouts.single().getBoundingBox(text.indexOf("Learn more") + 2)
        // The row's padding, at one pixel to the dp
        row.performTouchInput { click(link.center + Offset(16f, 12f)) }

        assertEquals(listOf<SettingsAction>(SettingsAction.CookiePolicyClicked), actions)
    }

    @Test
    fun cookiePolicySummaryStylesOnlyTheLinkText() {
        val link = SpanStyle(textDecoration = TextDecoration.Underline)
        val summary = cookiePolicySummary("Share data. %1${'$'}sLearn more%2${'$'}s", link)

        assertEquals("Share data. Learn more", summary.text)
        assertEquals(1, summary.spanStyles.size)
        val span = summary.spanStyles.single()
        assertEquals(link, span.item)
        assertEquals("Learn more", summary.text.substring(span.start, span.end))

        // A translation without both markers keeps its text and drops any marker left over.
        val unlinked = cookiePolicySummary("Share data. %1${'$'}sLearn more", link)
        assertEquals("Share data. Learn more", unlinked.text)
        assertEquals(0, unlinked.spanStyles.size)
    }

    @Test
    fun runningImportAndExportShowProgressAndCannotBeTapped() {
        setScreen(SAMPLE_STATE.copy(isImportRunning = true))
        assertSummary(SettingsScreenTags.IMPORT, R.string.import_setting, string(R.string.import_in_progress_summary))
        composeRule.onNodeWithTag(SettingsScreenTags.IMPORT).assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.EXPORT).assertIsEnabled()

        state = SAMPLE_STATE.copy(isExportRunning = true)
        assertSummary(SettingsScreenTags.EXPORT, R.string.export_setting, string(R.string.export_in_progress_summary))
        composeRule.onNodeWithTag(SettingsScreenTags.EXPORT).assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag(SettingsScreenTags.IMPORT).assertIsEnabled()

        assertEquals(emptyList<SettingsAction>(), actions)
    }

    @Test
    fun theListChoicesAreTheOnesOfTheXmlArrays() {
        setScreen()

        assertChoices(SortOrderChoices, R.array.array_sort_order, R.array.array_sort_order_values)
        // values-v29 adds a fourth theme value that has no name
        assertChoices(ThemeChoices, R.array.array_theme_names, R.array.array_theme_values)
        assertChoices(FontSizeChoices, R.array.array_font_size, R.array.array_font_size_values)
    }

    @Test
    fun beforeAnAppLockWasSeenThePasscodeIsOffAndLaterNullsChangeNothing() {
        val unseen = SettingsPasscodeState()
        assertEquals(PASSCODE_OFF, unseen)
        assertEquals(unseen, unseen.updatedWith(null, null))
        assertEquals(PASSCODE_ON, unseen.updatedWith(true, FingerprintRow.Available(isChecked = true)))
        assertEquals(PASSCODE_ON, PASSCODE_ON.updatedWith(null, null))
    }

    @Test
    @Config(qualifiers = "w800dp-h2400dp-large-mdpi")
    fun onALargeScreenTheRowsKeepToACentredColumn() {
        setScreen()

        val bounds = composeRule.onNodeWithTag(SettingsScreenTags.COLUMN).getUnclippedBoundsInRoot()
        assertEquals(560.dp, bounds.right - bounds.left)
        assertEquals(120.dp, bounds.left)
    }

    @Test
    fun onAPhoneTheRowsUseTheWholeWidth() {
        setScreen()

        val bounds = composeRule.onNodeWithTag(SettingsScreenTags.COLUMN).getUnclippedBoundsInRoot()
        assertEquals(360.dp, bounds.right - bounds.left)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-mdpi")
    fun inAShortWindowEveryRowExistsAndTheLastOneCanBeReached() {
        setScreen()

        for (tag in ROW_ORDER - SettingsScreenTags.FINGERPRINT_UNLOCK) {
            composeRule.onNodeWithTag(tag).assertExists()
        }
        composeRule.onNodeWithTag(SettingsScreenTags.WEBSITE)
            .assertIsNotDisplayed()
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf<SettingsAction>(SettingsAction.WebsiteClicked), actions)
    }

    @Test
    fun aMessageIsShownInTheSnackbarHost() {
        setScreen()

        composeRule.runOnIdle { MainScope().launch { snackbars.showSnackbar("3 notes imported") } }

        composeRule.onNodeWithText("3 notes imported").assertIsDisplayed()
    }

    private fun assertSummary(tag: String, @StringRes title: Int, summary: String) {
        composeRule.onNodeWithTag(tag).assertTextEquals(string(title), summary)
    }

    private fun assertChoices(choices: List<SettingsChoice>, @ArrayRes names: Int, @ArrayRes values: Int) {
        val resources = composeRule.activity.resources
        assertEquals(resources.getStringArray(names).toList(), choices.map { string(it.label) })
        assertEquals(resources.getStringArray(values).take(choices.size), choices.map { it.value.toString() })
    }

    private fun string(@StringRes id: Int): String = composeRule.activity.getString(id)

    private companion object {
        const val APP_LANGUAGE = "Deutsch"

        // In pixels, which mdpi makes the same as dp
        const val STATUS_BAR = 30
        const val TOP_BAR = 64
        const val NAVIGATION_BAR = 48

        val SAMPLE_STATE = SettingsUiState(
            condensedList = false,
            sortOrder = PrefUtils.ALPHABETICAL_ASCENDING,
            sortTagsAlphabetically = false,
            theme = 1,
            styleIndex = ThemeUtils.STYLE_BLACK,
            fontSize = 18,
            detectLinks = true,
            sustainerIcon = false,
            showSustainerIcon = true,
            analyticsEnabled = true,
            isSignedIn = true,
            accountEmail = "you@example.com",
        )

        val VALUE_ROWS = listOf(
            SettingsScreenTags.SORT_ORDER,
            SettingsScreenTags.THEME,
            SettingsScreenTags.STYLE,
            SettingsScreenTags.APP_LANGUAGE,
            SettingsScreenTags.FONT_SIZE,
        )

        val PASSCODE_OFF = SettingsPasscodeState(
            isPasscodeEnabled = false,
            fingerprint = FingerprintRow.Hidden,
        )

        val PASSCODE_ON = SettingsPasscodeState(
            isPasscodeEnabled = true,
            fingerprint = FingerprintRow.Available(isChecked = true),
        )

        val ACTION_ROWS = listOf(
            SettingsScreenTags.AUTHENTICATE,
            SettingsScreenTags.IMPORT,
            SettingsScreenTags.EXPORT,
            SettingsScreenTags.DELETE_ACCOUNT,
            SettingsScreenTags.ABOUT,
            SettingsScreenTags.HELP,
            SettingsScreenTags.SEND_LOGS,
            SettingsScreenTags.WEBSITE,
        )

        val ROW_ORDER = listOf(
            SettingsScreenTags.CONDENSED_LIST,
            SettingsScreenTags.SORT_ORDER,
            SettingsScreenTags.SORT_TAGS,
            SettingsScreenTags.THEME,
            SettingsScreenTags.STYLE,
            SettingsScreenTags.APP_LANGUAGE,
            SettingsScreenTags.SUSTAINER_ICON,
            SettingsScreenTags.FONT_SIZE,
            SettingsScreenTags.DETECT_LINKS,
            SettingsScreenTags.PASSCODE_TOGGLE,
            SettingsScreenTags.CHANGE_PASSCODE,
            SettingsScreenTags.FINGERPRINT_UNLOCK,
            SettingsScreenTags.AUTHENTICATE,
            SettingsScreenTags.IMPORT,
            SettingsScreenTags.EXPORT,
            SettingsScreenTags.DELETE_ACCOUNT,
            SettingsScreenTags.ANALYTICS,
            SettingsScreenTags.COOKIE_POLICY,
            SettingsScreenTags.ABOUT,
            SettingsScreenTags.HELP,
            SettingsScreenTags.SEND_LOGS,
            SettingsScreenTags.WEBSITE,
        )
    }
}
