package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertFalse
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
import java.time.Duration

/**
 * The editor hears of the keyboard from the window insets alone. It watches no insets animation, which would take the
 * keyboard's animation onto the main thread, and a keyboard that stays hidden for a moment counts as dismissed. The
 * production Simplenote application runs, because the editor loads its note from the application's notes bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorKeyboardInsetsTest {
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNoteWithTheKeyboardUp() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.save()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitForNoteInEditor()
        controller.windowFocusChanged(true)
        editor().requestFocus()
        idle(0)
        showKeyboard(true)
        assertTrue(editor().hasWindowFocus())
        assertFalse(fragment().isKeyboardDismissed())
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun theEditorWindowHasNoInsetsAnimationCallback() {
        val decor = controller.get().window.decorView

        // What the system asks to decide where to run the keyboard's animation. It looks at every view below.
        val hasCallback = View::class.java.getMethod("hasWindowInsetsAnimationCallback").invoke(decor) as Boolean

        assertFalse(hasCallback)
    }

    @Test
    fun aKeyboardThatStaysHiddenWasDismissed() {
        showKeyboard(false)
        idle(299)
        assertFalse(fragment().isKeyboardDismissed())

        idle(1)

        assertTrue(fragment().isKeyboardDismissed())
    }

    @Test
    fun leavingRightAfterTheKeyboardHidesIsNotADismissal() {
        showKeyboard(false)
        idle(100)

        controller.pause()
        idle(1000)

        assertFalse(fragment().isKeyboardDismissed())
    }

    @Test
    fun losingTheWindowRightAfterTheKeyboardHidesIsNotADismissal() {
        showKeyboard(false)
        idle(100)

        controller.windowFocusChanged(false)
        idle(1000)

        assertFalse(fragment().isKeyboardDismissed())
    }

    @Test
    fun aKeyboardThatComesBackWasNotDismissed() {
        showKeyboard(false)
        idle(100)

        showKeyboard(true)
        idle(1000)

        assertFalse(fragment().isKeyboardDismissed())
    }

    private fun showKeyboard(isVisible: Boolean) {
        val height = if (isVisible) 300 else 0
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), isVisible)
            .build()
        ViewCompat.dispatchApplyWindowInsets(fragment().requireView(), insets)
    }

    private fun editor(): SimplenoteEditText = fragment().requireView().findViewById(R.id.note_content)

    private fun fragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitForNoteInEditor() {
        // The editor loads its note on a background thread and shows it on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle(100)
            val editor = controller.get().supportFragmentManager.fragments
                .filterIsInstance<NoteEditorFragment>()
                .singleOrNull { it.view != null }
                ?.requireView()
                ?.findViewById<SimplenoteEditText>(R.id.note_content)
            if (editor != null && editor.text.toString() == CONTENT && editor.layout != null) {
                return
            }
            Thread.sleep(20)
        }
        throw AssertionError("The editor did not show the note in time")
    }

    private fun idle(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "keyboard-insets-test-note"
        private const val CONTENT = "A note to type in"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
