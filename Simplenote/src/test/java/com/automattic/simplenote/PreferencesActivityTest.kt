package com.automattic.simplenote

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager

/**
 * Pins what PreferencesActivity sets up: its manifest entry, the title and up arrow, that it holds no fragments, the
 * passcode rows it shows, and FLAG_SECURE from the passcode lock.
 *
 * It runs with mocked Simperium, bucket and repositories, provided by [SettingsRobot] as in PreferencesFragmentTest,
 * and with a mocked app lock.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = SETTINGS_TALL)
class PreferencesActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferencesBucket = mock<Bucket<Preferences>> {
        on { get(PREFERENCES_OBJECT_KEY) } doReturn mock<Preferences>()
    }
    private val appLock = mock<AbstractAppLock>()

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        AppLockManager.getInstance().setCurrentAppLock(appLock)
    }

    // AppLockManager is a process-wide singleton; reset() clears the mock so it can't leak into later tests.
    @After
    fun tearDown() {
        SettingsRobot.reset()
    }

    @Test
    fun manifestEntryKeepsItsConfigChangesParentAndTheme() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, PreferencesActivity::class.java), 0)

        val handled = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
            ActivityInfo.CONFIG_SCREEN_SIZE
        assertEquals(handled, info.configChanges and handled)
        assertEquals(NotesActivity::class.java.name, info.parentActivityName)
        assertEquals(R.style.Theme_Simplestyle, info.theme)
    }

    @Test
    fun isTitledSettingsAndHasAnUpArrow() {
        val settings = launch()
        assertEquals(context.getString(R.string.settings), settings.activity.title.toString())

        assertTrue(settings.hasUpArrow())
    }

    @Test
    fun holdsNoFragments() {
        val activity = launch().activity
        activity.supportFragmentManager.executePendingTransactions()

        assertTrue(activity.supportFragmentManager.fragments.isEmpty())
    }

    @Test
    fun withoutAPasscodeOffersToTurnItOnAndNothingElse() {
        val settings = launch()

        assertEquals(context.getString(R.string.passcode_turn_on), settings.title("turn_passcode_on_off"))
        assertFalse(settings.isEnabled("change_passcode"))
        assertFalse(settings.isShown("fingerprint_unlock"))
    }

    @Test
    fun onResumeSetsFlagSecureOnlyWhilePasscodeLocked() {
        whenever(appLock.isPasswordLocked()).thenReturn(true)
        val controller = launch().controller
        assertTrue(controller.get().isSecure())

        whenever(appLock.isPasswordLocked()).thenReturn(false)
        controller.pause().resume()
        assertFalse(controller.get().isSecure())

        whenever(appLock.isPasswordLocked()).thenReturn(true)
        controller.pause().resume()
        assertTrue(controller.get().isSecure())
    }

    private fun launch() =
        SettingsRobot(simperium, preferencesBucket, mock<NotesRepository>(), mock<TagsRepository>()).apply { launch() }

    private fun PreferencesActivity.isSecure(): Boolean =
        window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}
