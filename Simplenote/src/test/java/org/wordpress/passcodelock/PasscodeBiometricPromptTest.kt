package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.PasscodeScreenTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasscodeBiometricPromptApi30Test {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var appLock: DefaultAppLock
    private lateinit var fakeGateway: FakeBiometricGateway

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()

        appLock = DefaultAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        fakeGateway = FakeBiometricGateway(available = true)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = fakeGateway
    }

    @After
    fun tearDown() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun api30PromptUsesBiometricStrongOnlyWithUsePinNegativeButton() {
        val promptInfo = PasscodeBiometricConfig.buildPromptInfo(
            title = "Unlock Simplenote",
            negativeButtonText = application.getString(R.string.passcode_use_pin),
        )

        assertEquals(Authenticators.BIOMETRIC_STRONG, promptInfo.allowedAuthenticators)
        assertEquals(
            application.getString(R.string.passcode_use_pin),
            promptInfo.negativeButtonText.toString(),
        )
    }

    @Test
    fun unlockActivityPromptsBiometricOnceAndUnlocksOnSuccess() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()

        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
        assertEquals(1, fakeGateway.promptCount)
        assertEquals(Authenticators.BIOMETRIC_STRONG, fakeGateway.lastPromptInfo?.allowedAuthenticators)
        assertEquals(
            application.getString(R.string.passcode_use_pin),
            fakeGateway.lastPromptInfo?.negativeButtonText?.toString(),
        )

        // Dismissing/cancelling keeps keypad open without re-prompting in a loop.
        fakeGateway.lastCallback!!.onAuthenticationError(BiometricPrompt.ERROR_USER_CANCELED, "Cancelled")
        assertFalse(activity.isFinishing)
        assertEquals(1, fakeGateway.promptCount)

        // Tapping the biometric icon explicitly re-triggers BiometricPrompt.
        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON).performClick()
        assertEquals(2, fakeGateway.promptCount)

        // Succeeding marks the lock as unlocked and finishes RESULT_OK.
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)

        // Session is now unlocked within timeout.
        val hostActivity = Robolectric.buildActivity(Activity::class.java).create().get()
        appLock.onActivityResumed(hostActivity)
        assertNull(shadowOf(application).nextStartedActivity)
        controller.pause().stop().destroy()
    }

    @Test
    fun afterAPinUnlockThePromptWaitsForTheFingerprintButton() {
        choosePin()

        val controller = openUnlockScreenController()
        assertEquals(0, fakeGateway.promptCount)

        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON).performClick()
        assertEquals(1, fakeGateway.promptCount)
        controller.pause().stop().destroy()
    }

    @Test
    fun cancellingThePromptThenUsingThePinAlsoChoosesThePin() {
        val controller = openUnlockScreenController()
        closePrompt(BiometricPrompt.ERROR_USER_CANCELED)
        typePin(PIN)
        controller.pause().stop().destroy()
        fakeGateway.reset()

        val nextController = openUnlockScreenController()

        assertEquals(0, fakeGateway.promptCount)
        nextController.pause().stop().destroy()
    }

    @Test
    fun aPinUnlockWithoutAPromptKeepsTheEarlierChoice() {
        choosePin()

        val first = openUnlockScreenController()
        typePin(PIN)
        first.pause().stop().destroy()

        val second = openUnlockScreenController()
        assertEquals(0, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun afterAFingerprintUnlockThePromptOpensByItselfAgain() {
        choosePin()
        val first = openUnlockScreenController()
        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON).performClick()
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        first.pause().stop().destroy()
        fakeGateway.reset()

        val second = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun aPinUsedWhileFingerprintUnlockWasOffDoesNotStopThePrompt() {
        assertTrue(appLock.disableFingerprint())
        val first = openUnlockScreenController()
        typePin(PIN)
        first.pause().stop().destroy()
        assertTrue(appLock.enableFingerprint())

        val second = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun switchingFingerprintUnlockOffAndOnForgetsTheChoiceOfThePin() {
        choosePin()
        assertTrue(appLock.disableFingerprint())
        assertTrue(appLock.enableFingerprint())

        val controller = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        controller.pause().stop().destroy()
    }

    @Test
    fun aPinUsedWhileNoFingerprintCouldBeReadDoesNotStopThePrompt() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = FakeBiometricGateway(available = false)
        val first = openUnlockScreenController()
        typePin(PIN)
        first.pause().stop().destroy()
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = fakeGateway

        val second = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun aPinUsedAfterALockoutDoesNotStopThePrompt() {
        val first = openUnlockScreenController()
        closePrompt(BiometricPrompt.ERROR_LOCKOUT)
        typePin(PIN)
        first.pause().stop().destroy()
        fakeGateway.reset()

        val second = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun aWrongPinDoesNotStopThePromptOpeningByItself() {
        val first = openUnlockScreenController()
        typePin("4321")
        first.pause().stop().destroy()
        fakeGateway.reset()

        val second = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        second.pause().stop().destroy()
    }

    @Test
    fun aNewPasscodeStartsWithThePromptOpeningByItself() {
        choosePin()
        appLock.setPassword(null)
        appLock.setPassword(PIN)
        fakeGateway.reset()

        val controller = openUnlockScreenController()

        assertEquals(1, fakeGateway.promptCount)
        controller.pause().stop().destroy()
    }

    @Test
    fun recreationAfterUsePinKeepsThePromptClosedAndStillChoosesThePin() {
        val controller = openUnlockScreenController()
        closePrompt(BiometricPrompt.ERROR_NEGATIVE_BUTTON)
        typePin(PIN.take(2))

        val recreated = controller.recreate().get()

        assertEquals(1, fakeGateway.promptCount)
        typePin(PIN.drop(2))
        assertTrue(recreated.isFinishing)
        controller.pause().stop().destroy()
        fakeGateway.reset()
        val next = openUnlockScreenController()
        assertEquals(0, fakeGateway.promptCount)
        next.pause().stop().destroy()
    }

    @Test
    fun aPromptStillOpenDuringRecreationUnlocksTheNewActivity() {
        choosePin()
        val controller = openUnlockScreenController()
        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON).performClick()
        val firstCallback = fakeGateway.lastCallback

        val recreated = controller.recreate().get()

        assertEquals(2, fakeGateway.promptCount)
        assertNotSame(firstCallback, fakeGateway.lastCallback)
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        assertTrue(recreated.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(recreated).resultCode)
        controller.pause().stop().destroy()
    }

    @Test
    fun comingBackToTheScreenOpensThePromptAgain() {
        val controller = openUnlockScreenController()
        closePrompt(BiometricPrompt.ERROR_USER_CANCELED)

        controller.pause().stop().restart().start().resume()

        assertEquals(2, fakeGateway.promptCount)
        controller.pause().stop().destroy()
    }

    private fun choosePin() {
        val controller = openUnlockScreenController()
        closePrompt(BiometricPrompt.ERROR_NEGATIVE_BUTTON)
        typePin(PIN)
        controller.pause().stop().destroy()
        fakeGateway.reset()
    }

    private fun closePrompt(errorCode: Int) = fakeGateway.lastCallback!!.onAuthenticationError(errorCode, "Closed")

    private fun openUnlockScreenController() =
        Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()

    private fun typePin(pin: String) {
        pin.forEach { digit ->
            composeRule.onNodeWithTag(PasscodeScreenTags.digitTag(digit.toString())).performClick()
        }
    }

    @Test
    fun disablePasscodeActivityPromptsBiometricAndDisablesLockOnSuccess() {
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodeSettingsController.DISABLE_PASSLOCK)
        val controller = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup()
        val activity = controller.get()

        assertEquals(1, fakeGateway.promptCount)
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))

        assertFalse(appLock.isPasswordLocked())
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        controller.pause().stop().destroy()
    }

    @Test
    fun backPressOnUnlockActivityForcesLockAndGoesHome() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()
        appLock.unlockWithBiometric()

        activity.onBackPressedDispatcher.onBackPressed()

        assertTrue(activity.isFinishing)
        val homeIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(homeIntent)
        assertEquals(Intent.ACTION_MAIN, homeIntent.action)
        assertTrue(homeIntent.hasCategory(Intent.CATEGORY_HOME))

        // forcePasswordLock() cleared lostFocusTime so returning to an activity locks immediately.
        val hostActivity = Robolectric.buildActivity(Activity::class.java).create().get()
        appLock.onActivityResumed(hostActivity)
        assertNotNull(shadowOf(application).nextStartedActivity)
        controller.pause().stop().destroy()
    }

    @Test
    fun fingerprintDisabledDoesNotPromptAndHidesFingerprintIconAndPinUnlocks() {
        assertTrue(appLock.disableFingerprint())
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()

        assertEquals(0, fakeGateway.promptCount)
        composeRule.onNodeWithTag(PasscodeScreenTags.BIOMETRIC_BUTTON).assertDoesNotExist()

        typePin(PIN)

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        controller.pause().stop().destroy()
    }

    private companion object {
        const val PIN = "1234"
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasscodeBiometricPromptApi29Test {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var appLock: DefaultAppLock
    private lateinit var fakeGateway: FakeBiometricGateway

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()

        appLock = DefaultAppLock(application)
        appLock.setPassword(PIN)
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        fakeGateway = FakeBiometricGateway(available = true)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = fakeGateway
    }

    @After
    fun tearDown() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun api29PromptUsesBiometricStrongOnlyWithUsePinNegativeButtonAndPinFallbackWorks() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        val activity = controller.get()

        assertEquals(1, fakeGateway.promptCount)
        assertEquals(Authenticators.BIOMETRIC_STRONG, fakeGateway.lastPromptInfo?.allowedAuthenticators)
        assertEquals(
            application.getString(R.string.passcode_use_pin),
            fakeGateway.lastPromptInfo?.negativeButtonText?.toString(),
        )

        // User taps "Use PIN" -> BiometricPrompt dismisses and user unlocks with app PIN keypad.
        fakeGateway.lastCallback!!.onAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Use PIN")
        assertFalse(activity.isFinishing)

        PIN.forEach { digit ->
            composeRule.onNodeWithTag(PasscodeScreenTags.digitTag(digit.toString())).performClick()
        }

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        controller.pause().stop().destroy()
    }

    private companion object {
        const val PIN = "1234"
    }
}

internal class FakeBiometricGateway(
    private val availabilityResult: PasscodeBiometricAvailability = PasscodeBiometricAvailability.AVAILABLE,
) : PasscodeBiometricGateway {
    constructor(available: Boolean) : this(
        if (available) PasscodeBiometricAvailability.AVAILABLE else PasscodeBiometricAvailability.UNAVAILABLE,
    )

    var promptCount: Int = 0
        private set

    fun reset() {
        promptCount = 0
    }
    var lastPromptInfo: BiometricPrompt.PromptInfo? = null
        private set
    var lastCallback: BiometricPrompt.AuthenticationCallback? = null
        private set

    override fun availability(context: Context): PasscodeBiometricAvailability = availabilityResult

    override fun canAuthenticate(context: Context): Boolean =
        availability(context) == PasscodeBiometricAvailability.AVAILABLE

    override fun authenticate(
        activity: FragmentActivity,
        promptInfo: BiometricPrompt.PromptInfo,
        callback: BiometricPrompt.AuthenticationCallback,
    ) {
        promptCount++
        lastPromptInfo = promptInfo
        lastCallback = callback
    }
}
