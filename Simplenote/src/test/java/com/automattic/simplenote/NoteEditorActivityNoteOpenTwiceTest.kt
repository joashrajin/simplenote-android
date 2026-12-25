package com.automattic.simplenote

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.google.android.material.tabs.TabLayout
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.CountDownLatch

/**
 * Following a link to another note and a link back opens the first note a second time, above the editor that already
 * shows it. Back then returns to that older editor, which must neither undo what the newer one changed nor keep
 * showing the old settings. The production Simplenote application runs, because the editor loads its note from the
 * application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and
 * the Simperium client loads one for its pinned certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityNoteOpenTwiceTest {
    private lateinit var application: Simplenote
    private val controllers = mutableListOf<ActivityController<NoteEditorActivity>>()

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun closeEditors() {
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun markdownTurnedOnInTheNewerEditorIsNotUndoneByTheOlderOne() {
        val older = storeAndOpenNote()

        changeInNewerEditor(older) { setMarkdown(it, true) }
        older.pause()
        settle()
        waitForLateSaves()

        assertTrue(storedNote().isMarkdownEnabled)
    }

    @Test
    fun markdownTurnedOffInTheNewerEditorIsNotUndoneByTheOlderOne() {
        val older = storeAndOpenNote(isMarkdownEnabled = true)

        changeInNewerEditor(older) { setMarkdown(it, false) }
        older.pause()
        settle()
        waitForLateSaves()

        assertEquals(false, storedNote().isMarkdownEnabled)
    }

    @Test
    fun theOlderEditorShowsTheTabsOnceTheNewerOneTurnedMarkdownOn() {
        val older = storeAndOpenNote()
        assertEquals(View.GONE, tabs(older).visibility)

        changeInNewerEditor(older) { setMarkdown(it, true) }

        assertEquals(View.VISIBLE, tabs(older).visibility)
    }

    // Both editors can be in front at once in split screen, so the older one saves without having resumed.
    @Test
    fun typingInTheOlderEditorKeepsTheMarkdownSettingOfTheNewerOne() {
        val older = storeAndOpenNote()
        val newer = openNote()
        setMarkdown(newer, true)
        waitUntil("Markdown is stored") { storedNote().isMarkdownEnabled }

        ReflectionHelpers.getField<EditText>(editor(older), "mContentEditText").setText(NEW_CONTENT)
        ReflectionHelpers.callInstanceMethod<Unit>(editor(older), "saveNote")

        waitUntil("the typing is stored") { storedNote().content == NEW_CONTENT }
        waitForLateSaves()
        assertTrue(storedNote().isMarkdownEnabled)
    }

    // Adding or removing a tag saves the whole note, not only its tags.
    @Test
    fun aTagAddedInTheOlderEditorKeepsThePinOfTheNewerOne() {
        val older = storeAndOpenNote()

        changeInNewerEditor(older) { changeStoredNote { isPinned = true } }
        editor(older).onTagAdded(TAG)

        waitUntil("the tag is stored") { storedNote().tags == listOf(TAG) }
        waitForLateSaves()
        assertTrue(storedNote().isPinned)
    }

    @Test
    fun aTagAddedInTheOlderEditorDoesNotRestoreANoteTheNewerOneTrashed() {
        val older = storeAndOpenNote()

        changeInNewerEditor(older) { changeStoredNote { isDeleted = true } }
        editor(older).onTagAdded(TAG)

        waitUntil("the tag is stored") { storedNote().tags == listOf(TAG) }
        waitForLateSaves()
        assertTrue(storedNote().isDeleted)
    }

    @Test
    fun theOlderEditorLeavesPreviewOnceTheNewerOneTurnedMarkdownOff() {
        val older = storeAndOpenNote(isMarkdownEnabled = true, isPreviewEnabled = true)
        assertEquals(TAB_PREVIEW, pager(older).currentItem)

        changeInNewerEditor(older) { setMarkdown(it, false) }

        assertEquals(TAB_EDIT, pager(older).currentItem)
        assertEquals(View.GONE, tabs(older).visibility)
    }

    @Test
    fun theOlderEditorsPreviewShowsTheTextOfTheNewerOne() {
        val older = storeAndOpenNote(isMarkdownEnabled = true, isPreviewEnabled = true)
        assertTrue(previewHtml(older).contains(CONTENT))

        changeInNewerEditor(older) { changeStoredNote { content = NEW_CONTENT } }

        assertEquals(TAB_PREVIEW, pager(older).currentItem)
        assertTrue(previewHtml(older).contains(NEW_CONTENT))
    }

    // Simperium asks its listeners in no particular order, and the last one to write wins.
    @Test
    fun aRemoteChangeKeepsTheTypingOfTheNewerEditorWhenTheOlderOneIsAskedLast() {
        assertEquals(NEW_CONTENT, remoteChangeWhileTypingInTheNewerEditor { older, newer -> listOf(newer, older) })
    }

    @Test
    fun aRemoteChangeKeepsTheTypingOfTheNewerEditorWhenTheOlderOneIsAskedFirst() {
        assertEquals(NEW_CONTENT, remoteChangeWhileTypingInTheNewerEditor { older, newer -> listOf(older, newer) })
    }

    // In split screen a paused editor is still in view, with what was typed there.
    @Test
    fun aRemoteChangeKeepsTheUnsavedTypingOfAPausedEditorInView() {
        val editor = storeAndOpenNote()
        editor.pause()
        settle()
        type(editor, NEW_CONTENT)
        val remote = storedNote()

        editor(editor).onBeforeUpdateObject(application.mBuckets.notes, remote)

        assertEquals(NEW_CONTENT, remote.content)
    }

    @Test
    fun whatIsTypedInAPausedEditorIsSavedWhenItStops() {
        val editor = storeAndOpenNote()
        editor.pause()
        settle()
        type(editor, NEW_CONTENT)

        editor.stop()

        waitUntil("the typing is stored") { storedNote().content == NEW_CONTENT }
    }

    // The change is merged into the stored note, which a save that is still on its way isn't part of yet.
    @Test
    fun aStoppedEditorsSaveThatIsNotStoredYetGoesIntoARemoteChange() {
        val editor = storeAndOpenNote()
        val release = CountDownLatch(1)
        // The bucket stores on a pool with fewer threads than this.
        repeat(Runtime.getRuntime().availableProcessors()) { application.mBuckets.notes.executeAsync { release.await() } }
        try {
            type(editor, NEW_CONTENT)
            editor.pause()
            idle()
            editor.stop()
            val remote = storedNote()
            assertEquals(CONTENT, remote.content)

            editor(editor).onBeforeUpdateObject(application.mBuckets.notes, remote)

            assertEquals(NEW_CONTENT, remote.content)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun anEditorOfANoteDeletedForGoodClosesAndSavesWhatWasTypedThereAsANewNote() {
        val older = storeAndOpenNote()
        type(older, NEW_CONTENT)

        changeInNewerEditor(older) { storedNote().delete() }

        assertTrue(older.get().isFinishing)
        waitUntil("the typing is kept") { storedContents() == listOf(NEW_CONTENT) }
        assertEquals(
            application.getString(R.string.note_deleted_elsewhere_edits_saved_as_new_note),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun anEditorOfANoteDeletedForGoodClosesWithoutCreatingANoteWhenNothingWasTyped() {
        val older = storeAndOpenNote()

        changeInNewerEditor(older) { storedNote().delete() }

        assertTrue(older.get().isFinishing)
        settle()
        waitForLateSaves()
        assertEquals(emptyList<String>(), storedContents())
        assertEquals(
            application.getString(R.string.note_deleted_elsewhere_while_editing),
            ShadowToast.getTextOfLatestToast()
        )
    }

    // The Edit tab doesn't resume while Preview shows.
    @Test
    fun aPreviewOfANoteDeletedForGoodCloses() {
        val older = storeAndOpenNote(isMarkdownEnabled = true, isPreviewEnabled = true)

        changeInNewerEditor(older) { storedNote().delete() }

        assertTrue(older.get().isFinishing)
    }

    // Logging out empties the bucket, and the note's text belongs to the account that left.
    @Test
    fun aNoteGoneWithALogoutIsNotSavedAsANewOne() {
        val editor = storeAndOpenNote()
        type(editor, NEW_CONTENT)
        editor.pause()
        settle()
        editor.stop()

        application.mBuckets.notes.reset()
        settle()
        editor.restart().resume()
        settle()
        waitForLateSaves()

        assertEquals(emptyList<String>(), storedContents())
    }

    // A widget opens its note on top of the running app, where editors that links left can be below it.
    @Test
    fun backFromAWidgetsEditorGoesToTheRunningNoteListAndNotToTheEditorsBelow() {
        val editor = storeAndOpenFromWidget(KEY_LIST_WIDGET_CLICK, root = NotesActivity::class.java)

        editor.get().onBackPressedDispatcher.onBackPressed()

        assertEquals(KEEPS_THE_NOTE_LIST, noteListStartedBy(editor).flags)
        assertTrue(editor.get().isFinishing)
    }

    @Test
    fun trashingANoteOpenedFromAWidgetShowsTheNoteList() {
        val editor = storeAndOpenFromWidget(KEY_WIDGET_CLICK, root = NotesActivity::class.java)

        trash(editor)

        assertEquals(KEEPS_THE_NOTE_LIST, noteListStartedBy(editor).flags)
        assertTrue(editor.get().isFinishing)
        waitUntil("the note is in the trash") { storedNote().isDeleted }
    }

    // The app was not running: the widget's editor is all there is.
    @Test
    fun trashingANoteOpenedFromAWidgetWithNothingBelowShowsTheNoteList() {
        val editor = storeAndOpenFromWidget(KEY_WIDGET_CLICK, root = NoteEditorActivity::class.java, isTaskRoot = true)

        trash(editor)

        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, noteListStartedBy(editor).flags)
        assertTrue(editor.get().isFinishing)
    }

    // A second tap on a widget can leave editors under the new one with no note list below them.
    @Test
    fun backFromAWidgetsEditorWithoutANoteListBelowReplacesTheTask() {
        val editor = storeAndOpenFromWidget(KEY_WIDGET_CLICK, root = NoteEditorActivity::class.java)

        editor.get().onBackPressedDispatcher.onBackPressed()

        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
            noteListStartedBy(editor).flags
        )
    }

    @Test
    fun deletingForGoodANoteOpenedFromAWidgetShowsTheNoteList() {
        val editor = storeAndOpenFromWidget(KEY_LIST_WIDGET_CLICK, root = NotesActivity::class.java)
        storedNote().apply {
            isDeleted = true
            save()
        }
        waitUntil("the note is in the trash") { storedNote().isDeleted }

        NoteUtils.showDialogDeletePermanently(editor.get(), storedNote())
        idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()

        waitUntil("the editor leaves") { editor.get().isFinishing }
        assertEquals(KEEPS_THE_NOTE_LIST, noteListStartedBy(editor).flags)
    }

    @Test
    fun aNoteDeletedForGoodElsewhereShowsTheNoteListFromAWidgetsEditor() {
        val editor = storeAndOpenFromWidget(KEY_LIST_WIDGET_CLICK, root = NotesActivity::class.java)

        storedNote().delete()
        editor(editor).onNoteDeletedRemotely(NOTE_KEY)

        waitUntil("the editor leaves") { editor.get().isFinishing }
        assertEquals(KEEPS_THE_NOTE_LIST, noteListStartedBy(editor).flags)
    }

    @Test
    fun trashingANoteOpenedFromALinkOnlyUncoversWhatIsBelow() {
        storeAndOpenNote()
        val linked = openNote()
        shadowOf(linked.get()).setIsTaskRoot(false)

        trash(linked)

        assertNull(shadowOf(linked.get()).nextStartedActivity)
        assertTrue(linked.get().isFinishing)
    }

    private fun storeAndOpenFromWidget(
        click: String,
        root: Class<out Activity>,
        isTaskRoot: Boolean = false,
    ): ActivityController<NoteEditorActivity> {
        storeNote()
        return openNote(isTaskRoot) { activity ->
            val stat = if (click == KEY_WIDGET_CLICK) NOTE_WIDGET_NOTE_TAPPED else NOTE_LIST_WIDGET_NOTE_TAPPED
            activity.intent.putExtra(click, stat)
            val task = ShadowAppTask.newInstance()
            Shadow.extract<ShadowAppTask>(task).setTaskInfo(
                ActivityManager.RecentTaskInfo().apply {
                    @Suppress("DEPRECATION")
                    id = activity.taskId
                    baseActivity = ComponentName(activity, root)
                }
            )
            shadowOf(application.getSystemService(ActivityManager::class.java)).setAppTasks(listOf(task))
        }
    }

    private fun trash(controller: ActivityController<NoteEditorActivity>) {
        val isTrashing = ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        ReflectionHelpers.callInstanceMethod<Unit>(editor(controller), "deleteNote", isTrashing)
    }

    private fun noteListStartedBy(controller: ActivityController<NoteEditorActivity>): Intent {
        val started = shadowOf(controller.get()).nextStartedActivity
        assertNotNull("no screen was started", started)
        assertEquals(IntentUtils.maybeAliasedIntent(application).component, started.component)
        return started
    }

    private fun remoteChangeWhileTypingInTheNewerEditor(
        order: (NoteEditorFragment, NoteEditorFragment) -> List<NoteEditorFragment>,
    ): String {
        val older = storeAndOpenNote()
        older.pause()
        settle()
        older.stop()
        val newer = openNote()
        type(newer, NEW_CONTENT)
        val remote = storedNote()

        order(editor(older), editor(newer)).forEach { it.onBeforeUpdateObject(application.mBuckets.notes, remote) }

        return remote.content
    }

    private fun type(controller: ActivityController<NoteEditorActivity>, text: String) {
        ReflectionHelpers.getField<EditText>(editor(controller), "mContentEditText").setText(text)
    }

    private fun storedContents(): List<String> {
        val cursor = application.mBuckets.notes.allObjects()
        return cursor.use { generateSequence { if (it.moveToNext()) it.getObject().content else null }.toList() }
    }

    private fun storeAndOpenNote(
        isMarkdownEnabled: Boolean = false,
        isPreviewEnabled: Boolean = false,
    ): ActivityController<NoteEditorActivity> {
        storeNote(isMarkdownEnabled, isPreviewEnabled)
        return openNote()
    }

    private fun storeNote(isMarkdownEnabled: Boolean = false, isPreviewEnabled: Boolean = false) {
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.isMarkdownEnabled = isMarkdownEnabled
        note.isPreviewEnabled = isPreviewEnabled
        // A note without a date reads as changed just now, so newer than any change made since.
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -1) }
        note.save()
        waitUntil("the note is stored") { storedNote().content == CONTENT }
    }

    // As SimplenoteLinkify opens a linked note.
    private fun openNote(
        isTaskRoot: Boolean? = null,
        beforeCreate: (NoteEditorActivity) -> Unit = {},
    ): ActivityController<NoteEditorActivity> {
        val note = storedNote()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent)
        isTaskRoot?.let { shadowOf(controller.get()).setIsTaskRoot(it) }
        beforeCreate(controller.get())
        controller.setup()
        controllers.add(controller)
        waitUntil("the editor shows the note") {
            ReflectionHelpers.getField<Note?>(editor(controller), "mNote") != null &&
                !ReflectionHelpers.getField<Boolean>(editor(controller), "mIsLoadingNote")
        }
        settle()
        return controller
    }

    // Leaves [older] for a second editor of the same note, and goes Back to it after [change].
    private fun changeInNewerEditor(
        older: ActivityController<NoteEditorActivity>,
        change: (ActivityController<NoteEditorActivity>) -> Unit,
    ) {
        older.pause()
        settle()
        older.stop()
        val newer = openNote()
        change(newer)
        settle()
        controllers.remove(newer)
        newer.pause().stop().destroy()
        settle()
        older.restart().resume()
        settle()
    }

    private fun setMarkdown(controller: ActivityController<NoteEditorActivity>, isEnabled: Boolean) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            editor(controller),
            "setMarkdown",
            ClassParameter.from(Boolean::class.javaPrimitiveType, isEnabled)
        )
    }

    private fun changeStoredNote(change: Note.() -> Unit) {
        val note = storedNote()
        note.change()
        note.save()
    }

    private fun storedNote(): Note = application.mBuckets.notes.get(NOTE_KEY)

    private fun editor(controller: ActivityController<NoteEditorActivity>): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun previewHtml(controller: ActivityController<NoteEditorActivity>): String {
        val webView = ReflectionHelpers.getField<WebView>(
            requireNotNull(controller.get().getNoteMarkdownFragment()),
            "mMarkdown"
        )
        return shadowOf(webView).lastLoadDataWithBaseURL?.data.orEmpty()
    }

    private fun pager(controller: ActivityController<NoteEditorActivity>): ViewPager2 =
        controller.get().findViewById(R.id.pager)

    private fun tabs(controller: ActivityController<NoteEditorActivity>): TabLayout =
        controller.get().findViewById(R.id.tabs)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    // Lets the editors' reads and saves, which run in the background, finish.
    private fun settle() = RobolectricTestSync.settle()

    // A save that should not happen can also come late in real time, which settle() is too short to see.
    private fun waitForLateSaves() = RobolectricTestSync.awaitQuiet(LATE_SAVE_QUIET)

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (runCatching(condition).getOrDefault(false)) {
                return
            }
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    companion object {
        private val LATE_SAVE_QUIET = Duration.ofMillis(500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "note-key"
        private const val CONTENT = "Linked from another note"
        private const val NEW_CONTENT = "Changed in the newer editor"
        private const val TAG = "work"
        private const val TAB_EDIT = 0
        private const val TAB_PREVIEW = 1
        private const val KEEPS_THE_NOTE_LIST = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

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
