package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The share sheet calls the editor that opened it. When the system rebuilds NoteEditorActivity with the sheet open,
 * after the process was killed in the background or after a configuration change the activity does not handle (dark
 * mode), the sheet must stay open and act on the new editor's note, as it is stored by then. The production
 * Simplenote application runs, because the editor loads its note from the application's notes bucket. Robolectric's
 * Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its
 * pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityShareRestoreTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNoteAndShareSheet() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.save()
        waitUntil("the note is stored") {
            runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull() == CONTENT
        }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == CONTENT }
        assertTrue(openShareSheet().requireDialog().isShowing)
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun returningAfterProcessDeathKeepsTheSheetWorking() {
        // The system saves the activity's state when it stops, then kills the process in the background.
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
            .create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()

        assertTheRestoredSheetSharesTheNote()
    }

    @Test
    fun switchingDarkModeKeepsTheSheetWorking() {
        val activityBefore = controller.get()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))

        // NoteEditorActivity does not handle a uiMode change, so the system rebuilds it.
        assertNotSame(activityBefore, controller.get())
        assertTheRestoredSheetSharesTheNote()
    }

    @Test
    fun returningAfterProcessDeathOffersToUnpublishANotePublishedMeanwhile() {
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()
        val published: Note = application.mBuckets.notes.get(NOTE_KEY)
        published.setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
        published.isPublished = true
        published.save()
        waitUntil("the note is stored as published") { application.mBuckets.notes.get(NOTE_KEY).isPublished }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
            .create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == CONTENT }

        val sheet = controller.get().supportFragmentManager
            .findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        val dialog = sheet.requireDialog()
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.share_publish_button).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.share_unpublish_button).visibility)
    }

    @Test
    fun aLinkPublishedWhileTheProcessWasGoneCanBeCopiedFromTheRestoredSheet() {
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()
        val published: Note = application.mBuckets.notes.get(NOTE_KEY)
        published.setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
        published.isPublished = true
        published.save()
        waitUntil("the note is stored as published") { application.mBuckets.notes.get(NOTE_KEY).isPublished }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
            .create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == CONTENT }
        val dialog = (controller.get().supportFragmentManager
            .findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog).requireDialog()
        assertEquals(published.publishedUrl, dialog.findViewById<TextView>(R.id.share_published_url).text.toString())

        dialog.findViewById<View>(R.id.share_copy_link_button).performClick()
        idle()

        val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(published.publishedUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        val snackbar = controller.get().findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        assertEquals(application.getString(R.string.link_copied), snackbar?.text?.toString())
    }

    private fun assertTheRestoredSheetSharesTheNote() {
        waitUntil("the editor shows the note") { editor()?.text?.toString() == CONTENT }

        val restoredSheet = controller.get().supportFragmentManager
            .findFragmentByTag(ShareBottomSheetDialog.TAG) as? ShareBottomSheetDialog
        assertNotNull(restoredSheet)
        assertTrue("Share sheet should remain showing after rebuild", restoredSheet!!.requireDialog().isShowing)

        restoredSheet.requireDialog().findViewById<View>(R.id.share_other_button).performClick()
        idle()

        val chooser = shadowOf(controller.get()).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val shared: Intent = chooser.getParcelableExtra(Intent.EXTRA_INTENT)!!
        assertEquals(CONTENT, shared.getStringExtra(Intent.EXTRA_TEXT))
    }

    private fun openShareSheet(): ShareBottomSheetDialog {
        val fragment = editorFragment()
        fragment.shareNote()
        idle()
        return fragment.parentFragmentManager
            .findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
    }

    private fun editorIntent(): Intent = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)

    private fun editor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        // The editor loads its note on a background thread and reports back on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "share-restore-test-note"
        private const val CONTENT = "Shared note text"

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
