package com.automattic.simplenote

import android.app.Application
import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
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

    private fun launchNoteList(): ActivityController<NotesActivity> {
        val notes = Robolectric.buildActivity(NotesActivity::class.java).setup()
        noteLists += notes
        ScreenshotHarness.settle()
        return notes
    }

    private fun startedNoteLists(): List<Intent> = generateSequence { shadowOf(app).nextStartedActivity }
        .filter { it.component?.className == NotesActivity::class.java.name }
        .toList()
}
