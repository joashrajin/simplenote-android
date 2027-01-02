package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.android.tracks.crashlogging.CrashLogging
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.PendingShareStore
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.crashlogging.CrashLoggingModule
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock
import org.wordpress.passcodelock.PasscodeUnlockActivity
import java.io.File
import java.util.concurrent.Executor
import javax.inject.Inject

/**
 * Text shared while logged out is kept until the login and then saved, in the account of that login only and without
 * getting past the passcode. The logouts here are the app's own [AuthUtils.logOut].
 */
@HiltAndroidTest
// The real crash logger needs the real application class, which the two-pane editor would ask for.
@UninstallModules(CrashLoggingModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityShareIntakeTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var pendingShareStore: PendingShareStore

    @BindValue
    @JvmField
    val crashLogging: CrashLogging = mock()

    private val user = User()
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val repository = FakeNotesRepository()
    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.notesRepository = repository
        hiltRule.inject()
        pendingShareStore.clear()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
            .commit()
        LoginLinkRequests.clear(appContext())
    }

    @After
    fun tearDown() {
        pendingShareStore.clear()
        LoginLinkRequests.clear(appContext())
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        activityControllers.clear()
        reset(simperium)
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun styledSpannableShareCreatesNoteAndOpensEditor() {
        logIn(ACCOUNT_A)
        val controller = launchController()
        val styledText = SpannableString("Styled paragraph").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        controller.newIntent(shareIntent(styledText))
        idle()

        assertEquals(listOf("Styled paragraph"), repository.created)
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(controller.get()))
    }

    @Test
    fun shareWhileSignedOutStagesPayloadAndCreatesNoteAfterStandardLogin() {
        logOut()
        val controller = launchController(shareIntent("Signed out share"))
        val activity = controller.get()

        assertEquals(listOf(SimplenoteAuthenticationActivity::class.java.name), startedForResult(activity))
        assertEquals(appContext().getString(R.string.share_sign_in_required), ShadowToast.getTextOfLatestToast())
        assertTrue(repository.created.isEmpty())
        // The login screen has logged out on its way, which does not touch the share.
        assertEquals(listOf("Signed out share"), waitingShares())

        logIn(ACCOUNT_A)
        resume(controller)

        assertEquals(listOf("Signed out share"), repository.created)
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(activity))
        assertTrue(waitingShares().isEmpty())

        resume(controller)
        assertEquals(listOf("Signed out share"), repository.created)
    }

    @Test
    fun aStyledShareWhileSignedOutIsSavedAfterLogin() {
        logOut()
        val styledText = SpannableString("Styled").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val controller = launchController(shareIntent(styledText).putExtra(Intent.EXTRA_SUBJECT, "Subject"))

        logIn(ACCOUNT_A)
        resume(controller)

        assertEquals(listOf("Subject\n\nStyled"), repository.created)
    }

    @Test
    fun textSentWithTheNewNoteActionWhileSignedOutIsSavedAfterLogin() {
        logOut()
        val controller = launchController(shareIntent("From another app").setAction(NEW_NOTE_ACTION))

        logIn(ACCOUNT_A)
        resume(controller)

        assertEquals(listOf("From another app"), repository.created)
    }

    @Test
    fun shareWhileSignedOutSurvivesTaskClearingRestartAfterMagicLinkLogin() {
        logOut()
        val firstController = launchController(shareIntent("Magic link share"))
        assertEquals(
            listOf(SimplenoteAuthenticationActivity::class.java.name),
            startedForResult(firstController.get())
        )
        firstController.pause().stop().destroy()

        logIn(ACCOUNT_A)
        val secondController = launchController()

        assertEquals(listOf("Magic link share"), repository.created)
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(secondController.get()))
        assertTrue(waitingShares().isEmpty())
    }

    @Test
    fun everyShareFromBeforeTheLoginIsSaved() {
        logOut()
        launchController(shareIntent("First"))
        // The store sorts them by the time they came.
        Thread.sleep(2)
        val controller = launchController(shareIntent("Second"))
        startedForResult(controller.get())

        logIn(ACCOUNT_A)
        resume(controller)

        assertEquals(listOf("First", "Second"), repository.created)
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(controller.get()))
    }

    @Test
    fun canceledLoginClearsPendingShare() {
        logOut()
        val activity = launchController(shareIntent("Will be canceled")).get()
        ShadowToast.reset()

        cancelLogin(activity)

        assertTrue(activity.isFinishing)
        assertTrue(waitingShares().isEmpty())
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun leavingTheLoginWithNoWaitingShareSaysNothing() {
        logOut()
        val activity = launchController().get()
        ShadowToast.reset()

        cancelLogin(activity)

        assertTrue(activity.isFinishing)
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test
    fun leavingTheLoginToOpenAnEmailedLinkKeepsTheShare() {
        logOut()
        val activity = launchController(shareIntent("Waits for the link")).get()
        LoginLinkRequests.record(appContext(), ACCOUNT_A)
        ShadowToast.reset()

        cancelLogin(activity)

        assertTrue(activity.isFinishing)
        assertEquals(listOf("Waits for the link"), waitingShares())
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test
    fun aShareThatNobodyLoggedInForIsDeletedOnceItExpires() {
        logOut()
        addExpiredShare()
        assertEquals(1, sharesDirectory().listFiles().orEmpty().size)

        launchController()

        assertEquals(0, sharesDirectory().listFiles().orEmpty().size)
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun leavingTheLoginAfterTheWaitingShareExpiredSaysItWasNotSaved() {
        logOut()
        val activity = launchController().get()
        addExpiredShare()
        ShadowToast.reset()

        cancelLogin(activity)

        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun aShareThatCannotBeKeptSaysSo() {
        logOut()
        sharesDirectory().writeText("a file where the directory should be")

        launchController(shareIntent("Will fail"))

        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun aShareWhoseNoteCannotBeCreatedIsKeptAndSavedTheNextTime() {
        logOut()
        val controller = launchController(shareIntent("Second try"))
        startedForResult(controller.get())
        repository.failsToCreate = true

        logIn(ACCOUNT_A)
        resume(controller)

        assertEquals(listOf("Second try"), waitingShares())
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
        assertTrue(startedForResult(controller.get()).isEmpty())

        repository.failsToCreate = false
        resume(controller)

        assertEquals(listOf("Second try"), repository.created)
        assertTrue(waitingShares().isEmpty())
    }

    @Test
    fun aSavedShareNeverGetsPastThePasscode() {
        pendingShareStore.add("Waited")
        logIn(ACCOUNT_A)
        AppLockManager.getInstance().setCurrentAppLock(LockedAppLock())

        val activity = launchController().get()

        assertEquals(listOf("Waited"), repository.created)
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertTrue(startedForResult(activity).isEmpty())
    }

    @Test
    fun aShareOpenedAgainFromRecentsIsNotSavedAgainAndGetsNoExemption() {
        logIn(ACCOUNT_A)
        AppLockManager.getInstance().setCurrentAppLock(LockedAppLock())

        val activity = launchController(shareIntent("Old").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).get()

        assertTrue(repository.created.isEmpty())
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertTrue(startedForResult(activity).isEmpty())
    }

    @Test
    fun aSignedOutShareOpenedAgainFromRecentsIsKeptOnce() {
        logOut()
        launchController(shareIntent("Shared")).pause().stop().destroy()

        launchController(shareIntent("Shared").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))

        assertEquals(listOf("Shared"), waitingShares())
    }

    @Test
    fun aThemeRestartDoesNotSaveTheShareAgain() {
        logIn(ACCOUNT_A)
        val activity = launchController(shareIntent("Once")).get()

        restartForTheme(activity)

        assertEquals(listOf("Once"), repository.created)
    }

    @Test
    fun aThemeRestartDoesNotKeepASignedOutShareTwice() {
        logOut()
        val activity = launchController(shareIntent("Once")).get()

        restartForTheme(activity)

        assertEquals(listOf("Once"), waitingShares())
    }

    @Test
    fun aThemeRestartOfARestoredNoteListDoesNotCarryTheShare() {
        logIn(ACCOUNT_A)
        val state = Bundle()
        launchController(shareIntent("Once")).saveInstanceState(state).pause().stop().destroy()
        // After process death the system hands back the intent as it first arrived.
        val restored = Robolectric.buildActivity(NotesActivity::class.java, shareIntent("Once")).setup(state)
        activityControllers += restored
        ScreenshotHarness.settle()

        val restart = restartForTheme(restored.get())

        assertFalse(restart.hasExtra(Intent.EXTRA_TEXT))
        assertEquals(listOf("Once"), repository.created)
    }

    @Test
    fun theNoteListIsHiddenWhileASharedNoteIsSaved() {
        logIn(ACCOUNT_A)
        AppLockManager.getInstance().setCurrentAppLock(LockedAppLock())
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        val controller = launchController(shareIntent("Slow to save"))
        val activity = controller.get()

        assertEquals(View.INVISIBLE, noteList(activity).visibility)
        assertTrue(appLock().isExemptActivity(NotesActivity::class.java.name))

        gate.complete(Unit)
        idle()

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(activity))
        assertEquals(View.INVISIBLE, noteList(activity).visibility)

        // Back from the editor.
        resume(controller)

        assertEquals(View.VISIBLE, noteList(activity).visibility)
    }

    @Test
    fun aSharedNoteThatCannotBeSavedClosesTheScreenWithoutShowingTheList() {
        logIn(ACCOUNT_A)
        AppLockManager.getInstance().setCurrentAppLock(LockedAppLock())
        repository.failsToCreate = true

        val activity = launchController(shareIntent("Will fail")).get()

        assertTrue(activity.isFinishing)
        assertEquals(View.INVISIBLE, noteList(activity).visibility)
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun aSharedNoteThatCannotBeSavedWithNoPasscodeSaysSoAndShowsTheList() {
        logIn(ACCOUNT_A)
        repository.failsToCreate = true

        val activity = launchController(shareIntent("Will fail")).get()

        assertFalse(activity.isFinishing)
        assertEquals(View.VISIBLE, noteList(activity).visibility)
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun loggingOutClearsAWaitingShare() {
        logIn(ACCOUNT_A)
        pendingShareStore.add("Not saved yet")

        logOutViaAuthUtils()

        assertTrue(waitingShares().isEmpty())
    }

    @Test
    fun aLogoutThatEndsNoLoginKeepsAWaitingShare() {
        logOut()
        pendingShareStore.add("Waits for the login")

        logOutViaAuthUtils()
        // A sign-in the app turned down leaves an empty token, which is no login either.
        user.accessToken = ""
        logOutViaAuthUtils()

        assertEquals(listOf("Waits for the login"), waitingShares())
    }

    private fun logOutViaAuthUtils() {
        val done = java.util.concurrent.CountDownLatch(1)
        AuthUtils.logOut(appContext()) { done.countDown() }
        val deadline = System.currentTimeMillis() + 5_000
        while (done.count > 0 && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for AuthUtils.logOut", done.count == 0L)
    }

    @Test
    fun aShareDuringARejectedLoginStaysInThatAccount() {
        rejectLogin(ACCOUNT_A)
        val controller = launchController(shareIntent("Belongs to A"))
        val activity = controller.get()

        // Saved in A's notes, where the warning about unsynced notes covers it.
        assertEquals(listOf("Belongs to A"), repository.created)
        assertTrue(waitingShares().isEmpty())
        startedForResult(activity)
        logOutAnyway()
        assertEquals(listOf(SimplenoteAuthenticationActivity::class.java.name), startedForResult(activity))

        repository.loseNotes()
        logIn(ACCOUNT_B)
        resume(controller)

        assertEquals(listOf("Belongs to A"), repository.created)
        assertTrue(repository.notes.isEmpty())
    }

    @Test
    fun aRejectedLoginWaitsForAShareThatIsStillBeingSaved() {
        rejectLogin(ACCOUNT_A)
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        val activity = launchController(shareIntent("Slow to save")).get()

        // Logging out now would leave the note to the next account.
        assertTrue(startedForResult(activity).isEmpty())
        assertTrue(showingDialogs().isEmpty())

        gate.complete(Unit)
        idle()

        assertEquals(listOf("Slow to save"), repository.created)
        assertEquals(1, showingDialogs().size)
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(activity))
    }

    @Test
    fun aShareThatArrivesWhileARejectedLoginIsCheckedIsNotLoggedOut() {
        rejectLogin(ACCOUNT_A)
        val check = CompletableDeferred<Unit>()
        repository.checkGate = check
        val controller = launchController()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        controller.newIntent(shareIntent("Late"))
        idle()

        // The check read the notes before the share arrived.
        check.complete(Unit)
        idle()

        assertTrue(showingDialogs().isEmpty())
        assertTrue(startedForResult(controller.get()).isEmpty())

        gate.complete(Unit)
        idle()

        assertEquals(listOf("Late"), repository.created)
        assertEquals(1, showingDialogs().size)
    }

    @Test
    fun aWaitingShareOfALoginRejectedSinceIsSavedBeforeTheWarning() {
        pendingShareStore.add("Waited for A")
        rejectLogin(ACCOUNT_A)

        launchController()

        assertEquals(listOf("Waited for A"), repository.created)
        assertEquals(1, showingDialogs().size)
    }

    @Test
    fun aWaitingShareThatCouldNotBeSavedNeverReachesTheNextAccount() {
        pendingShareStore.add("Waited for A")
        rejectLogin(ACCOUNT_A)
        repository.failsToCreate = true
        val controller = launchController()

        // It is in no note, so only the share itself can tell that logging out loses something.
        assertTrue(startedForResult(controller.get()).isEmpty())
        assertEquals(listOf("Waited for A"), waitingShares())
        logOutAnyway()

        repository.failsToCreate = false
        logIn(ACCOUNT_B)
        resume(controller)

        assertTrue(repository.created.isEmpty())
        assertTrue(waitingShares().isEmpty())
    }

    /** Changes the style, which restarts the note list, and opens what it restarts with. */
    private fun restartForTheme(activity: NotesActivity): Intent {
        startedActivities(activity)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putInt(PrefUtils.PREF_STYLE_INDEX, ThemeUtils.STYLE_BLACK)
            .commit()
        val restart = startedActivities(activity).single { it.component?.className == NotesActivity::class.java.name }
        launchController(Intent(restart))
        return restart
    }

    private fun startedActivities(activity: NotesActivity): List<Intent> =
        generateSequence { shadowOf(activity).nextStartedActivity }.toList()

    private fun noteList(activity: NotesActivity): View = activity.findViewById(R.id.drawer_layout)

    private fun addExpiredShare() {
        val yesterday = System.currentTimeMillis() - PendingShareStore.EXPIRATION_MILLIS - 1
        PendingShareStore(sharesDirectory(), clock = { yesterday }).add("Abandoned")
    }

    private fun logIn(account: String) {
        user.email = account
        user.accessToken = "token of $account"
        user.status = User.Status.AUTHORIZED
    }

    private fun rejectLogin(account: String) {
        logIn(account)
        user.status = User.Status.NOT_AUTHORIZED
    }

    private fun logOut() {
        user.email = null
        user.accessToken = null
        user.status = User.Status.NOT_AUTHORIZED
    }

    @Test
    @Config(qualifiers = "large-port")
    fun aTabletTurnedWhileASharedNoteIsSavedAsksForThePasscodeBeforeShowingIt() {
        val (controller, lock) = turnTabletWhileSaving("Turned")
        val activity = controller.get()

        assertEquals(listOf("Turned"), repository.created)
        assertEquals(listOf(PasscodeUnlockActivity::class.java.name), startedScreens(activity))
        assertEquals(View.INVISIBLE, noteList(activity).visibility)
        assertTrue(lock.getExemptActivities().isEmpty())

        // The PIN is accepted and the unlock screen closes.
        lock.unlockWithBiometric()
        resume(controller)

        assertEquals(View.VISIBLE, noteList(activity).visibility)
        assertEquals("note-0", paneNoteKey(activity))
        assertEquals("Turned", pane(activity).requireView().findViewById<TextView>(R.id.note_content).text.toString())
        assertTrue(startedScreens(activity).isEmpty())
        assertEquals(listOf("Turned"), repository.created)
    }

    @Test
    @Config(qualifiers = "large-port")
    fun theNoteListStaysHiddenWhenTheTurnedTabletIsLeftWithoutThePasscode() {
        val (controller, lock) = turnTabletWhileSaving("Turned")

        // Back on the unlock screen goes home, and the app is opened again.
        lock.forcePasswordLock()
        controller.pause().stop().restart().start().resume()
        ScreenshotHarness.settle()

        assertEquals(View.INVISIBLE, noteList(controller.get()).visibility)
    }

    @Test
    @Config(qualifiers = "large-port")
    fun theNoteListStaysHiddenWhenTheSaveEndsAfterTheTurnedTabletWasLeft() {
        val (controller, lock) = turnTabletWhileSaving("Turned") { it.pause().stop() }

        controller.restart().start().resume()
        ScreenshotHarness.settle()

        assertEquals(listOf("Turned"), repository.created)
        assertEquals(listOf(PasscodeUnlockActivity::class.java.name), startedScreens(controller.get()))
        assertEquals(View.INVISIBLE, noteList(controller.get()).visibility)

        lock.unlockWithBiometric()
        resume(controller)

        assertEquals(View.VISIBLE, noteList(controller.get()).visibility)
    }

    @Test
    @Config(qualifiers = "large-port")
    fun theNoteListAppearsAfterAnUnlockThatNeverPausedIt() {
        val (controller, lock) = turnTabletWhileSaving("Turned")
        val activity = controller.get()

        activity.onTopResumedActivityChanged(true)
        assertEquals(View.INVISIBLE, noteList(activity).visibility)

        // With two windows the unlock screen can be in the other one, so this one is never paused.
        lock.unlockWithBiometric()
        activity.onTopResumedActivityChanged(true)

        assertEquals(View.VISIBLE, noteList(activity).visibility)
    }

    @Test
    fun theNoteListStaysHiddenBehindAnEditorOpenedOnResume() {
        logIn(ACCOUNT_A)
        val lock = LockedAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
        lock.enable()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        val controller = launchController(shareIntent("Paused"))
        controller.pause()
        gate.complete(Unit)
        ScreenshotHarness.settle()

        controller.resume()
        controller.get().onTopResumedActivityChanged(true)

        assertEquals(
            listOf(NoteEditorActivity::class.java.name),
            startedForResult(controller.get())
        )
        assertEquals(View.INVISIBLE, noteList(controller.get()).visibility)
    }

    @Test
    @Config(qualifiers = "large-port")
    fun aTagBeingTypedIsLeftAloneOnALockedResume() {
        val (controller, lock) = turnTabletWhileSaving("Turned")
        lock.unlockWithBiometric()
        resume(controller)
        val pane = pane(controller.get())
        val note = ReflectionHelpers.getField<Note>(pane, "mNote")
        // The fake repository's note has no bucket, and a committed tag saves the note.
        note.setBucket(mock<Bucket<Note>>())
        val tagInput = pane.requireView().findViewById<TextView>(R.id.tag_input)
        assertTrue(tagInput.requestFocus())
        tagInput.text = "wor"

        // Home, and back after the lock's timeout.
        controller.pause().stop()
        lock.forcePasswordLock()
        controller.restart().start().resume()
        ScreenshotHarness.settle()

        assertEquals(emptyList<String>(), note.tags)
        assertTrue(tagInput.hasFocus())
        assertEquals("wor", tagInput.text.toString())
    }

    @Test
    fun aRebuiltNoteListStaysHiddenWhileAnUnlockIsPending() {
        logIn(ACCOUNT_A)
        val lock = LockedAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
        val controller = launchController()
        lock.forcePasswordLock()

        // As on a switch to or from dark mode.
        controller.recreate()
        ScreenshotHarness.settle()

        assertEquals(View.INVISIBLE, noteList(controller.get()).visibility)
        lock.unlockWithBiometric()
        resume(controller)
        assertEquals(View.VISIBLE, noteList(controller.get()).visibility)
    }

    @Test
    fun anUnlockLeftPendingWithNoPasscodeLeavesTheNoteListShown() {
        logIn(ACCOUNT_A)
        // An unlock screen left open while the passcode was turned off locks again on Back.
        checkNotNull(AppLockManager.getInstance().getAppLock()).forcePasswordLock()

        val controller = launchController()

        assertEquals(View.VISIBLE, noteList(controller.get()).visibility)
    }

    @Test
    fun aShareDoesNotAlsoOpenANamedNote() {
        repository.notes["other-note"] = Note("other-note").apply {
            tags = emptyList()
            content = "Other"
        }
        val (controller, gate) = shareIntoALockedApp(
            shareIntent("Shared").putExtra(NotesActivity.KEY_OPEN_NOTE_ID, "other-note")
        )

        assertEquals(emptyList<String?>(), startedForResult(controller.get()))
        gate.complete(Unit)
        ScreenshotHarness.settle()

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(controller.get()))
    }

    @Test
    fun aShareSavedWhileAwayOpensAfterOneUnlock() {
        val (controller, gate) = shareIntoALockedApp(shareIntent("Away"))
        leaveAndReturnAfterTheSave(controller, gate)

        assertEquals(listOf(PasscodeUnlockActivity::class.java.name), startedScreens(controller.get()))
        appLock().unlockWithBiometric()
        resume(controller)

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedScreens(controller.get()))
        assertEquals(listOf("Away"), repository.created)
    }

    @Test
    fun aShareSavedWhileAwayOpensAfterAnUnlockThatNeverPausedTheList() {
        val (controller, gate) = shareIntoALockedApp(shareIntent("Away"))
        leaveAndReturnAfterTheSave(controller, gate)
        startedScreens(controller.get())

        appLock().unlockWithBiometric()
        controller.get().onTopResumedActivityChanged(true)

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedScreens(controller.get()))
    }

    @Test
    fun aLaterShareOpensItsOwnNoteOnly() {
        val (controller, gate) = shareIntoALockedApp(shareIntent("First"))
        leaveAndReturnAfterTheSave(controller, gate)
        // Backing out of the unlock screen leaves the app.
        controller.pause().stop()
        startedScreens(controller.get())
        val second = CompletableDeferred<Unit>()
        repository.gate = second

        controller.newIntent(shareIntent("Second"))
        controller.restart().start().resume()
        ScreenshotHarness.settle()

        assertEquals(emptyList<String?>(), startedScreens(controller.get()))
        second.complete(Unit)
        ScreenshotHarness.settle()
        assertEquals(listOf(NoteEditorActivity::class.java.name), startedScreens(controller.get()))
        assertEquals(listOf("First", "Second"), repository.created)
    }

    @Test
    fun aShareWhileAnUnlockIsPendingStillOpensItsEditor() {
        logIn(ACCOUNT_A)
        val lock = LockedAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
        lock.enable()
        lock.forcePasswordLock()

        val controller = launchController(shareIntent("Pending"))

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedForResult(controller.get()))
    }

    private fun shareIntoALockedApp(
        intent: Intent,
    ): Pair<ActivityController<NotesActivity>, CompletableDeferred<Unit>> {
        logIn(ACCOUNT_A)
        val lock = LockedAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
        lock.enable()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        return launchController(intent) to gate
    }

    private fun leaveAndReturnAfterTheSave(
        controller: ActivityController<NotesActivity>,
        gate: CompletableDeferred<Unit>,
    ) {
        startedScreens(controller.get())
        controller.pause().stop()
        gate.complete(Unit)
        ScreenshotHarness.settle()
        controller.restart().start().resume()
        ScreenshotHarness.settle()
    }

    private fun turnTabletWhileSaving(
        text: String,
        beforeTheSaveEnds: (ActivityController<NotesActivity>) -> Unit = {},
    ): Pair<ActivityController<NotesActivity>, AbstractAppLock> {
        logIn(ACCOUNT_A)
        val lock = LockedAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
        lock.enable()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        val controller = launchController(shareIntent(text))
        startedScreens(controller.get())

        RuntimeEnvironment.setQualifiers("+land")
        controller.configurationChange()
        ScreenshotHarness.settle()
        beforeTheSaveEnds(controller)
        gate.complete(Unit)
        ScreenshotHarness.settle()
        // The pane's bucket is a bare mock, which has nothing to store the note into when the pane pauses.
        val bucket: Bucket<Note> = mock { on { get(any()) } doThrow BucketObjectMissingException() }
        ReflectionHelpers.setField(pane(controller.get()), "mNotesBucket", bucket)
        return controller to lock
    }

    private fun startedScreens(activity: NotesActivity): List<String?> =
        generateSequence { shadowOf(activity.application).nextStartedActivity }
            .map { it.component?.className }
            .toList()

    private fun pane(activity: NotesActivity): NoteEditorFragment =
        activity.supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun paneNoteKey(activity: NotesActivity): String? =
        ReflectionHelpers.getField<Note?>(pane(activity), "mNote")?.simperiumKey

    private fun shareIntent(text: CharSequence): Intent =
        Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, text)

    private fun launchController(
        intent: Intent = Intent(appContext(), NotesActivity::class.java),
    ): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun resume(controller: ActivityController<NotesActivity>) {
        controller.pause().resume()
        ScreenshotHarness.settle()
    }

    private fun cancelLogin(activity: NotesActivity) {
        NotesActivity::class.java
            .getDeclaredMethod("onLoginResult", ActivityResult::class.java)
            .apply { isAccessible = true }
            .invoke(activity, ActivityResult(Activity.RESULT_CANCELED, null))
    }

    private fun logOutAnyway() {
        (showingDialogs().single() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        RobolectricTestSync.settle()
    }

    /** The screens opened for a result since the last call. */
    private fun startedForResult(activity: NotesActivity): List<String?> =
        generateSequence { shadowOf(activity).nextStartedActivityForResult }
            .map { it.intent.component?.className }
            .toList()

    private fun showingDialogs() = ShadowDialog.getShownDialogs().filter { it.isShowing }

    private fun waitingShares(): List<String> = pendingShareStore.all().map { it.text }

    private fun sharesDirectory() = File(appContext().noBackupFilesDir, "pending_shares")

    private fun appLock(): AbstractAppLock = checkNotNull(AppLockManager.getInstance().getAppLock())

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A passcode is set. The real one needs a Keystore key. */
    private class LockedAppLock : DefaultAppLock(ApplicationProvider.getApplicationContext()) {
        override fun isPasswordLocked(): Boolean = true
    }

    /** Has the notes it created, all of them unsynced, until [loseNotes]. */
    private class FakeNotesRepository(
        private val delegate: NotesRepository = ScreenshotNotesRepository(),
    ) : NotesRepository by delegate {
        val created = mutableListOf<String>()
        val notes = mutableMapOf<String, Note>()
        var failsToCreate = false
        var gate: CompletableDeferred<Unit>? = null
        var checkGate: CompletableDeferred<Unit>? = null
        private var creating = 0

        // As SimperiumNotesRepository counts its writes.
        override fun hasUnfinishedWrites(): Boolean = creating > 0

        override suspend fun createNote(content: String, key: String?): Note = try {
            creating++
            create(content, key)
        } finally {
            creating--
        }

        private suspend fun create(content: String, key: String?): Note {
            gate?.await()
            if (failsToCreate) {
                throw IllegalStateException("create failed")
            }
            val note = Note(key ?: "note-${created.size}")
            // The schema gives a stored note its empty tag list, which the editor reads.
            note.tags = emptyList()
            note.content = content
            created += content
            notes[note.simperiumKey] = note
            return note
        }

        override suspend fun getNote(key: String): Note? = notes[key]

        override suspend fun getStoredNote(key: String): Note? = notes[key]

        override suspend fun hasUnsyncedNotes(): Boolean {
            val hasNotes = notes.isNotEmpty()
            checkGate?.await()
            return hasNotes
        }

        /** What a logout does to the bucket. */
        fun loseNotes() = notes.clear()
    }

    private companion object {
        const val ACCOUNT_A = "a@example.com"
        const val ACCOUNT_B = "b@example.com"
        const val NEW_NOTE_ACTION = "com.automattic.simplenote.NEW_NOTE"
    }
}
