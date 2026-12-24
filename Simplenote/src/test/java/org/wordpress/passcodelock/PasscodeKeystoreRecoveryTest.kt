package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Looper
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricPrompt
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * A passcode stored as a Keystore HMAC can't be checked once its key is lost. The lock must stay
 * on (fail closed), but the unlock screen offers logging out, behind a confirmation, as the way out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeKeystoreRecoveryTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dedicatedPrefs: SharedPreferences
    private lateinit var defaultPrefs: SharedPreferences
    private val keyProvider = InMemoryKeyProvider()

    @Before
    fun setUp() {
        defaultPrefs = PreferenceManager.getDefaultSharedPreferences(application)
        dedicatedPrefs = application.getSharedPreferences(
            PasscodePreferenceStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        defaultPrefs.edit().clear().commit()
        dedicatedPrefs.edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @After
    fun tearDown() {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    @Test
    fun verifierTellsMissingKeyApartFromWrongPin() {
        val verifier = PasscodeHmacVerifier(keyProvider)
        val encoded = verifier.createVerifier(PIN)!!

        assertEquals(PasscodeHmacVerifier.VerifyResult.MATCH, verifier.checkPassword(PIN, encoded))
        assertEquals(PasscodeHmacVerifier.VerifyResult.MISMATCH, verifier.checkPassword(WRONG_PIN, encoded))
        assertEquals(PasscodeHmacVerifier.VerifyResult.MISMATCH, verifier.checkPassword(PIN, "v1:!!!:!!!"))
        assertEquals(PasscodeHmacVerifier.KeyState.USABLE, verifier.checkKey())

        keyProvider.deleteKey()

        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, verifier.checkPassword(PIN, encoded))
        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, verifier.checkPassword(WRONG_PIN, encoded))
        assertFalse(verifier.verify(PIN, encoded))
        assertEquals(PasscodeHmacVerifier.KeyState.LOST, verifier.checkKey())
    }

    @Test
    fun verifierTreatsOnlyPermanentKeystoreErrorsAsLostKey() {
        val verifier = PasscodeHmacVerifier(keyProvider)
        val encoded = verifier.createVerifier(PIN)!!

        keyProvider.alwaysFail = KeyStoreException("Simulated transient Keystore failure")
        assertEquals(PasscodeHmacVerifier.VerifyResult.CHECK_FAILED, verifier.checkPassword(PIN, encoded))
        assertFalse(verifier.verify(PIN, encoded))
        assertEquals("A transient error isn't a lost key", PasscodeHmacVerifier.KeyState.FAILING, verifier.checkKey())

        val permanentFailures = listOf(
            KeyPermanentlyInvalidatedException("Simulated invalidated key"),
            UnrecoverableKeyException("Simulated unrecoverable key"),
            InvalidKeyException(UnrecoverableKeyException("Simulated unrecoverable key")),
        )
        permanentFailures.forEach { failure ->
            keyProvider.alwaysFail = failure
            val message = failure.toString()
            assertEquals(
                message,
                PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE,
                verifier.checkPassword(PIN, encoded),
            )
            assertEquals(message, PasscodeHmacVerifier.KeyState.LOST, verifier.checkKey())
        }
    }

    @Test
    fun verifierRetriesTransientKeystoreErrorOnceButNotPermanentOne() {
        val verifier = PasscodeHmacVerifier(keyProvider)
        val encoded = verifier.createVerifier(PIN)!!

        keyProvider.failNext(KeyStoreException("Simulated transient Keystore failure"))
        assertEquals(PasscodeHmacVerifier.VerifyResult.MATCH, verifier.checkPassword(PIN, encoded))
        assertEquals(2, keyProvider.getKeyCalls)

        keyProvider.failNext(KeyStoreException("Simulated transient Keystore failure"))
        assertEquals(PasscodeHmacVerifier.KeyState.USABLE, verifier.checkKey())

        keyProvider.failNext(KeyStoreException("first"), KeyStoreException("second"))
        assertEquals(PasscodeHmacVerifier.VerifyResult.CHECK_FAILED, verifier.checkPassword(PIN, encoded))
        assertEquals(2, keyProvider.getKeyCalls)

        keyProvider.failNext(KeyPermanentlyInvalidatedException("Simulated invalidated key"))
        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, verifier.checkPassword(PIN, encoded))
        assertEquals(1, keyProvider.getKeyCalls)
    }

    @Test
    fun appLockReportsUnavailableKeyOnlyForHmacPasscodeAndStaysLocked() {
        val appLock = createAppLock()
        assertFalse("No passcode set", appLock.isPasscodeKeyUnavailable())

        assertTrue(appLock.setPassword(PIN))
        assertFalse(appLock.isPasscodeKeyUnavailable())

        keyProvider.deleteKey()

        assertTrue(appLock.isPasscodeKeyUnavailable())
        assertTrue("Lock must stay on when the key is lost", appLock.isPasswordLocked())
        assertFalse(appLock.verifyPassword(PIN))
    }

    @Test
    fun appLockDoesNotReportUnavailableKeyForLegacyPasscode() {
        defaultPrefs.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, PIN.hashCode()).commit()
        val appLock = createAppLock()

        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.isPasscodeKeyUnavailable())
    }

    @Test
    fun unlockScreenWithWorkingKeyRejectsWrongPinWithoutRecoveryOption() {
        val appLock = createAppLock(canSignOut = true)
        assertTrue(appLock.setPassword(PIN))

        val activity = launchUnlock()
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcodelock_prompt_message), prompt(activity))

        enterPin(activity, WRONG_PIN)

        assertFalse(activity.isFinishing)
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcode_wrong_passcode), ShadowToast.getTextOfLatestToast())
        assertEquals(0, appLock.signOutCount)

        enterPin(activity, PIN)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun unlockScreenOffersLogOutWhenKeyIsMissingAndConfirmingSignsOut() {
        val appLock = createAppLock(canSignOut = true)
        assertTrue(appLock.setPassword(PIN))
        keyProvider.deleteKey()

        val activity = launchUnlock()
        assertEquals(View.VISIBLE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcode_key_unavailable_message), prompt(activity))

        // The right PIN still can't unlock: the lock fails closed.
        enterPin(activity, PIN)
        assertFalse(activity.isFinishing)
        assertEquals(
            application.getString(R.string.passcode_key_unavailable_message),
            ShadowToast.getTextOfLatestToast(),
        )

        recoveryButton(activity).performClick()
        val dialog = latestAlertDialog()
        assertEquals(0, appLock.signOutCount)

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, appLock.signOutCount)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun cancellingLogOutDialogKeepsLockAndDoesNotSignOut() {
        val appLock = createAppLock(canSignOut = true)
        assertTrue(appLock.setPassword(PIN))
        keyProvider.deleteKey()

        val activity = launchUnlock()
        recoveryButton(activity).performClick()
        val dialog = latestAlertDialog()

        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(dialog.isShowing)
        assertEquals(0, appLock.signOutCount)
        assertFalse(activity.isFinishing)
        assertTrue(appLock.isPasswordLocked())
    }

    @Test
    fun unlockScreenAsksToTryAgainAfterTransientKeystoreError() {
        val appLock = createAppLock(canSignOut = true)
        assertTrue(appLock.setPassword(PIN))
        keyProvider.alwaysFail = KeyStoreException("Simulated transient Keystore failure")

        val activity = launchUnlock()
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcodelock_prompt_message), prompt(activity))

        enterPin(activity, PIN)

        assertFalse(activity.isFinishing)
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcode_check_failed), ShadowToast.getTextOfLatestToast())

        keyProvider.alwaysFail = null
        enterPin(activity, PIN)
        assertTrue(activity.isFinishing)
        assertEquals(0, appLock.signOutCount)
    }

    @Test
    fun aKeyErrorThatLastsOverThreeAppStartsOffersLogOut() {
        assertTrue(createAppLock(canSignOut = true).setPassword(PIN))
        keyProvider.alwaysFail = KeyStoreException("Simulated lasting Keystore failure")

        repeat(2) { assertEquals(View.GONE, startAppAndEnterPinTwice()) }
        assertEquals(View.VISIBLE, startAppAndEnterPinTwice())
    }

    @Test
    fun aKeyErrorThatPassesStartsTheCountAgain() {
        assertTrue(createAppLock(canSignOut = true).setPassword(PIN))
        val failure = KeyStoreException("Simulated passing Keystore failure")

        keyProvider.alwaysFail = failure
        repeat(2) { assertEquals(View.GONE, startAppAndEnterPinTwice()) }

        keyProvider.alwaysFail = null
        assertTrue(createAppLock(canSignOut = true).verifyPassword(PIN))

        keyProvider.alwaysFail = failure
        repeat(2) { assertEquals(View.GONE, startAppAndEnterPinTwice()) }
    }

    @Test
    fun aNewPasscodeStartsTheCountAgain() {
        assertTrue(createAppLock(canSignOut = true).setPassword(PIN))
        val failure = KeyStoreException("Simulated passing Keystore failure")

        keyProvider.alwaysFail = failure
        repeat(2) { assertEquals(View.GONE, startAppAndEnterPinTwice()) }

        assertTrue(createAppLock(canSignOut = true).setPassword(PIN))
        repeat(2) { assertEquals(View.GONE, startAppAndEnterPinTwice()) }
    }

    /** A new lock stands for a new process. Returns the visibility of the log out button. */
    private fun startAppAndEnterPinTwice(): Int {
        createAppLock(canSignOut = true)
        val activity = launchUnlock()
        repeat(2) { enterPin(activity, PIN) }
        assertFalse(activity.isFinishing)
        return recoveryButton(activity).visibility
    }

    @Test
    fun unlockScreenPointsToFingerprintInsteadOfLogOutWhenBiometricWorks() {
        val fakeGateway = FakeBiometricGateway(available = true)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = fakeGateway
        val appLock = createAppLock(canSignOut = true)
        assertTrue(appLock.setPassword(PIN))
        assertTrue(appLock.enableFingerprint())
        keyProvider.deleteKey()
        // With no PIN able to match, the prompt opens by itself even once the PIN was chosen.
        PasscodePreferenceStore.from(application).setPinChosen(true)

        val activity = launchUnlock()
        val biometricMessage = application.getString(R.string.passcode_key_unavailable_biometric_message)
        assertEquals(1, fakeGateway.promptCount)
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(biometricMessage, prompt(activity))

        fakeGateway.lastCallback!!.onAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Use PIN")
        enterPin(activity, PIN)

        assertFalse(activity.isFinishing)
        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(biometricMessage, ShadowToast.getTextOfLatestToast())
        assertEquals(0, appLock.signOutCount)

        fakeGateway.lastCallback!!.onAuthenticationSucceeded(mock(BiometricPrompt.AuthenticationResult::class.java))
        assertTrue(activity.isFinishing)
        assertEquals(0, appLock.signOutCount)
    }

    @Test
    fun unlockScreenHidesRecoveryWhenAppCannotSignOut() {
        val appLock = createAppLock(canSignOut = false)
        assertTrue(appLock.setPassword(PIN))
        keyProvider.deleteKey()

        val activity = launchUnlock()

        assertEquals(View.GONE, recoveryButton(activity).visibility)
        assertEquals(application.getString(R.string.passcodelock_prompt_message), prompt(activity))
    }

    private fun createAppLock(canSignOut: Boolean = false): RecordingAppLock {
        val store = PasscodePreferenceStore(dedicatedPrefs, defaultPrefs) { keyProvider.deleteKey() }
        return RecordingAppLock(application, store, PasscodeHmacVerifier(keyProvider), canSignOut).also {
            it.disableFingerprint()
            AppLockManager.getInstance().setCurrentAppLock(it)
        }
    }

    private fun launchUnlock(): PasscodeUnlockActivity =
        Robolectric.buildActivity(PasscodeUnlockActivity::class.java).setup().get()

    private fun recoveryButton(activity: Activity): View =
        activity.findViewById(R.id.passcode_log_out_to_reset)

    private fun prompt(activity: Activity): String =
        activity.findViewById<TextView>(R.id.passcodelock_prompt).text.toString()

    private fun enterPin(activity: Activity, pin: String) {
        val buttons = mapOf(
            '0' to R.id.button0, '1' to R.id.button1, '2' to R.id.button2, '3' to R.id.button3,
            '4' to R.id.button4, '5' to R.id.button5, '6' to R.id.button6, '7' to R.id.button7,
            '8' to R.id.button8, '9' to R.id.button9,
        )
        pin.forEach { digit -> activity.findViewById<View>(buttons.getValue(digit)).performClick() }
    }

    private fun latestAlertDialog(): AlertDialog {
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog.isShowing)
        return dialog as AlertDialog
    }

    private class RecordingAppLock(
        app: Application,
        store: PasscodePreferenceStore,
        verifier: PasscodeHmacVerifier,
        private val canSignOut: Boolean,
    ) : DefaultAppLock(app, store, verifier, System::currentTimeMillis) {
        var signOutCount = 0

        override fun canSignOutToResetPasscode(): Boolean = canSignOut

        override fun signOutToResetPasscode(activity: Activity) {
            signOutCount++
        }
    }

    private class InMemoryKeyProvider : PasscodeKeyProvider {
        private var key: SecretKey? = null
        private val pendingFailures = ArrayDeque<Exception>()

        /** Thrown by every [getKey] call while set. */
        var alwaysFail: Exception? = null

        /** [getKey] calls since the last [failNext]. */
        var getKeyCalls = 0
            private set

        /** Makes the next [getKey] calls throw these, in order. */
        fun failNext(vararg failures: Exception) {
            getKeyCalls = 0
            pendingFailures.addAll(failures)
        }

        override fun getOrCreateKey(): SecretKey = key ?: generateKey().also { key = it }

        override fun getKey(): SecretKey? {
            getKeyCalls++
            alwaysFail?.let { throw it }
            pendingFailures.removeFirstOrNull()?.let { throw it }
            return key
        }

        override fun deleteKey() {
            key = null
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance(PasscodeHmacVerifier.HMAC_ALGORITHM).run {
                init(256)
                generateKey()
            }
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
    }
}
