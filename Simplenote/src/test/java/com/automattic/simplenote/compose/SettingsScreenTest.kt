package com.automattic.simplenote.compose

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.SettingsEvent
import com.automattic.simplenote.viewmodels.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Compose settings screen: section order, the summaries the XML rows showed, the rows hidden by
 * state, and the events and actions each row sends. Runs on API 35, so the values-v29 arrays apply,
 * as on most devices. The screen is tall enough that the LazyColumn composes every section.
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
    private var passcode by mutableStateOf(PASSCODE_OFF)

    private fun setScreen(
        uiState: SettingsUiState = SAMPLE_STATE,
        passcodeState: SettingsPasscodeState = PASSCODE_OFF,
    ) {
        state = uiState
        passcode = passcodeState
        composeRule.setContent {
            SimplenoteTheme {
                SettingsScreen(
                    uiState = state,
                    passcode = passcode,
                    appLanguage = APP_LANGUAGE,
                    onEvent = { events += it },
                    onAction = { actions += it },
                    onNavigateUp = { navigatedUp++ },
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

        passcode = PASSCODE_ON.copy(fingerprint = SettingsFingerprintRow.Available(isChecked = false))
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
        setScreen(passcodeState = PASSCODE_ON.copy(fingerprint = SettingsFingerprintRow.NoneEnrolled))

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
        setScreen(passcodeState = PASSCODE_ON.copy(fingerprint = SettingsFingerprintRow.Hidden))
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertDoesNotExist()

        // PasscodePreferenceFragmentCompat hid the row whenever the passcode was off.
        passcode = PASSCODE_ON.copy(isPasscodeEnabled = false)
        composeRule.onNodeWithTag(SettingsScreenTags.FINGERPRINT_UNLOCK).assertDoesNotExist()
        composeRule.onAllNodesWithText(string(R.string.passcode_fingerprint_unlock)).assertCountEquals(0)
    }

    @Test
    fun accountRowLogsOutWhenSignedInAndInWhenSignedOut() {
        setScreen(SAMPLE_STATE.copy(isSignedIn = true, accountEmail = "you@example.com"))
        assertSummary(SettingsScreenTags.AUTHENTICATE, R.string.log_out, "you@example.com")

        state = SAMPLE_STATE.copy(isSignedIn = false, accountEmail = null)
        composeRule.onNodeWithTag(SettingsScreenTags.AUTHENTICATE).assertTextEquals(string(R.string.log_in))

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
        composeRule.onNodeWithTag(SettingsScreenTags.IMPORT).assertTextEquals(string(R.string.import_setting))
        composeRule.onNodeWithTag(SettingsScreenTags.EXPORT).assertTextEquals(string(R.string.export_setting))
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
            .assertHasClickAction()
            .performClick()

        assertEquals(listOf<SettingsAction>(SettingsAction.CookiePolicyClicked), actions)
        assertEquals("https://automattic.com/cookies", SettingsAction.CookiePolicyClicked.URL)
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
    fun listEntryMatchesByEntryValue() {
        val entries = arrayOf("Small", "Normal")
        val values = arrayOf("14", "16")
        assertEquals("Normal", listEntry(entries, values, 16))
        assertNull(listEntry(entries, values, 12))
        assertNull(listEntry(arrayOf("Light"), arrayOf("0", "1"), 1))
    }

    private fun assertSummary(tag: String, @StringRes title: Int, summary: String) {
        composeRule.onNodeWithTag(tag).assertTextEquals(string(title), summary)
    }

    private fun string(@StringRes id: Int): String = composeRule.activity.getString(id)

    private companion object {
        const val APP_LANGUAGE = "Deutsch"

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
            fingerprint = SettingsFingerprintRow.Hidden,
        )

        val PASSCODE_ON = SettingsPasscodeState(
            isPasscodeEnabled = true,
            fingerprint = SettingsFingerprintRow.Available(isChecked = true),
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
