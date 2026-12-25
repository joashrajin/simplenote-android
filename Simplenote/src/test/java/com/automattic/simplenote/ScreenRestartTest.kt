package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

/** What the note list starts when the app rebuilds its screens. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ScreenRestartTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val noteLists = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        noteLists.filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    // Below Android 13 AppCompat applies an app language by recreating every screen, stopped ones too.
    @Test
    @Config(sdk = [32])
    fun changingTheAppLanguageStartsNoNoteListOverSettings() {
        launchNoteList().pause().stop()
        startedNoteLists()

        try {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("fr"))
            ScreenshotHarness.settle()

            assertEquals(emptyList<Intent>(), startedNoteLists())
        } finally {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
            ScreenshotHarness.settle()
        }
    }

    @Test
    fun aThemeRestartWithTheAlternateIconStartsAnEnabledComponent() {
        val notes = launchNoteList()
        useAlternateIcon()
        while (shadowOf(notes.get()).nextStartedActivity != null) Unit

        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_BLACK)
            .commit()

        assertIsEnabled(shadowOf(notes.get()).nextStartedActivity)
    }

    @Test
    fun resettingThePasscodeWithTheAlternateIconStartsAnEnabledComponent() {
        useAlternateIcon()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        mockStatic(AuthUtils::class.java).use { authUtils ->
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            SimplenoteAppLock(app).signOutToResetPasscode(activity)
        }

        assertIsEnabled(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aThemeRestartDoesNotOpenAnOldNoteLinkAgain() {
        launchNoteList(noteLink())

        assertFalse(themeRestart().hasExtra(NotesActivity.KEY_OPEN_NOTE_ID))
    }

    // The system hands a recreated screen the intent it was started with.
    @Test
    fun aThemeRestartAfterARecreationDoesNotOpenAnOldNoteLinkAgain() {
        val state = Bundle()
        launchNoteList(noteLink()).pause().stop().saveInstanceState(state).destroy()
        val restored = Robolectric.buildActivity(NotesActivity::class.java, noteLink())
            .create(state).start().restoreInstanceState(state).postCreate(state).resume().visible()
        noteLists += restored
        ScreenshotHarness.settle()

        assertFalse(themeRestart().hasExtra(NotesActivity.KEY_OPEN_NOTE_ID))
    }

    @Test
    fun aNoteLinkNotYetOpenedSurvivesARecreation() {
        val state = Bundle()
        Robolectric.buildActivity(NotesActivity::class.java, noteLink()).create().saveInstanceState(state).destroy()

        val restored = Robolectric.buildActivity(NotesActivity::class.java, noteLink()).create(state)
        noteLists += restored

        assertEquals("linked-note", ReflectionHelpers.getField<String>(restored.get(), "mLinkedNoteId"))
    }

    // The first visit to Settings saves the Theme default while the note list is behind it.
    @Test
    fun aWriteThatShowsNothingNewRebuildsNothing() {
        writeTheme(null)
        val notes = launchNoteList()
        startedNoteLists()

        writeTheme("2")
        assertEquals(emptyList<Intent>(), startedNoteLists())
        notes.pause().stop()
        writeTheme("3")
        notes.restart().start().resume()

        assertEquals(emptyList<Intent>(), startedNoteLists())
    }

    // On a light phone this changes no picture, but the screen has to stay light when the phone turns dark.
    @Test
    fun aThemeThatStopsFollowingThePhoneRebuildsAtOnce() {
        writeTheme("2")
        launchNoteList()
        startedNoteLists()

        writeTheme("0")

        assertEquals(1, startedNoteLists().size)
    }

    @Test
    fun aThemeChangedBehindAScreenRebuildsItOnceOnReturn() {
        val notes = launchNoteList()
        startedNoteLists()
        notes.pause().stop()

        writeTheme("1")
        assertEquals(emptyList<Intent>(), startedNoteLists())
        notes.restart()

        assertEquals(1, startedNoteLists().size)
    }

    @Test
    fun aStyleChangedBehindAScreenRebuildsItOnceOnReturn() {
        val notes = launchNoteList()
        startedNoteLists()
        notes.pause().stop()

        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_BLACK)
            .commit()
        notes.restart()

        assertEquals(1, startedNoteLists().size)
    }

    @Test
    fun aThemeChangedAndChangedBackRebuildsNothing() {
        val notes = launchNoteList()
        startedNoteLists()
        notes.pause().stop()

        writeTheme("1")
        writeTheme("0")
        notes.restart().start().resume()

        assertEquals(emptyList<Intent>(), startedNoteLists())
    }

    private fun writeTheme(value: String?) {
        PreferenceManager.getDefaultSharedPreferences(app).edit().putString(PrefUtils.PREF_THEME, value).commit()
    }

    private fun noteLink() =
        Intent(app, NotesActivity::class.java).putExtra(NotesActivity.KEY_OPEN_NOTE_ID, "linked-note")

    private fun themeRestart(): Intent {
        startedNoteLists()
        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_BLACK)
            .commit()

        return startedNoteLists().single()
    }

    /** What Settings does to switch the icon. */
    private fun useAlternateIcon() {
        mapOf(
            NotesActivity::class.java.name to PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            "com.automattic.simplenote.NotesActivitySustainerAlias" to PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        ).forEach { (name, state) ->
            app.packageManager.setComponentEnabledSetting(ComponentName(app, name), state, PackageManager.DONT_KILL_APP)
        }
    }

    private fun assertIsEnabled(started: Intent) =
        assertNotNull(started.component?.className, app.packageManager.resolveActivity(started, 0))

    private fun launchNoteList(intent: Intent? = null): ActivityController<NotesActivity> {
        val notes = Robolectric.buildActivity(NotesActivity::class.java, intent).setup()
        noteLists += notes
        ScreenshotHarness.settle()
        return notes
    }

    private fun startedNoteLists(): List<Intent> = generateSequence { shadowOf(app).nextStartedActivity }
        .filter { it.component?.className == NotesActivity::class.java.name }
        .toList()
}
