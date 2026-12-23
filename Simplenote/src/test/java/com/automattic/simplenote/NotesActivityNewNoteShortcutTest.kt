package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.Executor

/** The "New note" shortcut makes one note, however often the screen that it opened is built. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityNewNoteShortcutTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val user = User().apply {
        accessToken = "token"
        status = User.Status.AUTHORIZED
    }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val controllers = mutableListOf<ActivityController<NotesActivity>>()

    // The test graph's note bucket is an empty mock, made anew for each screen.
    private val newNoteStub = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentAttached(manager: FragmentManager, fragment: Fragment, context: Context) {
            val note = mock<Note> { on { simperiumKey } doReturn "new-note" }
            (fragment as? NoteListFragment)?.let { whenever(it.notesBucket.newObject()).thenReturn(note) }
        }
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        // The shortcut makes no note for a user the server hasn't authorized.
        ScreenshotDataOverrides.simperium = simperium
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        controllers.asReversed().filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        ScreenshotDataOverrides.simperium = null
    }

    @Test
    fun aRebuiltScreenDoesNotMakeAnotherNote() {
        val first = launch(shortcutIntent())
        assertEquals(1, newNotes(first.get()))

        // What process death or a recreation leaves: the saved state and the same intent.
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val rebuilt = launch(shortcutIntent(), state)

        assertEquals(0, newNotes(rebuilt.get()))
    }

    @Test
    fun openingTheShortcutAgainFromRecentsDoesNotMakeAnotherNote() {
        val controller = launch(shortcutIntent().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))

        assertEquals(0, newNotes(controller.get()))
    }

    private fun shortcutIntent() =
        Intent(context, NotesActivity::class.java).setAction(NoteListFragment.ACTION_NEW_NOTE)

    private fun launch(intent: Intent, state: Bundle? = null): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent)
        controller.get().supportFragmentManager.registerFragmentLifecycleCallbacks(newNoteStub, false)
        if (state == null) controller.setup() else controller.setup(state)
        controllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    /** The editors opened for a new note since the last call. */
    private fun newNotes(activity: NotesActivity): Int =
        generateSequence { shadowOf(activity).nextStartedActivityForResult }
            .count { it.intent.getBooleanExtra(NoteEditorFragment.ARG_NEW_NOTE, false) }
}
