package com.automattic.simplenote.compose

import android.app.Application
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A sheet's ComposeView has no Surface around it. What takes its colour from the content colour, such as the ripple
 * of a row, would be black there, and could not be seen in the dark theme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "night")
class SheetColumnTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun whatIsInASheetTakesTheThemesTextColour() {
        var content = Color.Unspecified
        var onSurface = Color.Unspecified

        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SheetColumn {
                    content = LocalContentColor.current
                    onSurface = MaterialTheme.colorScheme.onSurface
                }
            }
        }
        compose.waitForIdle()

        assertEquals(onSurface, content)
    }
}
