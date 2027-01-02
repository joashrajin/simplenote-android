package com.automattic.simplenote.compose

import android.app.Application
import android.content.ComponentName
import android.content.DialogInterface
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.DeleteAccountUiState
import com.automattic.simplenote.viewmodels.SettingsDialog
import com.automattic.simplenote.viewmodels.SettingsUiState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.wordpress.passcodelock.PasscodeUnlockActivity

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DestructiveDialogStylingTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun lightThemeResolvesWcagAaErrorTokenAndMeetsContrastOnAllLightSurfaces() {
        assertErrorColorAcrossStyles(
            expectedError = Color(0xFFB32D2E),
            expectedOnError = Color.White,
            extraSurfaces = listOf(
                Color(0xFFDCDCDE), // sn_surface_container_high (Compose AlertDialog)
                Color(0xFFFFFFFF), // background_light
                Color(0xFFFDF9F2), // background_light_sepia
            ),
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    fun darkThemeResolvesWcagAaErrorTokenAndMeetsContrastOnAllDarkSurfaces() {
        assertErrorColorAcrossStyles(
            expectedError = Color(0xFFFFABAF),
            expectedOnError = Color(0xFF101517),
            extraSurfaces = listOf(
                Color(0xFF3A3C3E), // background_dark_16 (Compose AlertDialog)
                Color(0xFF3D3F41), // background_dark_24 (View AlertDialog)
                Color(0xFF42403E), // background_dark_sepia_24 (View Sepia AlertDialog)
                Color(0xFF000000), // Black surface
            ),
        )
    }

    @Test
    fun unsyncedNotesDialogPlacesSafeActionsBeforeRedDestructiveLogout() {
        var errorColor = Color.Unspecified
        var primaryColor = Color.Unspecified
        composeRule.setContent {
            val themed = ContextThemeWrapper(LocalContext.current, R.style.Style_Default)
            CompositionLocalProvider(LocalContext provides themed) {
                SimplenoteTheme {
                    errorColor = MaterialTheme.colorScheme.error
                    primaryColor = MaterialTheme.colorScheme.primary
                    SettingsDialogs(
                        uiState = BASE_STATE.copy(openDialog = SettingsDialog.UNSYNCED_NOTES),
                        deleteAccount = DeleteAccountUiState.Idle,
                        onEvent = {},
                        onAction = {},
                    )
                }
            }
        }

        val cancelBounds = composeRule.onNodeWithTag(SettingsDialogTags.DISMISS).getUnclippedBoundsInRoot()
        val exportBounds = composeRule.onNodeWithTag(SettingsDialogTags.NEUTRAL).getUnclippedBoundsInRoot()
        val logOutBounds = composeRule.onNodeWithTag(SettingsDialogTags.CONFIRM).getUnclippedBoundsInRoot()

        assertTrue(
            "Cancel ($cancelBounds) should appear before Log out anyway ($logOutBounds)",
            cancelBounds.top < logOutBounds.top ||
                (cancelBounds.top == logOutBounds.top && cancelBounds.left < logOutBounds.left),
        )
        assertTrue(
            "Export unsynced notes ($exportBounds) should appear before Log out anyway ($logOutBounds)",
            exportBounds.top < logOutBounds.top ||
                (exportBounds.top == logOutBounds.top && exportBounds.left < logOutBounds.left),
        )
        assertEquals(errorColor, textColor(string(R.string.log_out_anyway)))
        assertEquals(primaryColor, textColor(string(R.string.cancel)))
        assertEquals(primaryColor, textColor(string(R.string.export_unsynced_notes)))
    }

    @Test
    fun deleteTagDialogStylesConfirmButtonWithThemeErrorAndKeepsDismissNeutral() {
        var errorColor = Color.Unspecified
        var primaryColor = Color.Unspecified
        composeRule.setContent {
            val themed = ContextThemeWrapper(LocalContext.current, R.style.Style_Default)
            CompositionLocalProvider(LocalContext provides themed) {
                SimplenoteTheme {
                    errorColor = MaterialTheme.colorScheme.error
                    primaryColor = MaterialTheme.colorScheme.primary
                    DeleteTagDialog(onConfirm = {}, onDismiss = {})
                }
            }
        }

        assertEquals(errorColor, textColor(string(R.string.yes)))
        assertEquals(primaryColor, textColor(string(R.string.no)))
    }

    @Test
    fun removeCollaboratorDialogStylesConfirmButtonWithThemeErrorAndKeepsCancelNeutral() {
        var errorColor = Color.Unspecified
        var primaryColor = Color.Unspecified
        composeRule.setContent {
            val themed = ContextThemeWrapper(LocalContext.current, R.style.Style_Default)
            CompositionLocalProvider(LocalContext provides themed) {
                SimplenoteTheme {
                    errorColor = MaterialTheme.colorScheme.error
                    primaryColor = MaterialTheme.colorScheme.primary
                    RemoveCollaboratorDialog(
                        collaborator = "friend@example.com",
                        onConfirm = {},
                        onDismiss = {},
                    )
                }
            }
        }

        assertEquals(errorColor, textColor(string(R.string.remove)))
        assertEquals(primaryColor, textColor(string(R.string.cancel)))
    }

    @Test
    fun passcodeDestructiveDialogKeepsCancelReadableInLightMode() {
        assertPasscodeDestructiveDialogButtons(
            expectedPositive = Color(0xFFB32D2E),
            expectedNegative = Color(0xFF3361CC),
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    fun passcodeDestructiveDialogKeepsCancelReadableInDarkMode() {
        assertPasscodeDestructiveDialogButtons(
            expectedPositive = Color(0xFFFFABAF),
            expectedNegative = Color(0xFF84A4F0),
        )
    }

    private fun assertPasscodeDestructiveDialogButtons(
        expectedPositive: Color,
        expectedNegative: Color,
    ) {
        // Read from the manifest, so that the test follows the theme the passcode screen really has.
        val activity = composeRule.activity
        val passcodeTheme = activity.packageManager
            .getActivityInfo(ComponentName(activity, PasscodeUnlockActivity::class.java), 0)
            .themeResource
        val themed = ContextThemeWrapper(activity, passcodeTheme)
        val dialog = MaterialAlertDialogBuilder(themed, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
            .setTitle(R.string.passcode_log_out_to_reset)
            .setMessage(R.string.passcode_log_out_to_reset_message)
            .setPositiveButton(R.string.log_out, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        try {
            val positiveColor = dialog.getButton(DialogInterface.BUTTON_POSITIVE).currentTextColor
            val negativeColor = dialog.getButton(DialogInterface.BUTTON_NEGATIVE).currentTextColor
            assertEquals(expectedPositive.toArgb(), positiveColor)
            assertEquals(expectedNegative.toArgb(), negativeColor)
        } finally {
            dialog.dismiss()
        }
    }

    private fun assertErrorColorAcrossStyles(
        expectedError: Color,
        expectedOnError: Color,
        extraSurfaces: List<Color>,
    ) {
        val styles = listOf(
            R.style.Style_Default,
            R.style.Style_Classic,
            R.style.Style_Black,
            R.style.Style_Matrix,
            R.style.Style_Mono,
            R.style.Style_Publication,
            R.style.Style_Sepia,
        )
        val resolved = mutableMapOf<Int, Triple<Color, Color, Color>>()
        composeRule.setContent {
            for (style in styles) {
                val themed = ContextThemeWrapper(LocalContext.current, style)
                CompositionLocalProvider(LocalContext provides themed) {
                    SimplenoteTheme {
                        resolved[style] = Triple(
                            MaterialTheme.colorScheme.error,
                            MaterialTheme.colorScheme.onError,
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        for (style in styles) {
            val (error, onError, containerHigh) = resolved.getValue(style)
            assertEquals(expectedError.toArgb(), error.toArgb())
            assertEquals(expectedOnError.toArgb(), onError.toArgb())
            val containerRatio = contrast(error, containerHigh)
            assertTrue("Contrast on surfaceContainerHigh ($containerRatio) < 4.5", containerRatio >= 4.5f)
            val onErrorRatio = contrast(onError, error)
            assertTrue("Contrast of onError on error ($onErrorRatio) < 4.5", onErrorRatio >= 4.5f)
        }
        for (surface in extraSurfaces) {
            val ratio = contrast(expectedError, surface)
            assertTrue("Contrast on surface #${Integer.toHexString(surface.toArgb())} ($ratio) < 4.5", ratio >= 4.5f)
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val light = maxOf(first.luminance(), second.luminance())
        val dark = minOf(first.luminance(), second.luminance())
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun textColor(text: String): Color {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(results)
        return results.single().layoutInput.style.color
    }

    private fun string(@StringRes id: Int): String = composeRule.activity.getString(id)

    private companion object {
        val BASE_STATE = SettingsUiState(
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
            accountEmail = "you@example.com",
        )
    }
}
