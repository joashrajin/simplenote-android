package com.automattic.simplenote.compose

import android.app.Application
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.annotation.StyleRes
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Touch targets, semantics, colors and large text for the shared settings rows. Every tappable row must be at least
 * R.dimen.minimum_target tall, the same 48dp bar the *TouchTargetTest classes hold the XML views to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsComponentsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var actionClicks = 0
    private var valueClicks = 0
    private var destructiveClicks = 0
    private var checked by mutableStateOf(false)
    private var surface = Color.Unspecified
    private var primary = Color.Unspecified
    private var destructiveRed = Color.Unspecified

    private fun setRows(enabled: Boolean = true, @StyleRes style: Int = R.style.Style_Default) {
        composeRule.setContent {
            val themed = ContextThemeWrapper(LocalContext.current, style)
            CompositionLocalProvider(LocalContext provides themed) {
                SimplenoteTheme {
                    surface = MaterialTheme.colorScheme.surface
                    primary = MaterialTheme.colorScheme.primary
                    destructiveRed = colorResource(R.color.text_button_red)
                    Column {
                        SettingsCategoryHeader(title = "Account", modifier = Modifier.testTag(HEADER))
                        SettingsActionRow(
                            title = "Log out",
                            summary = "you@example.com",
                            onClick = { actionClicks++ },
                            modifier = Modifier.testTag(ACTION),
                            enabled = enabled,
                        )
                        SettingsValueRow(
                            title = "Sort order",
                            value = "Newest modified date",
                            onClick = { valueClicks++ },
                            modifier = Modifier.testTag(VALUE),
                            enabled = enabled,
                        )
                        SettingsSwitchRow(
                            title = "Share analytics",
                            checked = checked,
                            onCheckedChange = { checked = it },
                            modifier = Modifier.testTag(SWITCH),
                            enabled = enabled,
                        )
                        SettingsDestructiveRow(
                            title = "Delete account",
                            onClick = { destructiveClicks++ },
                            modifier = Modifier.testTag(DESTRUCTIVE),
                            enabled = enabled,
                        )
                        SettingsProgressRow(
                            title = "Import data",
                            summary = "Importing notes",
                            modifier = Modifier.testTag(PROGRESS),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun everyTappableRowIsAtLeastTheMinimumTouchTarget() {
        setRows()
        val minimum = minimumTarget()
        for (tag in listOf(ACTION, VALUE, SWITCH, DESTRUCTIVE, PROGRESS)) {
            val height = height(tag)
            assertTrue("$tag is $height tall, below the $minimum minimum", height >= minimum)
        }
    }

    @Test
    fun minimumTargetIs48dp() {
        assertEquals(48.dp, minimumTarget())
    }

    @Test
    fun actionValueAndDestructiveRowsAreButtonsThatClick() {
        setRows()
        for (tag in listOf(ACTION, VALUE, DESTRUCTIVE)) {
            composeRule.onNodeWithTag(tag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertHasClickAction()
                .assertIsEnabled()
                .performClick()
        }
        assertEquals(1, actionClicks)
        assertEquals(1, valueClicks)
        assertEquals(1, destructiveClicks)
    }

    @Test
    fun tappingAnywhereOnTheSwitchRowToggles() {
        setRows()
        composeRule.onNodeWithTag(SWITCH)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()
            .performClick()
            .assertIsOn()
        assertTrue(checked)
    }

    @Test
    fun disabledRowsIgnoreTaps() {
        setRows(enabled = false)
        for (tag in listOf(ACTION, VALUE, SWITCH, DESTRUCTIVE)) {
            composeRule.onNodeWithTag(tag).assertIsNotEnabled().performClick()
        }
        assertEquals(0, actionClicks + valueClicks + destructiveClicks)
        assertEquals(false, checked)
    }

    @Test
    fun aDisabledRowReadsOutItsReason() {
        composeRule.setContent {
            SimplenoteTheme {
                SettingsSwitchRow(
                    title = "Unlock with fingerprint",
                    summary = "Add a fingerprint first",
                    checked = false,
                    enabled = false,
                    onCheckedChange = {},
                    modifier = Modifier.testTag(SWITCH),
                )
            }
        }

        composeRule.onNodeWithTag(SWITCH)
            .assertTextEquals("Unlock with fingerprint", "Add a fingerprint first")
            .assertIsNotEnabled()
    }

    @Test
    fun aBlankSummaryIsNotDrawn() {
        composeRule.setContent {
            SimplenoteTheme {
                Column {
                    SettingsActionRow(title = "Plain", onClick = {}, modifier = Modifier.testTag(ACTION))
                    SettingsActionRow(
                        title = "Plain",
                        summary = "",
                        onClick = {},
                        modifier = Modifier.testTag(VALUE),
                    )
                }
            }
        }

        composeRule.onNodeWithTag(VALUE).assertTextEquals("Plain")
        assertEquals(height(ACTION), height(VALUE))
    }

    @Test
    fun theProgressRowIsReadOnceAsDisabled() {
        setRows()

        composeRule.onNodeWithTag(PROGRESS)
            .assertTextEquals("Import data", "Importing notes")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsNotEnabled()
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Test
    fun theRunningSummaryIsInThePrimaryColorAtFullStrength() {
        setRows()

        assertEquals(primary, color("Importing notes"))
    }

    @Test
    fun categoryHeaderIsAHeading() {
        setRows()
        composeRule.onNodeWithTag(HEADER).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    fun textIsReadableInTheDarkDefaultTheme() = assertReadable(R.style.Style_Default)

    @Test
    @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    fun textIsReadableInTheBlackTheme() = assertReadable(R.style.Style_Black)

    @Test
    fun textIsReadableInTheLightTheme() = assertReadable(R.style.Style_Default)

    @Test
    fun atDoubleFontSizeTextWrapsAndTheRowsGrow() {
        RuntimeEnvironment.setFontScale(2f)
        composeRule.setContent {
            SimplenoteTheme {
                SettingsActionRow(
                    title = "A title long enough that it has to wrap onto more lines",
                    summary = "And a summary that is longer still, so that it wraps as well",
                    onClick = {},
                    modifier = Modifier.testTag(ACTION),
                )
            }
        }

        val title = layout("A title long enough that it has to wrap onto more lines")
        val summary = layout("And a summary that is longer still, so that it wraps as well")
        for (text in listOf(title, summary)) {
            assertTrue(text.lineCount > 1)
            assertFalse(text.hasVisualOverflow)
        }
        val content = (title.size.height + summary.size.height).dp // mdpi: one pixel is one dp
        assertTrue(height(ACTION) >= content + 24.dp)
    }

    private fun assertReadable(@StyleRes style: Int) {
        setRows(style = style)

        for (text in listOf("Account", "Log out", "you@example.com", "Sort order", "Share analytics")) {
            val ratio = contrast(color(text), surface)
            assertTrue("$text has a contrast of $ratio", ratio >= 4.5f)
        }
        assertEquals(destructiveRed, color("Delete account"))
        assertTrue(contrast(destructiveRed, surface) >= 4.5f)
    }

    private fun contrast(first: Color, second: Color): Float {
        val light = maxOf(first.luminance(), second.luminance())
        val dark = minOf(first.luminance(), second.luminance())
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun color(text: String): Color = layout(text).layoutInput.style.color

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(results)
        return results.single()
    }

    private fun height(tag: String): Dp {
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        return bounds.bottom - bounds.top
    }

    private fun minimumTarget(): Dp {
        val resources = composeRule.activity.resources
        return (resources.getDimension(R.dimen.minimum_target) / resources.displayMetrics.density).dp
    }

    private companion object {
        const val HEADER = "header"
        const val ACTION = "action"
        const val VALUE = "value"
        const val SWITCH = "switch"
        const val DESTRUCTIVE = "destructive"
        const val PROGRESS = "progress"
    }
}
