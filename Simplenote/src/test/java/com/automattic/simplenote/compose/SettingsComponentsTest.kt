package com.automattic.simplenote.compose

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Touch targets and semantics for the shared settings rows. Every tappable row must be at least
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

    private fun setRows(enabled: Boolean = true) {
        composeRule.setContent {
            SimplenoteTheme {
                Column {
                    SettingsCategoryHeader(title = "Account", modifier = Modifier.testTag(HEADER))
                    SettingsActionRow(
                        title = "Log out",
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
                }
            }
        }
    }

    @Test
    fun everyTappableRowIsAtLeastTheMinimumTouchTarget() {
        setRows()
        val minimum = minimumTarget()
        for (tag in listOf(ACTION, VALUE, SWITCH, DESTRUCTIVE)) {
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            val height = bounds.bottom - bounds.top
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
    fun categoryHeaderIsAHeading() {
        setRows()
        composeRule.onNodeWithTag(HEADER).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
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
    }
}
