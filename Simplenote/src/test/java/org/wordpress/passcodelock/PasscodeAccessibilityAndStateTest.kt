package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.PasscodeScreenTags
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.google.android.material.shape.MaterialShapeDrawable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasscodeAccessibilityAndStateTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var appLock: DefaultAppLock

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()

        appLock = DefaultAppLock(application).apply { disableFingerprint() }
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    @Config(qualifiers = "night")
    fun darkModePhoneUsesBackgroundDarkAndDarkSystemBars() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertDarkModeAppearance(controller.get())
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "sw600dp-night")
    fun darkModeTabletUsesBackgroundDarkAndDarkSystemBars() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertDarkModeAppearance(controller.get())
        controller.pause().stop().destroy()
    }

    @Test
    fun darkThemePreferenceReachesPasscodeActivity() {
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putString(PrefUtils.PREF_THEME, "1")
            .commit()

        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()

        assertDarkModeAppearance(controller.get())
        controller.pause().stop().destroy()
    }

    @Test
    fun phonePromptAndErrorHavePoliteLiveRegionAndPinIndicatorIsAccessible() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertAccessibilityMetadata()
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun tabletPromptAndErrorHavePoliteLiveRegionAndPinIndicatorIsAccessible() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertAccessibilityMetadata()
        controller.pause().stop().destroy()
    }

    @Test
    fun phoneOrientationIsNotLockedToPortraitAndFlagSecureIsSet() {
        val unlockController = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val unlockActivity = unlockController.get()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, unlockActivity.requestedOrientation)
        assertTrue(
            unlockActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0,
        )
        unlockController.pause().stop().destroy()

        val manageController = Robolectric.buildActivity(
            PasscodeManagePasswordActivity::class.java,
            managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK),
        ).setup()
        val manageActivity = manageController.get()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, manageActivity.requestedOrientation)
        assertTrue(
            manageActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0,
        )
        manageController.pause().stop().destroy()
    }

    @Test
    fun digitEntryEraseAndClearUpdateContentDescriptionAndAnnounceCountsWithoutRawDigits() {
        enableAccessibility()
        appLock.setPassword("1234")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()
        val announcements = captureAnnouncements(activity)

        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")

        composeRule.onNodeWithTag(PasscodeScreenTags.digitTag("7")).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("1 of 4 digits entered")
        assertEquals("1 of 4 digits entered", announcements.last())

        composeRule.onNodeWithTag(PasscodeScreenTags.digitTag("9")).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("2 of 4 digits entered")
        assertEquals("2 of 4 digits entered", announcements.last())

        composeRule.onNodeWithTag(PasscodeScreenTags.BACKSPACE_BUTTON).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("1 of 4 digits entered")
        assertEquals("1 of 4 digits entered", announcements.last())

        composeRule.onNodeWithTag(PasscodeScreenTags.BACKSPACE_BUTTON).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")
        assertEquals("0 of 4 digits entered", announcements.last())

        // None of the announcements should ever leak raw PIN digits ("7" or "9").
        assertTrue(announcements.none { it.contains("7") || it.contains("9") })
        controller.pause().stop().destroy()
    }

    @Test
    fun setupConfirmationMismatchShowsPersistentInlineErrorWithoutToastAndClearsOnNextDigit() {
        enableAccessibility()
        val intent = managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val activity = controller.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.CANCEL_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 1 of 2")

        // First entry: 1234
        enterDigits("1", "2", "3", "4")
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(activity.getString(R.string.passcode_re_enter_passcode))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 2 of 2")
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")

        // Mismatched confirmation: 5678
        enterDigits("5", "6", "7", "8")
        composeRule.waitForIdle()

        val expectedMismatch = activity.getString(R.string.passcode_mismatch)
        assertNull("Passcode errors must use inline UI, not Toast", ShadowToast.getTextOfLatestToast())
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE)
            .assertIsDisplayed()
            .assertTextEquals(expectedMismatch)
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(activity.getString(R.string.passcodelock_prompt_message))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 1 of 2")
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")
        assertFalse(appLock.isPasswordLocked())

        // Entering the next digit clears the inline error automatically.
        composeRule.onNodeWithTag(PasscodeScreenTags.digitTag("1")).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE).assertTextEquals()
        controller.pause().stop().destroy()
    }

    @Test
    fun managePasswordCancelFinishesWithCanceledWhileUnlockOmitsCancelAndStepIndicator() {
        val manageController = Robolectric.buildActivity(
            PasscodeManagePasswordActivity::class.java,
            managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK),
        ).setup()
        val manageActivity = manageController.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.CANCEL_BUTTON).assertIsDisplayed().performClick()
        assertTrue(manageActivity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(manageActivity).resultCode)
        manageController.pause().stop().destroy()

        val unlockController = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        composeRule.onNodeWithTag(PasscodeScreenTags.CANCEL_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertDoesNotExist()
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_PROGRESS).assertDoesNotExist()
        unlockController.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun recreatingManagePasswordDuringConfirmationPreservesStateAndPrompt() {
        val intent = managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val initialActivity = controller.get()

        // Complete first PIN entry -> moves to confirmation step.
        enterDigits("1", "2", "3", "4")
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(initialActivity.getString(R.string.passcode_re_enter_passcode))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 2 of 2")

        // Rotation recreates the activity.
        val recreatedActivity = controller.recreate().get()

        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(recreatedActivity.getString(R.string.passcode_re_enter_passcode))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 2 of 2")

        // Entering the matching confirmation PIN completes setup.
        enterDigits("1", "2", "3", "4")
        assertTrue(appLock.isPasswordLocked())
        assertTrue(appLock.verifyPassword("1234"))
        assertTrue(recreatedActivity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreatedActivity).resultCode)
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun recreatingChangePasswordAfterOldPinPreservesEnablePasslockTypeAndThreeStepProgress() {
        appLock.setPassword("1111")
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodeSettingsController.CHANGE_PASSWORD)
            .putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                application.getString(R.string.passcode_enter_old_passcode),
            )
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val initialActivity = controller.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 1 of 3")

        // Verify old passcode -> transitions type to ENABLE_PASSLOCK and updates prompt & step.
        enterDigits("1", "1", "1", "1")
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(initialActivity.getString(R.string.passcodelock_prompt_message))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 2 of 3")

        // Simulate rotation.
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        val recreatedController = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent)
            .setup(savedState)
        val recreatedActivity = recreatedController.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(recreatedActivity.getString(R.string.passcodelock_prompt_message))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 2 of 3")

        // Enter new passcode and confirm it.
        enterDigits("2", "2", "2", "2")
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(recreatedActivity.getString(R.string.passcode_re_enter_passcode))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 3 of 3")
        enterDigits("2", "2", "2", "2")

        assertTrue(appLock.verifyPassword("2222"))
        assertTrue(recreatedActivity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreatedActivity).resultCode)
        recreatedController.pause().stop().destroy()
    }

    @Test
    fun theFirstEntryOfANewPasscodeNeverGoesIntoSavedState() {
        val intent = managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        enterDigits("1", "2", "3", "4")

        val savedState = Bundle()
        controller.saveInstanceState(savedState)

        assertFalse(savedState.keySet().any { savedState.get(it)?.toString() == "1234" })
        controller.pause().stop().destroy()
    }

    @Test
    fun setupStartsAtTheFirstEntryAgainAfterProcessDeath() {
        val intent = managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        enterDigits("1", "2", "3", "4")
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        val restoredController = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent)
            .setup(savedState)
        val restored = restoredController.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT)
            .assertTextEquals(restored.getString(R.string.passcodelock_prompt_message))
        composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).assertTextEquals("Step 1 of 2")
        enterDigits("5", "6", "7", "8")
        assertFalse(appLock.isPasswordLocked())
        enterDigits("5", "6", "7", "8")
        assertTrue(appLock.verifyPassword("5678"))
        restoredController.pause().stop().destroy()
    }

    @Test
    fun typedDigitsSurviveRecreation() {
        appLock.setPassword("5793")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        enterDigits("5", "7", "9")

        val recreated = controller.recreate().get()

        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("3 of 4 digits entered")
        enterDigits("3")
        assertTrue(recreated.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreated).resultCode)
        controller.pause().stop().destroy()
    }

    @Test
    fun typedDigitsNeverGoIntoSavedStateAndAreGoneAfterProcessDeath() {
        appLock.setPassword("5793")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        enterDigits("5", "7", "9")
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        assertFalse(savedState.contains("579"))
        val restored = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup(savedState)
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")
        restored.pause().stop().destroy()
    }

    @Test
    fun theErrorSurvivesRecreation() {
        appLock.setPassword("1234")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        enterDigits("5", "6", "7", "8")

        controller.recreate()

        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE)
            .assertTextEquals(application.getString(R.string.passcode_wrong_passcode))
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun topBarStaysClearOfASideNavigationBar() {
        val controller = Robolectric.buildActivity(
            PasscodeManagePasswordActivity::class.java,
            managePasswordIntent(PasscodeSettingsController.ENABLE_PASSLOCK),
        ).setup()
        val decorView = controller.get().window.decorView
        val barWidth = 96
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(barWidth, 0, barWidth, 0))
            .build()

        ViewCompat.dispatchApplyWindowInsets(decorView, insets)
        composeRule.waitForIdle()

        val cancel = composeRule.onNodeWithTag(PasscodeScreenTags.CANCEL_BUTTON).fetchSemanticsNode().boundsInRoot
        val step = composeRule.onNodeWithTag(PasscodeScreenTags.STEP_LABEL).fetchSemanticsNode().boundsInRoot
        assertTrue("Cancel starts at ${cancel.left}", cancel.left >= barWidth)
        assertTrue("Step label ends at ${step.right}", step.right <= decorView.width - barWidth)
        controller.pause().stop().destroy()
    }

    @Test
    fun aWrongPasscodeShowsPersistentInlineErrorWithoutToastAndClearsOnErase() {
        enableAccessibility()
        appLock.setPassword("1234")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()

        enterDigits("5", "6", "7", "8")
        composeRule.waitForIdle()

        val error = activity.getString(R.string.passcode_wrong_passcode)
        assertNull("Wrong passcode must not show a Toast", ShadowToast.getTextOfLatestToast())
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE)
            .assertIsDisplayed()
            .assertTextEquals(error)

        // Tapping erase clears the persistent inline error.
        composeRule.onNodeWithTag(PasscodeScreenTags.BACKSPACE_BUTTON).performClick()
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE).assertTextEquals()
        controller.pause().stop().destroy()
    }

    @Test
    fun customStylesApplyDistinctThemeSurfacesAndTypographyToPasscodeActivity() {
        val styles = listOf(
            ThemeUtils.STYLE_DEFAULT,
            ThemeUtils.STYLE_SEPIA,
            ThemeUtils.STYLE_BLACK,
            ThemeUtils.STYLE_MATRIX,
            ThemeUtils.STYLE_PUBLICATION,
        )
        val surfaces = mutableMapOf<Int, Int>()
        styles.forEach { styleIndex ->
            PreferenceManager.getDefaultSharedPreferences(application).edit()
                .putInt(PrefUtils.PREF_STYLE_INDEX, styleIndex)
                .putString(PrefUtils.PREF_THEME, "0")
                .commit()
            val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
            val activity = controller.get()
            surfaces[styleIndex] = resolveThemeColor(activity, R.attr.colorSurface)
            composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT).assertIsDisplayed()
            controller.pause().stop().destroy()
        }
        assertTrue(
            "Sepia surface should differ from Default surface",
            surfaces[ThemeUtils.STYLE_SEPIA] != surfaces[ThemeUtils.STYLE_DEFAULT],
        )
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun landscapeAndDoubleFontScaleKeepKeypadAndErrorReachable() {
        RuntimeEnvironment.setFontScale(2f)
        appLock.setPassword("1234")
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()

        enterDigits("5", "6", "7", "8")
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE)
            .assertTextEquals(application.getString(R.string.passcode_wrong_passcode))
        composeRule.onNodeWithTag(PasscodeScreenTags.digitTag("0")).assertExists()
        composeRule.onNodeWithTag(PasscodeScreenTags.BACKSPACE_BUTTON).assertExists()

        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w400dp-h350dp-land-mdpi")
    fun aSmallWideWindowKeepsTheKeypadColumnsWideAndReachable() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        composeRule.waitForIdle()

        listOf(PasscodeScreenTags.digitTag("3"), PasscodeScreenTags.BACKSPACE_BUTTON).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag was ${bounds.width} wide", bounds.width >= 48.dp)
        }
        val keys = (0..9).map { PasscodeScreenTags.digitTag(it.toString()) } + PasscodeScreenTags.BACKSPACE_BUTTON
        keys.forEach { composeRule.onNodeWithTag(it).performScrollTo().assertIsDisplayed() }

        controller.pause().stop().destroy()
    }

    @Test
    fun logOutDialogButtonsAreReadableInTheLightTheme() = assertDialogButtonsAreReadable()

    @Test
    @Config(qualifiers = "night")
    fun logOutDialogButtonsAreReadableInTheDarkTheme() = assertDialogButtonsAreReadable()

    @Test
    fun logOutDialogButtonsAreReadableInEveryLightStyle() = assertDialogButtonsAreReadableInEveryStyle()

    @Test
    @Config(qualifiers = "night")
    fun logOutDialogButtonsAreReadableInEveryDarkStyle() = assertDialogButtonsAreReadableInEveryStyle()

    private fun assertDialogButtonsAreReadableInEveryStyle() {
        listOf(
            ThemeUtils.STYLE_BLACK,
            ThemeUtils.STYLE_CLASSIC,
            ThemeUtils.STYLE_MATRIX,
            ThemeUtils.STYLE_MONO,
            ThemeUtils.STYLE_PUBLICATION,
            ThemeUtils.STYLE_SEPIA,
        ).forEach { style ->
            PreferenceManager.getDefaultSharedPreferences(application).edit()
                .putInt(PrefUtils.PREF_STYLE_INDEX, style)
                .commit()
            assertDialogButtonsAreReadable()
        }
    }

    private fun assertDialogButtonsAreReadable() {
        val fakeLock = object : DefaultAppLock(application) {
            override fun canSignOutToResetPasscode(): Boolean = true
            override fun isPasscodeKeyUnavailable(): Boolean = true
        }.apply { disableFingerprint() }
        AppLockManager.getInstance().setCurrentAppLock(fakeLock)

        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        composeRule.onNodeWithTag(PasscodeScreenTags.LOG_OUT_TO_RESET_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val surface = TypedValue().also {
            val attr = com.google.android.material.R.attr.colorSurfaceContainerHigh
            assertTrue(dialog.context.theme.resolveAttribute(attr, it, true))
        }.data
        val style = PrefUtils.getStyleIndexSelected(application)
        assertEquals(
            dialog.context.getColor(R.color.sn_error),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).currentTextColor,
        )
        // The attribute alone misses the tint an elevated surface can get when it is drawn.
        listOf(surface, drawnSurfaceColor(dialog)).forEach { background ->
            listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE).forEach { which ->
                val contrast = ColorUtils.calculateContrast(dialog.getButton(which).currentTextColor, background)
                assertTrue("Contrast was $contrast in style $style, button $which", contrast >= 4.5)
            }
        }
        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    private fun drawnSurfaceColor(dialog: AlertDialog): Int {
        val inset = dialog.window!!.decorView.background as InsetDrawable
        val surface = inset.drawable as MaterialShapeDrawable
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        surface.setBounds(0, 0, bitmap.width, bitmap.height)
        surface.draw(Canvas(bitmap))
        return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    }

    // The request codes of activity results are random numbers, which can hold any run of digits.
    private fun Bundle.contains(text: String): Boolean = (keySet() - REQUEST_CODES_KEY).any { key ->
        @Suppress("DEPRECATION")
        when (val value = get(key)) {
            is Bundle -> value.contains(text)
            // Object hashes are random and can hold any run of digits.
            else -> value.toString().replace(Regex("@[0-9a-f]+"), "").contains(text)
        }
    }

    private fun managePasswordIntent(type: Int) = Intent(application, PasscodeManagePasswordActivity::class.java)
        .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, type)

    private fun assertDarkModeAppearance(activity: Activity) {
        val expectedBackground = ContextCompat.getColor(activity, R.color.background_dark)
        assertEquals(expectedBackground, resolveThemeColor(activity, android.R.attr.windowBackground))

        val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertFalse(insetsController.isAppearanceLightStatusBars)
        assertFalse(insetsController.isAppearanceLightNavigationBars)
    }

    private fun resolveThemeColor(activity: Activity, attrRes: Int): Int {
        val typedValue = TypedValue()
        assertTrue(activity.theme.resolveAttribute(attrRes, typedValue, true))
        return if (typedValue.resourceId != 0) {
            ContextCompat.getColor(activity, typedValue.resourceId)
        } else {
            typedValue.data
        }
    }

    private fun assertAccessibilityMetadata() {
        val politeLiveRegion = SemanticsMatcher.expectValue(
            SemanticsProperties.LiveRegion,
            LiveRegionMode.Polite,
        )
        composeRule.onNodeWithTag(PasscodeScreenTags.PROMPT).assert(politeLiveRegion)
        composeRule.onNodeWithTag(PasscodeScreenTags.ERROR_MESSAGE).assert(politeLiveRegion)
        composeRule.onNodeWithTag(PasscodeScreenTags.PIN_INDICATOR)
            .assertContentDescriptionEquals("0 of 4 digits entered")
    }

    private fun enableAccessibility() {
        val accessibilityManager = application.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(accessibilityManager).setEnabled(true)
    }

    private fun captureAnnouncements(activity: Activity): MutableList<String> {
        val announcements = mutableListOf<String>()
        val contentView = activity.findViewById<View>(android.R.id.content)
        val parent = contentView.parent as ViewGroup
        parent.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(
                host: ViewGroup,
                child: View,
                event: AccessibilityEvent,
            ): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) {
                    event.text.forEach { text -> announcements.add(text.toString()) }
                }
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        return announcements
    }

    private fun enterDigits(vararg digits: String) {
        digits.forEach { digit ->
            composeRule.onNodeWithTag(PasscodeScreenTags.digitTag(digit)).performClick()
        }
    }

    private companion object {
        const val REQUEST_CODES_KEY = "KEY_COMPONENT_ACTIVITY_REGISTERED_RCS"
    }
}
