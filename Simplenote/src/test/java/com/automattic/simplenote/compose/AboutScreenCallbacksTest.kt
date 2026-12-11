package com.automattic.simplenote.compose

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AboutScreenCallbacksTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val links = mutableListOf<AboutLink>()
    private var closed = 0
    private var maximumSpeed = 0

    private fun show(versionInfo: String = "Version 1.2.3", year: Int = 2026) {
        composeRule.setContent {
            AboutScreen(
                versionInfo = versionInfo,
                year = year,
                onClose = { closed++ },
                onLinkClick = { links += it },
                onLogoMaximumSpeed = { maximumSpeed++ },
            )
        }
    }

    private fun str(id: Int, vararg args: Any) = application.getString(id, *args)

    private fun legal(id: Int) = str(id, "", "", "", "")

    @Test
    fun closeButtonInvokesOnClose() {
        show()

        composeRule.onNodeWithContentDescription(str(R.string.description_close)).performClick()

        assertEquals(1, closed)
        assertEquals(emptyList<AboutLink>(), links)
    }

    @Test
    fun eachRowReportsItsOwnLink() {
        show()
        val rows = listOf(
            R.string.blog to AboutLink.BLOG,
            R.string.twitter to AboutLink.TWITTER,
            R.string.about_help_title to AboutLink.HELP,
            R.string.rate_us to AboutLink.STORE,
            R.string.about_contribute_title to AboutLink.CONTRIBUTE,
            R.string.about_hiring_title to AboutLink.CAREERS,
        )

        rows.forEach { (title, _) ->
            composeRule.onNode(hasText(str(title)) and hasClickAction()).performScrollTo().performClick()
        }

        assertEquals(rows.map { it.second }, links)
    }

    @Test
    fun legalLinksReportPrivacyTermsAndCalifornia() {
        show()

        listOf(R.string.link_privacy, R.string.link_terms, R.string.link_california).forEach {
            composeRule.onNodeWithText(legal(it)).performScrollTo().performClick()
        }

        assertEquals(listOf(AboutLink.PRIVACY, AboutLink.TERMS, AboutLink.CALIFORNIA), links)
    }

    @Test
    fun rendersVersionInfoAppNameAndCopyrightYear() {
        show(versionInfo = "Version 9.9.9", year = 2031)

        composeRule.onNodeWithText("Version 9.9.9").assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.app_name)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.about_copyright, 2031)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun rendersEveryRowSubtitle() {
        show()

        listOf(
            R.string.simplenote_blog_url,
            R.string.about_twitter_handle,
            R.string.about_help_summary,
            R.string.about_play_store,
            R.string.about_contribute_subtitle,
            R.string.about_hiring,
        ).forEach { composeRule.onNodeWithText(str(it)).performScrollTo().assertIsDisplayed() }
    }

    @Test
    fun hasCloseSixRowsAndThreeLegalLinksAsClickTargets() {
        show()

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(10)
    }

    @Test
    fun holdingTheLogoToFullSpeedReportsMaximumSpeedOnce() {
        show()
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput { down(Offset(centerX, LOGO_CENTER_Y.toPx())) }
        composeRule.mainClock.advanceTimeBy(999)
        assertEquals(0, maximumSpeed)
        composeRule.mainClock.advanceTimeBy(1 + 700)
        assertEquals(0, maximumSpeed)
        composeRule.mainClock.advanceTimeBy(150)
        assertEquals(1, maximumSpeed)
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals(1, maximumSpeed)
        composeRule.onRoot().performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(1_000)

        assertEquals(1, maximumSpeed)
    }

    @Test
    fun maximumSpeedReportGoesToTheLatestCallbackNotTheOneFromWhenTheGestureStarted() {
        var latestReports = 0
        var callback by mutableStateOf<() -> Unit>({ maximumSpeed++ })
        composeRule.setContent {
            AboutScreen(
                versionInfo = "Version 1.2.3",
                year = 2026,
                onClose = {},
                onLinkClick = {},
                onLogoMaximumSpeed = callback,
            )
        }
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput { down(Offset(centerX, LOGO_CENTER_Y.toPx())) }
        composeRule.mainClock.advanceTimeBy(500)
        callback = { latestReports++ }
        composeRule.mainClock.advanceTimeBy(1_500)

        assertEquals(0, maximumSpeed)
        assertEquals(1, latestReports)
    }

    @Test
    fun releasingTheLogoBeforeTheHoldElapsesNeverReports() {
        show()
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput { down(Offset(centerX, LOGO_CENTER_Y.toPx())) }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onRoot().performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(3_000)

        assertEquals(0, maximumSpeed)
    }

    @Test
    fun draggingOffTheLogoCancelsTheSpin() {
        show()
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput {
            down(Offset(centerX, LOGO_CENTER_Y.toPx()))
            moveTo(Offset(centerX, LOGO_CENTER_Y.toPx() + 400.dp.toPx()))
        }
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.onRoot().performTouchInput { up() }

        assertEquals(0, maximumSpeed)
    }

    @Test
    @Config(qualifiers = "w411dp-h400dp-xxhdpi")
    fun scrollingTheScreenFromTheLogoCancelsTheSpin() {
        show()
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput {
            down(Offset(centerX, LOGO_CENTER_Y.toPx()))
            moveTo(Offset(centerX, LOGO_CENTER_Y.toPx() - 20.dp.toPx()))
        }
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.onRoot().performTouchInput { up() }

        assertEquals(0, maximumSpeed)
    }

    @Test
    fun logoCanSpinAgainAfterAnAbortedGesture() {
        show()
        composeRule.mainClock.autoAdvance = false

        composeRule.onRoot().performTouchInput { down(Offset(centerX, LOGO_CENTER_Y.toPx())) }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onRoot().performTouchInput { up() }
        composeRule.onRoot().performTouchInput { down(Offset(centerX, LOGO_CENTER_Y.toPx())) }
        composeRule.mainClock.advanceTimeBy(1_900)
        composeRule.onRoot().performTouchInput { up() }

        assertEquals(1, maximumSpeed)
    }

    private companion object {
        val LOGO_CENTER_Y = 100.dp
    }
}
