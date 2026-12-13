package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeSettingsControllerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val appLock = FakeAppLock()
    private var currentLock: AbstractAppLock? = appLock
    private var gateway = FakeBiometricGateway(PasscodeBiometricAvailability.AVAILABLE)
    private val controller = PasscodeSettingsController(
        appLock = { currentLock },
        biometricGateway = { gateway },
    )

    @Test
    fun withoutPasscodeTheToggleOffersTurnOnAndChangeIsDisabled() {
        val enabled = controller.isPasscodeEnabled()!!

        assertFalse(enabled)
        assertEquals(R.string.passcode_turn_on, PasscodeSettingsController.toggleTitleRes(enabled))
    }

    @Test
    fun withPasscodeTheToggleOffersTurnOffAndChangeIsEnabled() {
        appLock.locked = true

        val enabled = controller.isPasscodeEnabled()!!

        assertTrue(enabled)
        assertEquals(R.string.passcode_turn_off, PasscodeSettingsController.toggleTitleRes(enabled))
    }

    @Test
    fun fingerprintHiddenWithoutPasscodeEvenWhenBiometricsAvailable() {
        assertEquals(FingerprintRow.Hidden, controller.fingerprintRow(context))
    }

    @Test
    fun fingerprintAvailableReflectsTheStoredFingerprintSetting() {
        appLock.locked = true
        appLock.fingerprintEnabled = true
        assertEquals(FingerprintRow.Available(isChecked = true), controller.fingerprintRow(context))

        appLock.fingerprintEnabled = false
        assertEquals(FingerprintRow.Available(isChecked = false), controller.fingerprintRow(context))
    }

    @Test
    fun fingerprintNoneEnrolledWhenPasscodeSetAndNothingEnrolled() {
        appLock.locked = true
        gateway = FakeBiometricGateway(PasscodeBiometricAvailability.NONE_ENROLLED)

        assertEquals(FingerprintRow.NoneEnrolled, controller.fingerprintRow(context))
    }

    @Test
    fun fingerprintHiddenWhenPasscodeSetAndBiometricsUnavailable() {
        appLock.locked = true
        gateway = FakeBiometricGateway(PasscodeBiometricAvailability.UNAVAILABLE)

        assertEquals(FingerprintRow.Hidden, controller.fingerprintRow(context))
    }

    @Test
    fun gatewayIsReadOnEveryCall() {
        appLock.locked = true
        assertEquals(FingerprintRow.Available(isChecked = true), controller.fingerprintRow(context))

        gateway = FakeBiometricGateway(PasscodeBiometricAvailability.UNAVAILABLE)

        assertEquals(FingerprintRow.Hidden, controller.fingerprintRow(context))
    }

    @Test
    fun nullAppLockYieldsNothingToApplyNoToggleIntentAndVetoesFingerprint() {
        currentLock = null

        assertNull(controller.isPasscodeEnabled())
        assertNull(controller.fingerprintRow(context))
        assertNull(controller.togglePasscodeIntent(context))
        assertFalse(controller.onFingerprintSwitchChanged(true))
        assertFalse(controller.onFingerprintSwitchChanged(false))
    }

    @Test
    fun appLockInstalledAfterCreationIsPickedUp() {
        currentLock = null
        assertNull(controller.isPasscodeEnabled())
        assertNull(controller.fingerprintRow(context))

        currentLock = appLock

        assertEquals(false, controller.isPasscodeEnabled())
        assertEquals(FingerprintRow.Hidden, controller.fingerprintRow(context))
    }

    @Test
    fun toggleIntentEnablesWhenUnlockedAndDisablesWhenLocked() {
        val enable = controller.togglePasscodeIntent(context)!!
        assertEquals(PasscodeManagePasswordActivity::class.java.name, enable.component?.className)
        assertEquals(
            PasscodeSettingsController.ENABLE_PASSLOCK,
            enable.getIntExtra(PasscodeManagePasswordActivity.KEY_TYPE, -1),
        )
        assertFalse(enable.hasExtra(AbstractPasscodeKeyboardActivity.KEY_MESSAGE))

        appLock.locked = true
        val disable = controller.togglePasscodeIntent(context)!!
        assertEquals(
            PasscodeSettingsController.DISABLE_PASSLOCK,
            disable.getIntExtra(PasscodeManagePasswordActivity.KEY_TYPE, -1),
        )
    }

    @Test
    fun changeIntentAsksForTheOldPasscodeEvenWithoutAppLock() {
        currentLock = null

        val intent = controller.changePasscodeIntent(context)

        assertEquals(PasscodeManagePasswordActivity::class.java.name, intent.component?.className)
        assertEquals(
            PasscodeSettingsController.CHANGE_PASSWORD,
            intent.getIntExtra(PasscodeManagePasswordActivity.KEY_TYPE, -1),
        )
        assertEquals(
            context.getString(R.string.passcode_enter_old_passcode),
            intent.getStringExtra(AbstractPasscodeKeyboardActivity.KEY_MESSAGE),
        )
    }

    @Test
    fun fingerprintSwitchOnReturnsTheLocksEnableResult() {
        appLock.enableResult = true
        assertTrue(controller.onFingerprintSwitchChanged(true))
        assertEquals(1, appLock.enableCalls)
        assertEquals(0, appLock.disableCalls)

        appLock.enableResult = false
        assertFalse(controller.onFingerprintSwitchChanged(true))
        assertEquals(2, appLock.enableCalls)
    }

    @Test
    fun fingerprintSwitchOffReturnsTheLocksDisableResult() {
        appLock.disableResult = true
        assertTrue(controller.onFingerprintSwitchChanged(false))

        appLock.disableResult = false
        assertFalse(controller.onFingerprintSwitchChanged(false))
        assertEquals(2, appLock.disableCalls)
        assertEquals(0, appLock.enableCalls)
    }

    @Test
    fun onlyAnOkManagePasscodeResultRefreshes() {
        assertTrue(controller.shouldRefreshAfterManagePasscode(Activity.RESULT_OK))
        assertFalse(controller.shouldRefreshAfterManagePasscode(Activity.RESULT_CANCELED))
        assertFalse(controller.shouldRefreshAfterManagePasscode(Activity.RESULT_FIRST_USER))
    }

    @Test
    fun constantsKeepTheirValuesForPasscodeManagePasswordActivity() {
        assertEquals(0, PasscodePreferenceFragmentCompat.ENABLE_PASSLOCK)
        assertEquals(1, PasscodePreferenceFragmentCompat.DISABLE_PASSLOCK)
        assertEquals(2, PasscodePreferenceFragmentCompat.CHANGE_PASSWORD)
        assertEquals("should-inflate", PasscodePreferenceFragmentCompat.KEY_SHOULD_INFLATE)
    }

    private class FakeAppLock : AbstractAppLock() {
        var locked = false
        var fingerprintEnabled = true
        var enableResult = true
        var disableResult = true
        var enableCalls = 0
        var disableCalls = 0

        override fun isFingerprintEnabled(): Boolean = fingerprintEnabled

        override fun enableFingerprint(): Boolean {
            enableCalls++
            return enableResult
        }

        override fun disableFingerprint(): Boolean {
            disableCalls++
            return disableResult
        }

        override fun enable() = Unit
        override fun disable() = Unit
        override fun forcePasswordLock() = Unit
        override fun verifyPassword(password: String?): Boolean = false
        override fun isPasswordLocked(): Boolean = locked
        override fun setPassword(password: String?): Boolean = false
        override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
