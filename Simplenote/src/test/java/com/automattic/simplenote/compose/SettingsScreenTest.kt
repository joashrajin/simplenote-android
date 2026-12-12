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
 * Part 1 of the Compose settings screen: section order, the summaries the XML rows showed, and the
 * events and actions each row sends. Runs on API 35, so the values-v29 arrays apply, as on most devices.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<SettingsEvent>()
    private val actions = mutableListOf<SettingsAction>()
    private var navigatedUp = 0
    private var state by mutableStateOf(SAMPLE_STATE)

    private fun setScreen(uiState: SettingsUiState = SAMPLE_STATE) {
        state = uiState
        composeRule.setContent {
            SimplenoteTheme {
                SettingsScreen(
                    uiState = state,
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
        setScreen()
        val headings = listOf(R.string.notes, R.string.tags, R.string.appearance, R.string.editor)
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
        )
    }
}
