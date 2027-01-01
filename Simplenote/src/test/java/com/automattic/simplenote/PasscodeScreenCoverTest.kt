package com.automattic.simplenote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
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

/**
 * A screen that has to be unlocked stays covered, from before it is first drawn until the passcode is accepted or
 * no longer asked for. Runs the production application, with its own app lock.
 * Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads
 * one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PasscodeScreenCoverTest {
    private val application = ApplicationProvider.getApplicationContext<Simplenote>()
    private val controllers = mutableListOf<ActivityController<out Activity>>()
    private val appLock get() = AppLockManager.getInstance().getAppLock()!!

    class ScreenActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(TextView(this).apply { text = "Text" })
        }
    }

    class ComposeScreenActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent { BasicText("Text") }
        }
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        assertTrue(appLock.setPassword(PIN))
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        appLock.setExemptActivities(null)
        appLock.setPassword(null)
    }

    @Test
    @Config(sdk = [23, 35])
    fun aScreenIsCoveredBeforeItsFirstDraw() {
        assertEquals(COVERED, alphaAtFirstDraw(build<ScreenActivity>()))
    }

    @Test
    @Config(sdk = [23, 35])
    fun aComposeScreenIsCoveredBeforeItsFirstDraw() {
        assertEquals(COVERED, alphaAtFirstDraw(build<ComposeScreenActivity>()))
    }

    @Test
    fun aLinkedNoteStaysCoveredUntilUnlocked() {
        saveNote()
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("simplenote://note/$NOTE_KEY"))
        val linkScreen = build<DeepLinkActivity>(link)
        linkScreen.create().start().resume()
        assertUnlockStarted()

        linkScreen.visible()
        waitFor("the editor to start") { linkScreen.get().isFinishing }
        val editorIntent = checkNotNull(shadowOf(application).nextStartedActivity)
        assertEquals(NoteEditorActivity::class.java.name, editorIntent.component?.className)
        assertTrue(editorIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)

        val editor = build<NoteEditorActivity>(editorIntent)

        assertEquals(COVERED, alphaAtFirstDraw(editor))
        assertUnlockStarted()
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, alpha(editor))
    }

    @Test
    fun onlyTheRightPinShowsTheScreen() {
        val screen = resume<ScreenActivity>()
        screen.pause()

        assertTrue(!appLock.verifyPassword(WRONG_PIN))
        screen.resume()
        assertEquals(COVERED, alpha(screen))

        screen.pause()
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, alpha(screen))
        screen.resume()
        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun aFingerprintShowsTheScreen() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))

        appLock.unlockWithBiometric()

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun backFromTheUnlockScreenLeavesTheScreenCovered() {
        val screen = resume<ScreenActivity>()
        screen.pause()
        val unlockScreen = resume<PasscodeUnlockActivity>()
        assertEquals(SHOWN, alpha(unlockScreen))

        unlockScreen.get().onBackPressedDispatcher.onBackPressed()
        unlockScreen.pause().stop().destroy()
        screen.stop().restart().start().resume()

        assertEquals(COVERED, alpha(screen))
    }

    @Test
    fun turningThePasscodeOffShowsTheScreen() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))

        assertTrue(appLock.setPassword(null))

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun loggingOutToResetThePasscodeShowsTheScreen() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))
        screen.pause()

        appLock.signOutToResetPasscode(resume<PasscodeUnlockActivity>().get())

        assertTrue(!appLock.isPasswordLocked())
        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun aPasscodeClearedWithoutTheLockShowsTheScreenWhenItResumes() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))
        screen.pause()
        assertTrue(PasscodePreferenceStore.from(application).clearPassword())

        screen.resume()

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun replacingTheLockShowsTheScreen() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))
        val lock = appLock

        AppLockManager.getInstance().setCurrentAppLock(null)
        AppLockManager.getInstance().setCurrentAppLock(lock)

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun oneUnlockShowsEveryCoveredScreen() {
        // Like an editor from a widget beside the note list.
        val first = resume<ScreenActivity>()
        val second = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(first))
        assertEquals(COVERED, alpha(second))

        assertTrue(appLock.verifyPassword(PIN))

        assertEquals(SHOWN, alpha(first))
        assertEquals(SHOWN, alpha(second))
    }

    @Test
    fun aOneTimeTimeoutCoversTheScreenAgain() {
        val screen = resume<ScreenActivity>()
        assertTrue(appLock.verifyPassword(PIN))
        screen.pause()
        screen.resume()
        assertEquals(SHOWN, alpha(screen))

        screen.pause()
        appLock.setOneTimeTimeout(0)
        screen.resume()

        assertEquals(COVERED, alpha(screen))
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun aScreenRebuiltUnderTheUnlockScreenIsCoveredUntilUnlocked() {
        val screen = resume<ScreenActivity>()

        screen.recreate()
        assertEquals(COVERED, alpha(screen))

        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, alpha(screen))
        screen.recreate()
        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun anExemptScreenIsNotCovered() {
        val screen = build<ScreenActivity>()
        appLock.setExemptActivities(arrayOf(ScreenActivity::class.java.name), screen.get().taskId)
        appLock.setOneTimeTimeout(0)

        screen.setup()

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun aCoveredScreenThatBecomesExemptIsShown() {
        val screen = resume<ScreenActivity>()
        assertEquals(COVERED, alpha(screen))
        screen.pause()

        appLock.setExemptActivities(arrayOf(ScreenActivity::class.java.name), screen.get().taskId)
        screen.resume()

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun theWidgetConfigureScreenIsNotCovered() {
        val screen = build<NoteWidgetLightConfigureActivity>()

        screen.setup()

        assertEquals(SHOWN, alpha(screen))
    }

    @Test
    fun anOpenSheetIsCoveredUntilUnlocked() {
        val editor = openEditorUnlocked()
        val sheet = InfoBottomSheetDialog()
        sheet.show(editor.get().supportFragmentManager, application.mBuckets.notes.get(NOTE_KEY))
        idle()
        val sheetContent = { sheet.requireDialog().window!!.findViewById<View>(android.R.id.content) }

        editor.pause()
        appLock.forcePasswordLock()
        editor.resume()

        assertEquals(COVERED, sheetContent().alpha)
        assertEquals(COVERED, alpha(editor))
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, sheetContent().alpha)
        assertEquals(SHOWN, alpha(editor))
    }

    @Test
    fun aSheetRebuiltWhileLockedIsCovered() {
        val editor = openEditorUnlocked()
        InfoBottomSheetDialog().show(editor.get().supportFragmentManager, application.mBuckets.notes.get(NOTE_KEY))
        idle()

        editor.pause()
        appLock.forcePasswordLock()
        editor.recreate()

        val sheet = editor.get().supportFragmentManager.fragments.filterIsInstance<InfoBottomSheetDialog>().single()
        val sheetContent = sheet.requireDialog().window!!.findViewById<View>(android.R.id.content)
        assertEquals(COVERED, sheetContent.alpha)
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, sheetContent.alpha)
    }

    private fun openEditorUnlocked(): ActivityController<NoteEditorActivity> {
        saveNote()
        assertTrue(appLock.verifyPassword(PIN))
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        return resume<NoteEditorActivity>(intent).also { idle() }
    }

    private fun saveNote() {
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Text"
        note.save()
    }

    private inline fun <reified T : Activity> build(intent: Intent? = null): ActivityController<T> {
        val controller = if (intent == null) {
            Robolectric.buildActivity(T::class.java)
        } else {
            Robolectric.buildActivity(T::class.java, intent)
        }
        return controller.also { controllers.add(it) }
    }

    private inline fun <reified T : Activity> resume(intent: Intent? = null): ActivityController<T> =
        build<T>(intent).also { it.setup() }

    private fun alphaAtFirstDraw(controller: ActivityController<out Activity>): Float {
        controller.create()
        val decorView = controller.get().window.decorView
        var alphaAtDraw: Float? = null
        decorView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (alphaAtDraw == null) alphaAtDraw = alpha(controller)
                    return true
                }
            },
        )
        controller.start().postCreate(null).resume().visible()
        idle()
        return checkNotNull(alphaAtDraw) { "The screen was never drawn" }
    }

    private fun alpha(controller: ActivityController<out Activity>): Float =
        controller.get().findViewById<View>(android.R.id.content).alpha

    private fun assertUnlockStarted() {
        assertEquals(
            PasscodeUnlockActivity::class.java.name,
            shadowOf(application).nextStartedActivity?.component?.className,
        )
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            idle()
            Thread.sleep(10)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    companion object {
        private var previousBksV1Property: String? = null

        @BeforeClass
        @JvmStatic
        fun enableBksV1() {
            previousBksV1Property = System.getProperty(BKS_V1_PROPERTY)
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @AfterClass
        @JvmStatic
        fun restoreBksV1() {
            val previous = previousBksV1Property
            if (previous == null) {
                System.clearProperty(BKS_V1_PROPERTY)
            } else {
                System.setProperty(BKS_V1_PROPERTY, previous)
            }
        }

        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val PIN = "1234"
        private const val WRONG_PIN = "9999"
        private const val NOTE_KEY = "cover-note"
        private const val COVERED = 0f
        private const val SHOWN = 1f
        private const val TIMEOUT_MILLIS = 10_000L
    }
}
