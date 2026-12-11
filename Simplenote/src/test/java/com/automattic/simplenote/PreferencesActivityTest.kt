package com.automattic.simplenote

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.WindowManager
import androidx.appcompat.app.ActionBar
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodePreferenceFragmentCompat

/**
 * Pins what PreferencesActivity sets up in onCreate: its manifest entry, the toolbar as the up-enabled action bar
 * titled Settings, one transaction adding the settings fragment then the non-inflating passcode fragment into the
 * preferences container under fixed tags, and the edge-to-edge insets wiring of root, toolbar and container.
 *
 * onStart and onResume run with the fragment's injected Simperium, bucket and repositories swapped for mocks before
 * the fragment's onActivityCreated reads them, as in PreferencesFragmentTest, and with a mocked app lock: onStart hands
 * the settings screen's passcode rows to the passcode fragment, and onResume sets FLAG_SECURE from the passcode lock.
 * The saved-state path is not driven.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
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

    // AppLockManager is a process-wide singleton; clear the mock so it can't leak into later tests.
    @After
    fun tearDown() {
        AppLockManager.getInstance().setCurrentAppLock(null)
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
    fun toolbarIsTheUpEnabledActionBarTitledSettings() {
        val activity = create()

        val actionBar = activity.supportActionBar!!
        assertEquals(context.getString(R.string.settings), activity.title.toString())
        assertTrue(actionBar.displayOptions and ActionBar.DISPLAY_HOME_AS_UP != 0)
        assertSame(activity.findViewById<Toolbar>(R.id.toolbar).title, actionBar.title)
    }

    @Test
    fun addsTheSettingsThenTheNonInflatingPasscodeFragmentIntoTheContainer() {
        val activity = create()
        val fragmentManager = activity.supportFragmentManager
        fragmentManager.executePendingTransactions()

        val fragments = fragmentManager.fragments
        assertEquals(2, fragments.size)
        val preferences = fragments[0]
        val passcode = fragments[1]
        assertTrue(preferences is PreferencesFragment)
        assertTrue(passcode is PasscodePreferenceFragmentCompat)
        assertEquals("tag_preferences", preferences.tag)
        assertEquals("tag_passcode", passcode.tag)
        assertEquals(R.id.preferences_container, preferences.id)
        assertEquals(R.id.preferences_container, passcode.id)

        val passcodeArgs = passcode.requireArguments()
        assertEquals(setOf(PasscodePreferenceFragmentCompat.KEY_SHOULD_INFLATE), passcodeArgs.keySet())
        assertFalse(passcodeArgs.getBoolean(PasscodePreferenceFragmentCompat.KEY_SHOULD_INFLATE, true))
        assertEquals(null, preferences.arguments)
    }

    @Test
    fun insetsPadTheRootSidesTheToolbarTopAndTheContainerBottom() {
        val activity = create()
        val root = activity.findViewById<View>(R.id.main_parent_view)
        val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
        val container = activity.findViewById<View>(R.id.preferences_container)

        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(11, 22, 33, 44))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, insets)

        assertEquals(
            listOf(11, 0, 33, 0),
            listOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        )
        assertEquals(22, (toolbar.layoutParams as MarginLayoutParams).topMargin)
        assertEquals(44, container.paddingBottom)
    }

    @Test
    fun onStartHandsTheSettingsPasscodeRowsToThePasscodeFragment() {
        val activity = launch().get()
        val fragments = activity.supportFragmentManager
        val preferences = fragments.findFragmentByTag("tag_preferences") as PreferencesFragment
        val passcode = fragments.findFragmentByTag("tag_passcode") as PasscodePreferenceFragmentCompat

        val toggle = preferences.findPreference<Preference>(context.getString(R.string.pref_key_passcode_toggle))!!
        val change = preferences.findPreference<Preference>(context.getString(R.string.pref_key_change_passcode))!!
        val fingerprintKey = context.getString(R.string.pref_key_fingerprint_unlock)
        val fingerprint = preferences.findPreference<SwitchPreferenceCompat>(fingerprintKey)!!
        assertSame(passcode, toggle.onPreferenceClickListener)
        assertSame(passcode, change.onPreferenceClickListener)
        assertEquals(context.getString(R.string.passcode_turn_on), toggle.title)
        assertFalse(change.isEnabled)
        assertFalse(fingerprint.isVisible)
    }

    @Test
    fun onResumeSetsFlagSecureOnlyWhilePasscodeLocked() {
        whenever(appLock.isPasswordLocked()).thenReturn(true)
        val controller = launch()
        assertTrue(controller.get().isSecure())

        whenever(appLock.isPasswordLocked()).thenReturn(false)
        controller.pause().resume()
        assertFalse(controller.get().isSecure())

        whenever(appLock.isPasswordLocked()).thenReturn(true)
        controller.pause().resume()
        assertTrue(controller.get().isSecure())
    }

    private fun create(): PreferencesActivity =
        Robolectric.buildActivity(PreferencesActivity::class.java).create().get()

    private fun launch(): ActivityController<PreferencesActivity> {
        val controller = Robolectric.buildActivity(PreferencesActivity::class.java).create()
        val activity = controller.get()
        activity.supportFragmentManager.executePendingTransactions()
        val fragment = activity.supportFragmentManager.findFragmentByTag("tag_preferences") as PreferencesFragment
        fragment.mSimperium = simperium
        fragment.mPreferencesBucket = preferencesBucket
        fragment.notesRepository = mock<NotesRepository>()
        fragment.tagsRepository = mock<TagsRepository>()
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun PreferencesActivity.isSecure(): Boolean =
        window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}
