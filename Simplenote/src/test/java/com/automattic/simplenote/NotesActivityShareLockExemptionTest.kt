package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PrefUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AndroidKeyStorePasscodeKeyProvider
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodePreferenceStore
import org.wordpress.passcodelock.PasscodeUnlockActivity
import java.util.concurrent.Executor

/**
 * Verifies that incoming share intents never exempt NotesActivity or NoteEditorActivity from
 * Passcode Lock, defer note creation until after unlock, discard pending shares if unlock is
 * canceled, and ignore non-share intents carrying EXTRA_TEXT.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityShareLockExemptionTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val repository = RecordingNotesRepository()
    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = repository
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .clear()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        appContext().getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        activityControllers.clear()
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun shareIntentWhileLockedRequiresPasscodeUnlockBeforeCreatingOrOpeningNote() {
        val application = appContext() as Application
        val appLock = installLockedAppLock(application)

        val shareIntent = Intent(application, NotesActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "inert-share-marker")
        }
        val controller = launchController(shareIntent)

        assertFalse(appLock.isExemptActivity(NotesActivity::class.java.name))
        assertFalse(appLock.isExemptActivity(NoteEditorActivity::class.java.name))
        assertTrue(appLock.getExemptActivities().isEmpty())

        val launched = shadowOf(application).nextStartedActivity
        assertNotNull("Expected PasscodeUnlockActivity to launch", launched)
        assertEquals(PasscodeUnlockActivity::class.java.name, launched.component?.className)
        assertTrue(repository.created.isEmpty())
        assertEquals(
            listOf(PasscodeUnlockActivity::class.java.name),
            startedActivityNames(controller.get()),
        )

        // Unlocking and returning to NotesActivity creates and opens the deferred shared note once.
        assertTrue(appLock.verifyPassword(PIN))
        controller.pause().resume()
        ScreenshotHarness.settle()

        assertEquals(listOf("inert-share-marker"), repository.created)
        assertEquals(
            listOf(NoteEditorActivity::class.java.name),
            startedActivityNames(controller.get()),
        )

        // A subsequent resume must not create a duplicate note.
        controller.pause().resume()
        ScreenshotHarness.settle()
        assertEquals(listOf("inert-share-marker"), repository.created)
    }

    @Test
    fun cancelingPasscodeUnlockDiscardsPendingShare() {
        val application = appContext() as Application
        val appLock = installLockedAppLock(application)

        val controller = launchController(shareIntent("canceled-share"))
        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            shadowOf(application).nextStartedActivity?.component?.className,
        )
        assertEquals(
            listOf(PasscodeUnlockActivity::class.java.name),
            startedActivityNames(controller.get()),
        )
        assertTrue(repository.created.isEmpty())

        // Simulate pressing Back on PasscodeUnlockActivity (lockAndGoHome -> forcePasswordLock).
        appLock.forcePasswordLock()
        controller.pause().stop()

        // Later launch + unlock must not replay the canceled share.
        assertTrue(appLock.verifyPassword(PIN))
        controller.start().resume()
        ScreenshotHarness.settle()

        assertTrue(repository.created.isEmpty())
        assertTrue(startedActivityNames(controller.get()).isEmpty())
    }

    @Test
    fun newNonShareIntentClearsPendingLockedShare() {
        val application = appContext() as Application
        val appLock = installLockedAppLock(application)

        val controller = launchController(shareIntent("stale-share"))
        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            shadowOf(application).nextStartedActivity?.component?.className,
        )
        assertEquals(
            listOf(PasscodeUnlockActivity::class.java.name),
            startedActivityNames(controller.get()),
        )
        assertTrue(repository.created.isEmpty())

        controller.pause().stop()
        controller.newIntent(Intent(application, NotesActivity::class.java).setAction(Intent.ACTION_MAIN))
        assertTrue(appLock.verifyPassword(PIN))
        controller.start().resume()
        ScreenshotHarness.settle()

        assertTrue(repository.created.isEmpty())
        assertTrue(startedActivityNames(controller.get()).isEmpty())
    }

    @Test
    fun nonShareIntentWithExtraTextIsIgnored() {
        val application = appContext() as Application
        val appLock = installLockedAppLock(application)

        val nonShareIntent = Intent(application, NotesActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            putExtra(Intent.EXTRA_TEXT, "not-a-share")
        }
        val controller = launchController(nonShareIntent)

        assertFalse(appLock.isExemptActivity(NotesActivity::class.java.name))
        assertFalse(appLock.isExemptActivity(NoteEditorActivity::class.java.name))
        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            shadowOf(application).nextStartedActivity?.component?.className,
        )
        assertEquals(
            listOf(PasscodeUnlockActivity::class.java.name),
            startedActivityNames(controller.get()),
        )

        assertTrue(appLock.verifyPassword(PIN))
        controller.pause().resume()
        ScreenshotHarness.settle()

        assertTrue(repository.created.isEmpty())
        assertTrue(startedActivityNames(controller.get()).isEmpty())
    }

    @Test
    fun shareIntentWithinUnlockGracePeriodCreatesNoteImmediatelyWithoutUnlockPrompt() {
        val application = appContext() as Application
        val appLock = SimplenoteAppLock(application)
        check(appLock.setPassword(PIN))
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        // Unlock with a generous grace window so cold Robolectric activity setup stays inside it.
        check(appLock.verifyPassword(PIN))
        appLock.setOneTimeTimeout(60)

        val controller = launchController(shareIntent("within-grace-period"))

        assertFalse(appLock.isExemptActivity(NotesActivity::class.java.name))
        assertFalse(appLock.isExemptActivity(NoteEditorActivity::class.java.name))
        assertEquals(listOf("within-grace-period"), repository.created)
        assertEquals(
            listOf(NoteEditorActivity::class.java.name),
            startedActivityNames(controller.get()),
        )
        assertEquals(
            NoteEditorActivity::class.java.name,
            shadowOf(application).nextStartedActivity?.component?.className,
        )
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun shareIntentWithPasscodeDisabledCreatesNoteWithoutSettingExemptions() {
        val controller = launchController(shareIntent("Body"))

        val appLock = checkNotNull(AppLockManager.getInstance().getAppLock())
        assertTrue(appLock.getExemptActivities().isEmpty())
        assertEquals(listOf("Body"), repository.created)
        val editorLaunch = checkNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, editorLaunch.intent.component?.className)
    }

    @Test
    fun voiceSearchAutoSendActionIsRecognizedAsShare() {
        val intent = Intent(appContext(), NotesActivity::class.java)
            .setAction("com.google.android.voicesearch.action.AUTO_SEND")
            .putExtra(Intent.EXTRA_TEXT, "Voice note")

        val controller = launchController(intent)
        idle()

        assertEquals(listOf("Voice note"), repository.created)
        val editorLaunch = checkNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, editorLaunch.intent.component?.className)
    }

    private fun installLockedAppLock(application: Application): SimplenoteAppLock {
        val appLock = SimplenoteAppLock(application)
        check(appLock.setPassword(PIN))
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        appLock.forcePasswordLock()
        return appLock
    }

    private fun launchController(
        intent: Intent = Intent(appContext(), NotesActivity::class.java),
    ): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun shareIntent(text: String): Intent =
        Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)

    private fun startedActivityNames(activity: NotesActivity): List<String?> =
        generateSequence { shadowOf(activity).nextStartedActivityForResult }
            .map { it.intent.component?.className }
            .toList()

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private class RecordingNotesRepository(
        private val delegate: NotesRepository = ScreenshotNotesRepository(),
    ) : NotesRepository by delegate {
        val created = mutableListOf<String>()

        override suspend fun createNote(content: String, key: String?): Note {
            created += content
            return delegate.createNote(content, key)
        }
    }

    private companion object {
        const val PIN = "1234"
    }
}
