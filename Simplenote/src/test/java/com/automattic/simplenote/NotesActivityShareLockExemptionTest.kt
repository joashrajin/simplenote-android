package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PrefUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock
import org.wordpress.passcodelock.PasscodeUnlockActivity

/**
 * Shared text exempts NotesActivity and NoteEditorActivity from the PIN lock before the note is
 * saved, and NoteEditorActivity.onPause clears it. These pin that the exemption fails closed
 * when the activity is stopped or gone before the save lands, so the editor never opens.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityShareLockExemptionTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        // Also installs a fresh DefaultAppLock, so no exemption carries over from other tests.
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun destroyingTheActivityBeforeTheSharedNoteIsSavedClearsTheExemption() {
        val controller = launchController()
        val repository = gateStreams(controller.get())

        controller.newIntent(shareIntent())
        assertTrue(appLock().isExemptActivity(NotesActivity::class.java.name))

        controller.pause().stop().destroy()
        repository.gate.complete(Unit)
        idle()

        assertEquals(listOf("Body"), repository.created)
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertNull(shadowOf(controller.get()).nextStartedActivityForResult)
    }

    @Test
    fun stoppingTheActivityBeforeTheSharedNoteIsSavedClearsTheExemption() {
        val controller = launchController()
        val repository = gateStreams(controller.get())

        controller.newIntent(shareIntent())
        assertTrue(appLock().isExemptActivity(NotesActivity::class.java.name))

        // Home, app switch or screen off: stopped but kept alive while the save is in flight.
        controller.pause().stop()

        assertTrue(appLock().getExemptActivities().isEmpty())

        repository.gate.complete(Unit)
        idle()

        assertEquals(listOf("Body"), repository.created)
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertNull(shadowOf(controller.get()).nextStartedActivityForResult)
    }

    @Test
    fun configurationChangeStopKeepsTheExemption() {
        val controller = launchController()
        gateStreams(controller.get())

        controller.newIntent(shareIntent())
        Activity::class.java.getDeclaredField("mChangingConfigurations")
            .apply { isAccessible = true }
            .setBoolean(controller.get(), true)
        controller.pause().stop()

        assertTrue(appLock().isExemptActivity(NotesActivity::class.java.name))
        assertTrue(appLock().isExemptActivity(NoteEditorActivity::class.java.name))
    }

    @Test
    fun sharedNoteOpensTheEditorAndLeavesTheExemptionForTheEditorToClear() {
        val controller = launchController()
        val repository = gateStreams(controller.get())

        controller.newIntent(shareIntent())
        repository.gate.complete(Unit)
        idle()

        val request = checkNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertTrue(appLock().isExemptActivity(NoteEditorActivity::class.java.name))

        // The editor covering NotesActivity stops it; the exemption stays for the editor.
        controller.pause().stop()

        assertTrue(appLock().isExemptActivity(NotesActivity::class.java.name))
        assertTrue(appLock().isExemptActivity(NoteEditorActivity::class.java.name))

        // The editor is already on its way; NotesActivity going away (e.g. "Don't keep
        // activities") leaves the exemption to NoteEditorActivity.onPause as before.
        controller.destroy()

        assertTrue(appLock().isExemptActivity(NoteEditorActivity::class.java.name))
    }

    @Test
    fun aShareExemptionAppliesToItsOwnTaskOnly() {
        val lock = object : DefaultAppLock(ApplicationProvider.getApplicationContext()) {
            override fun isPasswordLocked(): Boolean = true
        }
        AppLockManager.getInstance().setCurrentAppLock(lock)
        val controller = launchController()
        gateStreams(controller.get())
        controller.newIntent(shareIntent())
        val application = shadowOf(RuntimeEnvironment.getApplication())
        application.clearNextStartedActivities()

        lock.onActivityResumed(screenInTask(controller.get().taskId))
        assertNull(application.nextStartedActivity)

        lock.onActivityResumed(screenInTask(controller.get().taskId + 1))
        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            application.nextStartedActivity?.component?.className
        )
    }

    @Test
    fun theScreenBelowIsAskedWhenTheShareIsClosedBeforeItsNoteIsSaved() {
        val lock = object : DefaultAppLock(ApplicationProvider.getApplicationContext()) {
            override fun isPasswordLocked(): Boolean = true
        }
        AppLockManager.getInstance().setCurrentAppLock(lock)
        val controller = launchController()
        gateStreams(controller.get())
        lock.enable()
        controller.newIntent(shareIntent())
        val application = shadowOf(RuntimeEnvironment.getApplication())
        application.clearNextStartedActivities()

        controller.get().finish()
        controller.pause()
        // Only that pause could have recorded a time, and an exempt one records none.
        lock.setOneTimeTimeout(AbstractAppLock.DEFAULT_TIMEOUT_S)
        lock.onActivityResumed(screenInTask(controller.get().taskId))

        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            application.nextStartedActivity?.component?.className
        )
    }

    private fun screenInTask(task: Int): NotesActivity = mock {
        on { taskId } doReturn task
        on { applicationContext } doReturn appContext()
        on { application } doReturn RuntimeEnvironment.getApplication()
    }

    private fun launchController(): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(
            NotesActivity::class.java,
            Intent(appContext(), NotesActivity::class.java)
        ).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun gateStreams(activity: NotesActivity): GatedNotesRepository {
        val repository = GatedNotesRepository()
        NotesActivity::class.java.getDeclaredField("mNotesActivityStreams")
            .apply { isAccessible = true }
            .set(activity, NotesActivityStreams(repository, activity.lifecycleScope))
        return repository
    }

    private fun shareIntent(): Intent =
        Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "Body")

    private fun appLock(): AbstractAppLock = checkNotNull(AppLockManager.getInstance().getAppLock())

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Holds every note save until [gate] completes, like a slow database insert. */
    private class GatedNotesRepository(
        private val delegate: NotesRepository = ScreenshotNotesRepository()
    ) : NotesRepository by delegate {
        val gate = CompletableDeferred<Unit>()
        val created = mutableListOf<String>()

        override suspend fun createNote(content: String, key: String?): Note {
            gate.await()
            created += content
            return delegate.createNote(content, key)
        }
    }
}
