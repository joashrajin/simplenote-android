package org.wordpress.passcodelock

import android.app.Application
import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.automattic.simplenote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Verifies AppCompat's pre-13 app language reaches the passcode screens via ThemedAppCompatActivity. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32])
class PasscodeAppLanguageTest {
    @After
    fun tearDown() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun appLanguageReachesThePasscodeScreens() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("fr"))

        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).create()
        val activity = controller.get()

        assertEquals("fr", activity.resources.configuration.locales[0].toLanguageTag())
        assertEquals("Entrer ancien code d'accès", activity.getString(R.string.passcode_enter_old_passcode))
        controller.destroy()
    }

    @Test
    fun withoutAnAppLanguageThePasscodeScreensFollowTheSystem() {
        val controller = Robolectric.buildActivity(PasscodeUnlockActivity::class.java).create()
        val activity = controller.get()

        assertEquals("Enter your old passcode", activity.getString(R.string.passcode_enter_old_passcode))
        controller.destroy()
    }
}
