package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeAccessibilityAndStateTest {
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
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        assertDarkModeAppearance(activity)
    }

    @Test
    @Config(qualifiers = "sw600dp-night")
    fun darkModeTabletUsesBackgroundDarkAndDarkSystemBars() {
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        assertDarkModeAppearance(activity)
    }

    @Test
    fun appCompatNightModeYesReachesPasscodeActivity() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        assertDarkModeAppearance(activity)
    }

    @Test
    fun phonePromptHasPoliteLiveRegionAndPinFieldIsAccessibleWithoutSoftKeyboard() {
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        assertAccessibilityMetadata(activity)
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun tabletPromptHasPoliteLiveRegionAndPinFieldIsAccessibleWithoutSoftKeyboard() {
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        assertAccessibilityMetadata(activity)
    }

    @Test
    fun digitEntryEraseAndClearUpdateContentDescriptionAndAnnounceCountsWithoutRawDigits() {
        enableAccessibility()
        appLock.setPassword("1234")
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        val pinField = activity.findViewById<EditText>(R.id.pin_field)
        val events = captureContentDescriptionEvents(pinField)

        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pinField.accessibilityLiveRegion)
        assertEquals("0 of 4 digits entered", pinField.contentDescription)

        activity.findViewById<View>(R.id.button7).performClick()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pinField.accessibilityLiveRegion)
        assertEquals("1 of 4 digits entered", pinField.contentDescription)
        assertEquals(
            ContentDescriptionEvent("1 of 4 digits entered", View.ACCESSIBILITY_LIVE_REGION_POLITE),
            events.last(),
        )

        activity.findViewById<View>(R.id.button9).performClick()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pinField.accessibilityLiveRegion)
        assertEquals("2 of 4 digits entered", pinField.contentDescription)
        assertEquals(
            ContentDescriptionEvent("2 of 4 digits entered", View.ACCESSIBILITY_LIVE_REGION_POLITE),
            events.last(),
        )

        activity.findViewById<View>(R.id.button_erase).performClick()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pinField.accessibilityLiveRegion)
        assertEquals("1 of 4 digits entered", pinField.contentDescription)
        assertEquals(
            ContentDescriptionEvent("1 of 4 digits entered", View.ACCESSIBILITY_LIVE_REGION_POLITE),
            events.last(),
        )

        activity.findViewById<View>(R.id.button_erase).performClick()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pinField.accessibilityLiveRegion)
        assertEquals("0 of 4 digits entered", pinField.contentDescription)
        assertEquals(
            ContentDescriptionEvent("0 of 4 digits entered", View.ACCESSIBILITY_LIVE_REGION_POLITE),
            events.last(),
        )

        val countBeforeEmptyErase = events.size
        activity.findViewById<View>(R.id.button_erase).performClick()
        assertEquals(countBeforeEmptyErase, events.size)

        // None of the events should ever leak raw PIN digits ("7" or "9").
        assertTrue(events.none { it.contentDescription.contains("7") || it.contentDescription.contains("9") })
    }

    @Test
    fun setupConfirmationMismatchShowsMismatchMessageOnce() {
        enableAccessibility()
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK)
        val activity = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup().get()
        val prompt = activity.findViewById<TextView>(R.id.passcodelock_prompt)
        val pinField = activity.findViewById<EditText>(R.id.pin_field)
        val events = captureContentDescriptionEvents(pinField)

        // First entry: 1234
        enterDigits(activity, R.id.button1, R.id.button2, R.id.button3, R.id.button4)
        assertEquals(activity.getString(R.string.passcode_re_enter_passcode), prompt.text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pinField.accessibilityLiveRegion)
        assertEquals("0 of 4 digits entered", pinField.contentDescription)

        // Mismatched confirmation: 5678
        enterDigits(activity, R.id.button5, R.id.button6, R.id.button7, R.id.button8)
        shadowOf(Looper.getMainLooper()).idle()

        val expectedMismatch = activity.getString(R.string.passcode_mismatch)
        assertEquals(expectedMismatch, ShadowToast.getTextOfLatestToast())
        assertEquals(activity.getString(R.string.passcodelock_prompt_message), prompt.text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pinField.accessibilityLiveRegion)
        assertEquals("0 of 4 digits entered", pinField.contentDescription)
        val spokenDescriptions = events
            .filter { it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE }
            .map { it.contentDescription }
        // TalkBack reads the toast, so a second announcement would say the error twice.
        assertFalse("Got: $spokenDescriptions", spokenDescriptions.contains(expectedMismatch))
        assertFalse("Got: $spokenDescriptions", spokenDescriptions.contains("0 of 4 digits entered"))
        assertFalse(appLock.isPasswordLocked())
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun recreatingManagePasswordDuringConfirmationPreservesStateAndPrompt() {
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val initialActivity = controller.get()

        // Complete first PIN entry -> moves to confirmation step.
        enterDigits(initialActivity, R.id.button1, R.id.button2, R.id.button3, R.id.button4)
        assertEquals(
            initialActivity.getString(R.string.passcode_re_enter_passcode),
            initialActivity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )

        // Tablet rotation recreates the activity.
        val recreatedActivity = controller.recreate().get()

        assertEquals(
            recreatedActivity.getString(R.string.passcode_re_enter_passcode),
            recreatedActivity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )

        // Entering the matching confirmation PIN completes setup.
        enterDigits(recreatedActivity, R.id.button1, R.id.button2, R.id.button3, R.id.button4)
        assertTrue(appLock.isPasswordLocked())
        assertTrue(appLock.verifyPassword("1234"))
        assertTrue(recreatedActivity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreatedActivity).resultCode)
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun recreatingChangePasswordAfterOldPinPreservesEnablePasslockType() {
        appLock.setPassword("1111")
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodePreferenceFragmentCompat.CHANGE_PASSWORD)
            .putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                application.getString(R.string.passcode_enter_old_passcode),
            )
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val initialActivity = controller.get()

        // Verify old passcode -> transitions type to ENABLE_PASSLOCK and updates prompt.
        enterDigits(initialActivity, R.id.button1, R.id.button1, R.id.button1, R.id.button1)
        assertEquals(
            initialActivity.getString(R.string.passcodelock_prompt_message),
            initialActivity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )

        // Simulate rotation.
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        val recreatedActivity = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent)
            .create(savedState)
            .start()
            .restoreInstanceState(savedState)
            .resume()
            .get()

        assertEquals(
            recreatedActivity.getString(R.string.passcodelock_prompt_message),
            recreatedActivity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )

        // Enter new passcode and confirm it.
        enterDigits(recreatedActivity, R.id.button2, R.id.button2, R.id.button2, R.id.button2)
        assertEquals(
            recreatedActivity.getString(R.string.passcode_re_enter_passcode),
            recreatedActivity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )
        enterDigits(recreatedActivity, R.id.button2, R.id.button2, R.id.button2, R.id.button2)

        assertTrue(appLock.verifyPassword("2222"))
        assertTrue(recreatedActivity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreatedActivity).resultCode)
    }

    @Test
    fun theFirstEntryOfANewPasscodeNeverGoesIntoSavedState() {
        val intent = managePasswordIntent(PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        enterDigits(controller.get(), R.id.button1, R.id.button2, R.id.button3, R.id.button4)

        val savedState = Bundle()
        controller.saveInstanceState(savedState)

        assertFalse(savedState.keySet().any { savedState.get(it)?.toString() == "1234" })
    }

    @Test
    fun setupStartsAtTheFirstEntryAgainAfterProcessDeath() {
        val intent = managePasswordIntent(PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        enterDigits(controller.get(), R.id.button1, R.id.button2, R.id.button3, R.id.button4)
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        val restored = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent)
            .setup(savedState)
            .get()

        assertEquals(
            restored.getString(R.string.passcodelock_prompt_message),
            restored.findViewById<TextView>(R.id.passcodelock_prompt).text.toString(),
        )
        enterDigits(restored, R.id.button5, R.id.button6, R.id.button7, R.id.button8)
        assertFalse(appLock.isPasswordLocked())
        enterDigits(restored, R.id.button5, R.id.button6, R.id.button7, R.id.button8)
        assertTrue(appLock.verifyPassword("5678"))
    }

    @Test
    fun aWrongPasscodeIsNotAnnouncedOnTopOfItsToast() {
        enableAccessibility()
        appLock.setPassword("1234")
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
        val pinField = activity.findViewById<EditText>(R.id.pin_field)
        val events = captureContentDescriptionEvents(pinField)

        enterDigits(activity, R.id.button5, R.id.button6, R.id.button7, R.id.button8)
        shadowOf(Looper.getMainLooper()).idle()

        val error = activity.getString(R.string.passcode_wrong_passcode)
        assertEquals(error, ShadowToast.getTextOfLatestToast())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pinField.accessibilityLiveRegion)
        assertEquals("0 of 4 digits entered", pinField.contentDescription)
        val spokenDescriptions = events
            .filter { it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE }
            .map { it.contentDescription }
        assertFalse("Got: $spokenDescriptions", spokenDescriptions.contains(error))
        assertFalse("Got: $spokenDescriptions", spokenDescriptions.contains("0 of 4 digits entered"))
    }

    @Test
    fun restoringInstanceStateUpdatesPinProgressSilently() {
        enableAccessibility()
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        enterDigits(controller.get(), R.id.button1, R.id.button2)

        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()

        val restoredController = Robolectric.buildActivity(PasscodeUnlockActivity::class.java)
            .create(savedState)
            .start()
        val restoredPinField = restoredController.get().findViewById<EditText>(R.id.pin_field)
        val events = captureContentDescriptionEvents(restoredPinField)

        restoredController.restoreInstanceState(savedState).resume()

        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, restoredPinField.accessibilityLiveRegion)
        assertEquals("2 of 4 digits entered", restoredPinField.contentDescription)
        assertTrue(events.none { it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE })
    }

    @Test
    fun logOutDialogButtonsAreReadableInTheLightTheme() = assertDialogButtonsAreReadable()

    @Test
    @Config(qualifiers = "night")
    fun logOutDialogButtonsAreReadableInTheDarkTheme() = assertDialogButtonsAreReadable()

    private fun assertDialogButtonsAreReadable() {
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        activity.findViewById<View>(R.id.passcode_log_out_to_reset).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val surface = TypedValue().also {
            val attr = com.google.android.material.R.attr.colorSurfaceContainerHigh
            assertTrue(dialog.context.theme.resolveAttribute(attr, it, true))
        }.data
        listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE).forEach { which ->
            val contrast = ColorUtils.calculateContrast(dialog.getButton(which).currentTextColor, surface)
            assertTrue("Contrast was $contrast", contrast >= 4.5)
        }
    }

    private fun managePasswordIntent(type: Int) = Intent(application, PasscodeManagePasswordActivity::class.java)
        .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, type)

    private fun assertDarkModeAppearance(activity: Activity) {
        val expectedBackground = ContextCompat.getColor(activity, R.color.background_dark)
        assertEquals(expectedBackground, ContextCompat.getColor(activity, R.color.passcodelock_background))
        val rootBackground = activity.findViewById<View>(R.id.passcode_root).background as ColorDrawable
        assertEquals(expectedBackground, rootBackground.color)
        assertEquals(expectedBackground, resolveThemeColor(activity, android.R.attr.windowBackground))
        assertEquals(expectedBackground, resolveThemeColor(activity, android.R.attr.statusBarColor))
        assertEquals(expectedBackground, resolveThemeColor(activity, android.R.attr.navigationBarColor))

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

    private fun assertAccessibilityMetadata(activity: Activity) {
        val prompt = activity.findViewById<TextView>(R.id.passcodelock_prompt)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, prompt.accessibilityLiveRegion)

        val pinField = activity.findViewById<EditText>(R.id.pin_field)
        assertFalse(pinField.isClickable)
        assertFalse(pinField.isFocusable)
        assertFalse(pinField.showSoftInputOnFocus)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, pinField.importantForAccessibility)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pinField.accessibilityLiveRegion)
        assertTrue(ViewCompat.isScreenReaderFocusable(pinField))
        assertEquals("0 of 4 digits entered", pinField.contentDescription)
    }

    private fun enableAccessibility() {
        val accessibilityManager = application.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(accessibilityManager).setEnabled(true)
    }

    private data class ContentDescriptionEvent(
        val contentDescription: String,
        val liveRegion: Int,
    )

    private fun captureContentDescriptionEvents(view: View): MutableList<ContentDescriptionEvent> {
        val events = mutableListOf<ContentDescriptionEvent>()
        val parent = view.parent as ViewGroup
        parent.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(
                host: ViewGroup,
                child: View,
                event: AccessibilityEvent,
            ): Boolean {
                if (
                    child === view &&
                    event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                    (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION) != 0
                ) {
                    events.add(
                        ContentDescriptionEvent(
                            contentDescription = child.contentDescription?.toString().orEmpty(),
                            liveRegion = child.accessibilityLiveRegion,
                        ),
                    )
                }
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        return events
    }

    private fun enterDigits(activity: Activity, vararg buttonIds: Int) {
        buttonIds.forEach { id -> activity.findViewById<View>(id).performClick() }
    }
}
