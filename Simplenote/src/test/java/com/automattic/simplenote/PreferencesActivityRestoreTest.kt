package com.automattic.simplenote

import android.os.Bundle
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.preference.ListPreference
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.PasscodePreferenceFragmentCompat

/** PreferencesActivity restoring saved state, its own and that of the screens made of fragments before it. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = SETTINGS_TALL)
class PreferencesActivityRestoreTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferencesBucket = mock<Bucket<Preferences>> {
        on { get(PREFERENCES_OBJECT_KEY) } doReturn mock<Preferences>()
    }
    private val settings =
        SettingsRobot(simperium, preferencesBucket, mock<NotesRepository>(), mock<TagsRepository>())
    private lateinit var restoredActivity: PreferencesActivity

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        SettingsRobot.reset()
    }

    @Test
    fun savedStateWithoutFragmentsOpensSettings() {
        settings.launch()
        saveAndClose()

        restore(Bundle())

        assertSettingsOpen()
    }

    @Test
    fun recreationOpensSettingsAgain() {
        settings.launch()

        restore(saveAndClose())

        assertSettingsOpen()
    }

    // What 2.40 and the screen before this one saved: both fragments in their container
    @Test
    fun stateOfTheFragmentScreenOpensSettingsWithoutItsFragments() {
        settings.launch()
        addOldFragments()

        restore(saveAndClose())

        assertSettingsOpen()
    }

    @Test
    fun stateOfTheFragmentScreenWithAListDialogOpenOpensSettingsWithoutIt() {
        settings.launch()
        val preferences = addOldFragments()
        preferences.onDisplayPreferenceDialog(preferences.findPreference<ListPreference>("pref_key_theme")!!)
        preferences.parentFragmentManager.executePendingTransactions()
        assertNotNull(SettingsRobot.latestDialogOrNull())

        restore(saveAndClose())

        assertSettingsOpen()
        assertNull(SettingsRobot.latestDialogOrNull())
    }

    @Test
    fun stateNamingAFragmentThatCannotBeBuiltOpensSettings() {
        settings.launch()
        settings.activity.supportFragmentManager.beginTransaction()
            .add(Unbuildable("needs an argument"), "unbuildable")
            .commitNow()

        restore(saveAndClose())

        assertSettingsOpen()
    }

    @Test
    fun anOpenListComesBackAfterTheActivityIsRebuilt() {
        settings.launch()
        settings.tap("pref_key_theme")

        restore(saveAndClose())

        assertEquals(3, SettingsRobot.latestDialog().options().size)
    }

    @Test
    fun aClosedListStaysClosed() {
        settings.launch()
        settings.choose("pref_key_theme", "1")

        restore(saveAndClose())

        assertNull(SettingsRobot.latestDialogOrNull())
    }

    @Test
    fun theUnsyncedNotesWarningComesBackAfterTheActivityIsRebuilt() {
        settings.launch()
        SettingsRobot.answerUnsyncedNotesCheck(settings.activity, true)

        restore(saveAndClose())

        assertEquals(
            restoredActivity.getString(R.string.unsynced_notes_message),
            SettingsRobot.latestDialog().message,
        )
    }

    private fun addOldFragments(): PreferencesFragment {
        val activity = settings.activity
        val container = FrameLayout(activity).apply { id = R.id.preferences_container }
        activity.findViewById<ViewGroup>(android.R.id.content).addView(container)
        val preferences = PreferencesFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(R.id.preferences_container, preferences, "tag_preferences")
            .add(R.id.preferences_container, PasscodePreferenceFragmentCompat(), "tag_passcode")
            .commitNow()
        idle()
        return preferences
    }

    private fun saveAndClose(): Bundle {
        val state = Bundle()
        settings.controller.saveInstanceState(state).pause().stop().destroy()
        idle()
        return state
    }

    private fun restore(state: Bundle) {
        val controller = Robolectric.buildActivity(PreferencesActivity::class.java).create(state)
        restoredActivity = controller.get()
        controller.start().restoreInstanceState(state).resume().visible()
        idle()
    }

    private fun assertSettingsOpen() {
        assertTrue(restoredActivity.supportFragmentManager.fragments.isEmpty())
        assertEquals(restoredActivity.getString(R.string.settings), restoredActivity.title.toString())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    class Unbuildable(private val argument: String) : Fragment() {
        override fun toString() = argument
    }
}
