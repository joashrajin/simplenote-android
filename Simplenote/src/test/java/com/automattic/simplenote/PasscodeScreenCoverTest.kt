package com.automattic.simplenote

import android.app.Activity
import android.app.Dialog
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.ListView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.User
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowDialog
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

    class FragmentScreenActivity : FragmentActivity()

    class TextDialogFragment : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
            Dialog(requireContext()).apply { setContentView(TextView(context).apply { text = "Text" }) }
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
        val screen = build<ScreenActivity>()
        assertEquals(COVERED, alphaAtFirstDraw(screen))
        assertBackgroundKept(screen.get().window)
    }

    @Test
    @Config(sdk = [23, 35])
    fun aComposeScreenIsCoveredBeforeItsFirstDraw() {
        val screen = build<ComposeScreenActivity>()
        assertEquals(COVERED, alphaAtFirstDraw(screen))
        assertBackgroundKept(screen.get().window)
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
    @Config(sdk = [23, 35])
    fun anOpenSheetIsCoveredUntilUnlocked() {
        val editor = openEditorUnlocked()
        val sheet = InfoBottomSheetDialog()
        sheet.show(editor.get().supportFragmentManager, application.mBuckets.notes.get(NOTE_KEY))
        idle()

        editor.pause()
        appLock.forcePasswordLock()
        editor.resume()

        assertEquals(COVERED, shownAlpha(content(sheet.requireDialog())))
        assertEquals(SHOWN, sheet.requireDialog().window!!.decorView.alpha)
        assertEquals(COVERED, alpha(editor))
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, shownAlpha(content(sheet.requireDialog())))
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
        assertEquals(COVERED, shownAlpha(content(sheet.requireDialog())))
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, shownAlpha(content(sheet.requireDialog())))
    }

    @Test
    @Config(sdk = [23, 35])
    fun aPlainDialogFragmentIsCoveredUntilUnlocked() {
        assertTrue(appLock.verifyPassword(PIN))
        val screen = resume<FragmentScreenActivity>()
        val fragment = TextDialogFragment()
        fragment.show(screen.get().supportFragmentManager, null)
        idle()

        screen.pause()
        appLock.forcePasswordLock()
        screen.resume()

        assertEquals(COVERED, shownAlpha(content(fragment.requireDialog())))
        assertEquals(SHOWN, fragment.requireDialog().window!!.decorView.alpha)
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, shownAlpha(content(fragment.requireDialog())))
    }

    @Test
    @Config(sdk = [23, 35])
    fun theBarForALinkIsCoveredUntilUnlocked() {
        val editor = openEditorUnlocked()
        val text = editor.get().findViewById<SimplenoteEditText>(R.id.note_content)
        text.requestFocus()
        text.text!!.setSpan(URLSpan(LINK), 0, LINK.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSelection(2)
        idle()
        val bar = editor.get().findViewById<View>(androidx.appcompat.R.id.action_mode_bar)
        assertEquals(View.VISIBLE, bar.visibility)

        editor.pause()
        appLock.forcePasswordLock()
        editor.resume()
        idle()

        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals(COVERED, shownAlpha(bar))
        assertBackgroundKept(editor.get().window)
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, shownAlpha(bar))
    }

    @Test
    @Config(sdk = [23, 35])
    fun theWidgetPickerIsCoveredFromItsFirstResume() {
        val (screen, picker) = openWidgetPicker()

        assertEquals(COVERED, shownAlpha(content(picker)))
        assertEquals(SHOWN, picker.window!!.decorView.alpha)
        assertUnlockStarted()
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(SHOWN, shownAlpha(content(picker)))

        screen.pause().resume()
        assertPickerAsBefore(screen, picker)
    }

    @Test
    fun theWidgetPickerIsCoveredWhenItBecomesDueAgain() {
        val (screen, picker) = openWidgetPicker()
        assertTrue(appLock.verifyPassword(PIN))
        screen.pause()

        appLock.setOneTimeTimeout(0)
        screen.resume()

        assertEquals(COVERED, shownAlpha(content(picker)))
        assertTrue(appLock.verifyPassword(PIN))
        assertPickerAsBefore(screen, picker)
    }

    @Test
    fun theWidgetPickerStaysCoveredAfterBackFromTheUnlockScreen() {
        val (screen, picker) = openWidgetPicker()
        screen.pause()
        val unlockScreen = resume<PasscodeUnlockActivity>()

        unlockScreen.get().onBackPressedDispatcher.onBackPressed()
        unlockScreen.pause().stop().destroy()
        screen.stop().restart().start().resume()

        assertEquals(COVERED, shownAlpha(content(picker)))
        assertTrue(appLock.verifyPassword(PIN))
        assertPickerAsBefore(screen, picker)
    }

    @Test
    fun theWidgetPickerStaysCoveredWhenTheUnlockScreenGoesUnanswered() {
        val (screen, picker) = openWidgetPicker()
        assertUnlockStarted()

        screen.pause().resume()

        assertUnlockStarted()
        assertEquals(COVERED, shownAlpha(content(picker)))
        assertTrue(appLock.verifyPassword(PIN))
        assertPickerAsBefore(screen, picker)
    }

    @Test
    fun turningThePasscodeOffShowsTheWidgetPicker() {
        val (screen, picker) = openWidgetPicker()
        assertEquals(COVERED, shownAlpha(content(picker)))

        assertTrue(appLock.setPassword(null))

        assertPickerAsBefore(screen, picker)
    }

    private fun openWidgetPicker(): Pair<ActivityController<NoteWidgetLightConfigureActivity>, Dialog> {
        saveNote()
        application.mSimperium.user.status = User.Status.AUTHORIZED
        val intent = Intent(application, NoteWidgetLightConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1)
        val screen = resume<NoteWidgetLightConfigureActivity>(intent)
        val picker = ShadowDialog.getLatestDialog()
        waitFor("the notes to be listed") { picker.findViewById<ListView>(R.id.list).count > 0 }
        return screen to picker
    }

    private fun assertPickerAsBefore(screen: ActivityController<out Activity>, picker: Dialog) {
        assertEquals(SHOWN, shownAlpha(content(picker)))
        assertEquals(SHOWN, alpha(screen))
        assertTrue(picker.isShowing)
        assertTrue(!screen.get().isFinishing)
        assertEquals(1, picker.findViewById<ListView>(R.id.list).count)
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
        note.content = LINK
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
        shownAlpha(controller.get().findViewById(android.R.id.content))

    private fun shownAlpha(view: View): Float =
        generateSequence(view) { it.parent as? View }.fold(SHOWN) { alpha, each -> alpha * each.alpha }

    private fun content(dialog: Dialog): View = dialog.window!!.findViewById(android.R.id.content)

    private fun assertBackgroundKept(window: Window) {
        assertEquals(SHOWN, window.decorView.alpha)
        assertNotNull(window.decorView.background)
    }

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
        private const val LINK = "https://example.com"
        private const val COVERED = 0f
        private const val SHOWN = 1f
        private const val TIMEOUT_MILLIS = 10_000L
    }
}
