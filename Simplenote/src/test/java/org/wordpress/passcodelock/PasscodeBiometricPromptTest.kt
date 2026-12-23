package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class PasscodeBiometricPromptApi30Test {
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

        val biometricButton = activity.findViewById<View>(R.id.image_fingerprint)
        assertEquals(View.VISIBLE, biometricButton.visibility)
        assertTrue(biometricButton.isClickable)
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
        biometricButton.performClick()
        assertEquals(2, fakeGateway.promptCount)

        // Succeeding marks the lock as unlocked and finishes RESULT_OK.
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)

        // Session is now unlocked within timeout.
        val hostActivity = Robolectric.buildActivity(Activity::class.java).create().get()
        appLock.onActivityResumed(hostActivity)
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun afterAPinUnlockThePromptWaitsForTheFingerprintButton() {
        choosePin()

        val activity = openUnlockScreen()
        assertEquals(0, fakeGateway.promptCount)

        activity.findViewById<View>(R.id.image_fingerprint).performClick()
        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun cancellingThePromptThenUsingThePinAlsoChoosesThePin() {
        val activity = openUnlockScreen()
        closePrompt(BiometricPrompt.ERROR_USER_CANCELED)
        typePin(activity, PIN)
        fakeGateway.reset()

        openUnlockScreen()

        assertEquals(0, fakeGateway.promptCount)
    }

    @Test
    fun aPinUnlockWithoutAPromptKeepsTheEarlierChoice() {
        choosePin()

        typePin(openUnlockScreen(), PIN)
        openUnlockScreen()

        assertEquals(0, fakeGateway.promptCount)
    }

    @Test
    fun afterAFingerprintUnlockThePromptOpensByItselfAgain() {
        choosePin()
        openUnlockScreen().findViewById<View>(R.id.image_fingerprint).performClick()
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        fakeGateway.reset()

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun aPinUsedWhileFingerprintUnlockWasOffDoesNotStopThePrompt() {
        assertTrue(appLock.disableFingerprint())
        typePin(openUnlockScreen(), PIN)
        assertTrue(appLock.enableFingerprint())

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun switchingFingerprintUnlockOffAndOnForgetsTheChoiceOfThePin() {
        choosePin()
        assertTrue(appLock.disableFingerprint())
        assertTrue(appLock.enableFingerprint())

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun aPinUsedWhileNoFingerprintCouldBeReadDoesNotStopThePrompt() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = FakeBiometricGateway(available = false)
        typePin(openUnlockScreen(), PIN)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = fakeGateway

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun aPinUsedAfterALockoutDoesNotStopThePrompt() {
        val activity = openUnlockScreen()
        closePrompt(BiometricPrompt.ERROR_LOCKOUT)
        typePin(activity, PIN)
        fakeGateway.reset()

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun aWrongPinDoesNotStopThePromptOpeningByItself() {
        typePin(openUnlockScreen(), "4321")
        fakeGateway.reset()

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    @Test
    fun aNewPasscodeStartsWithThePromptOpeningByItself() {
        choosePin()
        appLock.setPassword(null)
        appLock.setPassword(PIN)
        fakeGateway.reset()

        openUnlockScreen()

        assertEquals(1, fakeGateway.promptCount)
    }

    private fun choosePin() {
        val activity = openUnlockScreen()
        closePrompt(BiometricPrompt.ERROR_NEGATIVE_BUTTON)
        typePin(activity, PIN)
        fakeGateway.reset()
    }

    private fun closePrompt(errorCode: Int) = fakeGateway.lastCallback!!.onAuthenticationError(errorCode, "Closed")

    private fun openUnlockScreen(): PasscodeUnlockActivity =
        Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

    private fun typePin(activity: Activity, pin: String) {
        val buttons = listOf(
            R.id.button0, R.id.button1, R.id.button2, R.id.button3, R.id.button4,
            R.id.button5, R.id.button6, R.id.button7, R.id.button8, R.id.button9,
        )
        pin.forEach { activity.findViewById<View>(buttons[it.digitToInt()]).performClick() }
    }

    @Test
    fun disablePasscodeActivityPromptsBiometricAndDisablesLockOnSuccess() {
        val intent = Intent(application, PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodePreferenceFragmentCompat.DISABLE_PASSLOCK)
        val activity = Robolectric.buildActivity(PasscodeManagePasswordActivity::class.java, intent).setup().get()

        assertEquals(1, fakeGateway.promptCount)
        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))

        assertFalse(appLock.isPasswordLocked())
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
    }

    @Test
    fun backPressOnUnlockActivityForcesLockAndGoesHome() {
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()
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
    }

    @Test
    fun fingerprintDisabledDoesNotPromptAndHidesFingerprintIconAndPinUnlocks() {
        assertTrue(appLock.disableFingerprint())
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        assertEquals(0, fakeGateway.promptCount)
        assertEquals(View.INVISIBLE, activity.findViewById<View>(R.id.image_fingerprint).visibility)

        activity.findViewById<View>(R.id.button1).performClick()
        activity.findViewById<View>(R.id.button2).performClick()
        activity.findViewById<View>(R.id.button3).performClick()
        activity.findViewById<View>(R.id.button4).performClick()

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
    }

    private companion object {
        const val PIN = "1234"
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class PasscodeBiometricPromptApi29Test {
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
        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        assertEquals(1, fakeGateway.promptCount)
        assertEquals(Authenticators.BIOMETRIC_STRONG, fakeGateway.lastPromptInfo?.allowedAuthenticators)
        assertEquals(
            application.getString(R.string.passcode_use_pin),
            fakeGateway.lastPromptInfo?.negativeButtonText?.toString(),
        )

        // User taps "Use PIN" -> BiometricPrompt dismisses and user unlocks with app PIN keypad.
        fakeGateway.lastCallback!!.onAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Use PIN")
        assertFalse(activity.isFinishing)

        activity.findViewById<View>(R.id.button1).performClick()
        activity.findViewById<View>(R.id.button2).performClick()
        activity.findViewById<View>(R.id.button3).performClick()
        activity.findViewById<View>(R.id.button4).performClick()

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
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
