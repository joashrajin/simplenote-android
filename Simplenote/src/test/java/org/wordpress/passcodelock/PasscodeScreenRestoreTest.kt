package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.biometric.BiometricPrompt
import androidx.core.app.AppLocalesStorageHelper
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The unlock screen after the system has rebuilt it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class PasscodeScreenRestoreTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val gateway = RealPromptGateway()

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()

        val appLock = DefaultAppLock(application)
        appLock.setPassword("1234")
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = gateway
    }

    @After
    fun tearDown() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        AppLockManager.getInstance().setCurrentAppLock(null)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_UNSPECIFIED)
    }

    @Test
    fun aPromptThatOpenedByItselfUnlocksTheRebuiltScreen() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertEquals(1, gateway.promptCount)

        controller.recreate()
        succeed(controller.get())

        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun aPromptFromTheFingerprintButtonUnlocksTheRebuiltScreen() {
        PasscodePreferenceStore.from(application).setPinChosen(true)
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        assertEquals(0, gateway.promptCount)
        controller.get().findViewById<View>(R.id.image_fingerprint).performClick()
        assertEquals(1, gateway.promptCount)

        controller.recreate()
        succeed(controller.get())

        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun aPromptClosedForTheKeypadStaysClosedOnTheRebuiltScreen() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup()
        callbackFor(controller.get()).onAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Use PIN")
        assertEquals(1, gateway.promptCount)

        controller.recreate()

        assertEquals(1, gateway.promptCount)
    }

    @Test
    @Config(sdk = [32])
    fun theUnlockScreenHasTheAppLanguageInANewProcess() {
        // What a new process finds on disk: no other screen has read it yet.
        AppLocalesStorageHelper.persistLocales(application, "fr")

        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        assertEquals("fr", activity.resources.configuration.locales.toLanguageTags())
    }

    @Test
    fun theUnlockScreenIsDarkInANewProcessWhenTheAppIs() {
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putString(PrefUtils.PREF_THEME, "1").commit()
        // What a new process starts with: no other screen has set the night mode yet.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_UNSPECIFIED)

        val activity = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

        assertEquals(
            Configuration.UI_MODE_NIGHT_YES,
            activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        )
    }

    /** Calls what androidx.biometric itself would call for the activity on screen. */
    private fun succeed(activity: FragmentActivity) {
        callbackFor(activity).onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun callbackFor(activity: FragmentActivity): BiometricPrompt.AuthenticationCallback {
        @Suppress("UNCHECKED_CAST")
        val type = Class.forName("androidx.biometric.BiometricViewModel") as Class<ViewModel>
        val viewModel = ViewModelProvider(activity)[type]
        return type.declaredMethods.single {
            it.parameterCount == 0 && it.returnType == BiometricPrompt.AuthenticationCallback::class.java
        }.apply { isAccessible = true }.invoke(viewModel) as BiometricPrompt.AuthenticationCallback
    }

    /** Registers the callback with the real library, without opening the system's prompt. */
    private class RealPromptGateway : PasscodeBiometricGateway {
        var promptCount = 0

        override fun availability(context: Context) = PasscodeBiometricAvailability.AVAILABLE

        override fun canAuthenticate(context: Context) = true

        override fun authenticate(
            activity: FragmentActivity,
            promptInfo: BiometricPrompt.PromptInfo,
            callback: BiometricPrompt.AuthenticationCallback,
        ) {
            promptCount++
            BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        }
    }
}
