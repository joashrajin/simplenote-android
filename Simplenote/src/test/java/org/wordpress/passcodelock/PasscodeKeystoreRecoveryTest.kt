package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.security.KeyStoreException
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
        assertTrue(verifier.isKeyUsable())

        keyProvider.deleteKey()

        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, verifier.checkPassword(PIN, encoded))
        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, verifier.checkPassword(WRONG_PIN, encoded))
        assertFalse(verifier.verify(PIN, encoded))
        assertFalse(verifier.isKeyUsable())
    }

    @Test
    fun verifierReportsKeystoreErrorAsKeyUnavailable() {
        val encoded = PasscodeHmacVerifier(keyProvider).createVerifier(PIN)!!
        val failingVerifier = PasscodeHmacVerifier(FailingKeyProvider())

        assertEquals(PasscodeHmacVerifier.VerifyResult.KEY_UNAVAILABLE, failingVerifier.checkPassword(PIN, encoded))
        assertFalse(failingVerifier.verify(PIN, encoded))
        assertFalse(failingVerifier.isKeyUsable())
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

        override fun getOrCreateKey(): SecretKey = key ?: generateKey().also { key = it }

        override fun getKey(): SecretKey? = key

        override fun deleteKey() {
            key = null
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance(PasscodeHmacVerifier.HMAC_ALGORITHM).run {
                init(256)
                generateKey()
            }
    }

    private class FailingKeyProvider : PasscodeKeyProvider {
        override fun getOrCreateKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun getKey(): SecretKey = throw KeyStoreException("Simulated Keystore failure")
        override fun deleteKey() = throw KeyStoreException("Simulated Keystore failure")
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9999"
    }
}
