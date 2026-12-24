package com.automattic.simplenote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager.widget.ViewPager
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.PrefUtils
import com.google.android.material.tabs.TabLayout
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Preview tab hides the editor without resuming it, while the toolbar there acts on the editor's note. The editor
 * has to go on hearing of changes, or a publish is never confirmed and then reversed, and its actions use an old note.
 * A change from another device is applied through the bucket, as Simperium does. The production Simplenote application
 * runs, because the editor loads its note from the application's notes bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityPreviewSyncTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun prepare() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        // Publishing needs a network.
        val connectivity = application.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(
            android.content.pm.PackageInfo().apply { packageName = "com.google.android.webview" }
        )
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun unpublishingFromThePreviewTabIsConfirmedAndStays() {
        storeNote(published = true)
        open()
        selectPreviewTab()

        unpublishAndConfirm()

        assertPublishedAfterTheTimeout(false)
    }

    @Test
    fun publishingFromThePreviewTabIsConfirmedAndStays() {
        storeNote(published = false)
        open()
        selectPreviewTab()

        chooseFromMenu(R.id.menu_publish, checked = false)
        // The note only counts as published once the server has given it a URL.
        waitUntil("the publish is stored") { stored().getSystemTags().toString().contains("published") }
        applyRemote(Note.PUBLISH_URL_PROPERTY, PUBLISH_URL)

        assertPublishedAfterTheTimeout(true)
    }

    @Test
    fun unpublishingAfterOpeningStraightIntoPreviewStays() {
        storeNote(published = true)
        open(preview = true)

        unpublishAndConfirm()

        assertPublishedAfterTheTimeout(false)
    }

    @Test
    fun unpublishingAfterThePreviewTabWasRebuiltStays() {
        storeNote(published = true)
        open()
        selectPreviewTab()
        controller.recreate()
        waitForNote()

        unpublishAndConfirm()

        assertPublishedAfterTheTimeout(false)
    }

    @Test
    fun unpublishingAfterProcessDeathOnThePreviewTabStays() {
        storeNote(published = true)
        open()
        selectPreviewTab()
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview = false)).setup(state)
        waitForNote()

        unpublishAndConfirm()

        assertPublishedAfterTheTimeout(false)
    }

    @Test
    fun leavingWhileAnUnpublishIsUnconfirmedKeepsItUnpublished() {
        storeNote(published = true)
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_publish, checked = true)
        waitUntil("the unpublish is stored") { !stored().isPublished }

        controller.pause().stop()

        assertPublishedAfterTheTimeout(false)
    }

    @Test
    fun sharingFromPreviewAfterARemoteEditSendsTheNewText() {
        storeNote()
        open()
        selectPreviewTab()

        applyRemote(Note.CONTENT_PROPERTY, REMOTE)

        assertEquals(REMOTE, sharedText())
    }

    @Test
    fun comingBackToThePreviewTabCatchesUpWithAnEditMadeAway() {
        storeNote()
        open()
        selectPreviewTab()
        controller.pause().stop()
        applyRemote(Note.CONTENT_PROPERTY, REMOTE)
        controller.restart().resume().visible()
        settle()

        assertEquals(REMOTE, sharedText())
    }

    @Test
    fun theMenuOffersRestoreAfterARemoteTrash() {
        storeNote()
        open()
        selectPreviewTab()

        applyRemote(Note.DELETED_PROPERTY, true)

        waitUntil("the menu offers Restore") {
            menuItem(R.id.menu_trash).title.toString() == application.getString(R.string.restore)
        }
    }

    @Test
    fun restoringFromHistoryAfterARemoteEditMakesNoCopy() {
        storeNote()
        open()
        selectPreviewTab()
        previewOlderRevision()

        applyRemote(Note.CONTENT_PROPERTY, REMOTE)
        editorFragment().onHistoryRestoreClicked()
        settle()

        waitUntil("the restored revision is saved") { stored().content == OLDER }
        assertEquals(1, application.mBuckets.notes.count())
    }

    // Turning Markdown off moves the pager to Edit, which resumes the editor in the middle of the restore.
    @Test
    fun restoringFromHistoryAfterMarkdownWasTurnedOffElsewhereMakesNoCopy() {
        storeNote()
        open()
        selectPreviewTab()
        previewOlderRevision()
        // Or Simperium merges the unsent Preview tag over the other device's change.
        markSynced()

        applyRemote(Note.CONTENT_PROPERTY to REMOTE, Note.SYSTEM_TAGS_PROPERTY to JSONArray(listOf("preview")))
        assertFalse("the other device turned Markdown off", stored().isMarkdownEnabled)
        editorFragment().onHistoryRestoreClicked()
        settle()

        waitUntil("the restored revision is saved") { stored().content == OLDER }
        assertEquals(1, application.mBuckets.notes.count())
        assertFalse(stored().isMarkdownEnabled)
        assertEquals(0, pager().currentItem)
    }

    @Test
    fun aRemoteEditLeavesTheRevisionShownInPreview() {
        storeNote()
        open()
        selectPreviewTab()
        previewOlderRevision()
        waitUntil("Preview shows the revision") { previewHtml().contains(OLDER) }

        applyRemote(Note.CONTENT_PROPERTY, REMOTE)
        settle()

        assertTrue(previewHtml(), previewHtml().contains(OLDER))
    }

    // A guard rather than a proof: the editor saves as it is hidden, and a change merged later must keep that text.
    @Test
    fun textTypedJustBeforeSwitchingToPreviewSurvivesARemoteChange() {
        storeNote()
        open()
        editor().append(TYPED)

        selectPreviewTab()
        applyRemote(Note.TAGS_PROPERTY, JSONArray(listOf("remote")))
        settle()

        assertEquals(CONTENT + TYPED, stored().content)
        assertEquals(listOf("remote"), stored().tags)
        assertEquals(1, application.mBuckets.notes.count())
    }

    @Test
    fun comingBackAfterMarkdownWasTurnedOffElsewhereShowsTheEditPage() {
        storeNote()
        open()
        selectPreviewTab()
        finishPageScroll()
        assertEquals("starts on the Preview page", pager().width, pager().scrollX)
        controller.pause().stop()

        // As a second editor of the note does.
        stored().apply { isMarkdownEnabled = false }.save()
        waitUntil("Markdown is off in the store") { !stored().isMarkdownEnabled }
        controller.restart().resume().visible()
        settle()

        assertEquals("shows the Edit page", 0, pager().scrollX)
        assertEquals(0, pager().currentItem)
        assertEquals(View.GONE, tabs().visibility)
        assertTrue(editorFragment().isResumed)
        waitUntil("the Edit page is saved") { !stored().isPreviewEnabled }
    }

    @Test
    fun turningMarkdownOffFromThePreviewTabSticks() {
        storeNote()
        open()
        selectPreviewTab()

        chooseFromMenu(R.id.menu_markdown, checked = true)
        settle()

        waitUntil("Markdown is off in the store") { !stored().isMarkdownEnabled }
        assertFalse(stored().isPreviewEnabled)
        assertFalse(PrefUtils.getBoolPref(application, PrefUtils.PREF_MARKDOWN_ENABLED, true))
        assertFalse(ReflectionHelpers.getField<Boolean>(editorFragment(), "mIsMarkdownEnabled"))
        assertEquals(0, pager().currentItem)
        assertEquals(View.GONE, tabs().visibility)

        // The activity saves its own flag: a rebuilt editor must not bring the tabs back.
        controller.recreate()
        waitForNote()

        assertEquals(View.GONE, tabs().visibility)
        assertFalse(stored().isMarkdownEnabled)
    }

    // Left on Preview, then Markdown turned off on another device: the note keeps its Preview tag.
    @Test
    fun openingAndLeavingANoteWithAStalePreviewTagDoesNotChangeIt() {
        val anHourAgo = Calendar.getInstance().apply { add(Calendar.HOUR, -1) }
        storeNote(markdown = false, preview = true, modified = anHourAgo)
        val modified = stored().modificationDate.timeInMillis
        val note = intent(preview = true).putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, note).setup()
        waitForNote()

        controller.pause().stop()
        settle()

        assertEquals("looking is not editing", modified, stored().modificationDate.timeInMillis)
        assertTrue(stored().isPreviewEnabled)
    }

    // The launch's flags come from a list row, which can be out of date: another device turned Preview off.
    @Test
    fun openingFromARowThatStillSaysPreviewShowsTheEditPageAndSavesNothing() {
        storeNote()
        val saves = openFromARow(markdown = true, preview = true)

        assertEquals(0, pager().currentItem)
        assertEquals(View.VISIBLE, tabs().visibility)
        leaveAndAssertNothingSaved(saves)
        assertFalse(stored().isPreviewEnabled)
    }

    @Test
    fun openingFromARowThatStillSaysMarkdownHidesTheTabsAndSavesNothing() {
        storeNote(markdown = false)
        val saves = openFromARow(markdown = true, preview = true)

        assertEquals(0, pager().currentItem)
        assertEquals(View.GONE, tabs().visibility)
        leaveAndAssertNothingSaved(saves)
        assertFalse(stored().isPreviewEnabled)
    }

    @Test
    fun openingFromARowThatDoesNotSayMarkdownYetShowsTheNotesOwnPage() {
        storeNote(preview = true)
        val saves = openFromARow(markdown = false, preview = false)

        assertEquals(View.VISIBLE, tabs().visibility)
        assertEquals(1, pager().currentItem)
        leaveAndAssertNothingSaved(saves)
        assertTrue(stored().isPreviewEnabled)
    }

    @Test
    fun openingANoteLeftOnPreviewSavesNothing() {
        storeNote(preview = true)
        val saves = openFromARow(markdown = true, preview = true)

        assertEquals(1, pager().currentItem)
        controller.recreate()
        waitForNote()

        assertEquals(1, pager().currentItem)
        leaveAndAssertNothingSaved(saves)
    }

    @Test
    fun aPageTappedBeforeTheNoteLoadsIsKept() {
        storeNote()
        val release = holdNoteReads()
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview = false)).setup()
        controller.get().findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        release.countDown()
        waitForNote()

        assertEquals(1, pager().currentItem)
        waitUntil("the chosen page is saved") { stored().isPreviewEnabled }
    }

    @Test
    fun tabsTappedBeforeTheNoteLoadsGoWhenTheNoteHasNoMarkdown() {
        storeNote(markdown = false)
        val release = holdNoteReads()
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview = false)).setup()
        controller.get().findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        release.countDown()
        waitForNote()

        assertEquals(View.GONE, tabs().visibility)
        assertEquals(0, pager().currentItem)
        assertFalse(stored().isPreviewEnabled)
    }

    @Test
    fun anEditorRecreatedBeforeTheNoteLoadsStillShowsTheNotesOwnPage() {
        storeNote()
        val release = holdNoteReads()
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview = true)).setup()
        controller.recreate()
        release.countDown()
        waitForNote()

        assertEquals(0, pager().currentItem)
        assertFalse(stored().isPreviewEnabled)
    }

    @Test
    fun theInfoShareAndHistoryShortcutsOpenTheirSheetsFromThePreviewTab() {
        storeNote()
        open()
        selectPreviewTab()

        pressControl(KeyEvent.KEYCODE_I)
        closeSheet<InfoBottomSheetDialog>()
        pressControl(KeyEvent.KEYCODE_S)
        closeSheet<ShareBottomSheetDialog>()
        pressControl(KeyEvent.KEYCODE_H)
        closeSheet<HistoryBottomSheetDialog>()
    }

    @Test
    fun copyLinkFromThePreviewTabCopiesThePublishedUrl() {
        storeNote(published = true)
        open()
        selectPreviewTab()

        chooseFromMenu(R.id.menu_copy)

        assertEquals(stored().publishedUrl, clipboardText())
        // An earlier test's indefinite snackbar may have to leave first.
        waitUntil("the copy is announced") { snackbarText() == application.getString(R.string.link_copied) }
    }

    @Test
    fun copyLinkIsDisabledOnThePreviewTabForAnUnpublishedNote() {
        storeNote()
        open()
        selectPreviewTab()

        assertFalse(menuItem(R.id.menu_copy).isEnabled)
    }

    @Test
    fun copyLinkFollowsAnUnpublishMadeBeforeThePreviewTabWasShown() {
        storeNote(published = true)
        open()
        applyRemote(Note.PUBLISH_URL_PROPERTY, "")

        selectPreviewTab()

        assertFalse(menuItem(R.id.menu_copy).isEnabled)
    }

    @Test
    fun copyLinkFromAMenuLeftOpenOverAnUnpublishedNoteKeepsTheClipboard() {
        application.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("mine", "keep me"))
        storeNote(published = true)
        open()
        selectPreviewTab()
        val copy = menuItem(R.id.menu_copy)
        assertTrue(copy.isEnabled)

        applyRemote(Note.PUBLISH_URL_PROPERTY, "")
        assertTrue(controller.get().onOptionsItemSelected(copy))
        idle()

        assertEquals("keep me", clipboardText())
    }

    @Test
    fun collaboratorsFromThePreviewTabOpenForTheNote() {
        storeNote()
        open()
        selectPreviewTab()

        chooseFromMenu(R.id.menu_collaborators)

        val started = shadowOf(controller.get()).nextStartedActivity
        assertEquals(CollaboratorsActivity::class.java.name, started.component?.className)
        assertEquals(NOTE_KEY, started.getStringExtra(CollaboratorsActivity.NOTE_ID_ARG))
    }

    @Test
    fun collaboratorsFromThePreviewTabDoNothingWithoutANote() {
        storeNote()
        open()
        selectPreviewTab()
        val collaborators = menuItem(R.id.menu_collaborators)
        ReflectionHelpers.setField(editorFragment(), "mNote", null)

        assertTrue(controller.get().onOptionsItemSelected(collaborators))

        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun aHistorySheetOverPreviewReturnsToItsRevisionAfterProcessDeath() {
        storeNote()
        open()
        selectPreviewTab()
        val older = previewOlderRevision()

        returnAfterProcessDeath { RevisionsResult.Success(listOf(older)) }

        waitUntil("Preview shows the revision again") { previewHtml().contains(OLDER) }
        assertEquals(OLDER, editor().text.toString())
        assertTrue(historySheet()!!.isHistoryLoaded)
        assertEquals(CONTENT, stored().content)
    }

    @Test
    fun aHistorySheetOverPreviewLoadsAgainAfterTheEditorWasStopped() {
        storeNote()
        open()
        selectPreviewTab()
        val older = previewOlderRevision()
        var isConnected = false
        var requests = 0
        returnAfterProcessDeath {
            requests++
            if (isConnected) RevisionsResult.Success(listOf(older)) else RevisionsResult.Failure
        }
        waitUntil("the versions are asked for") { requests > 0 }

        controller.pause().stop()
        // One retry may already be queued.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val requestsWhenStopped = requests
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertEquals("nothing is asked for while away", requestsWhenStopped, requests)
        isConnected = true
        controller.restart().resume().visible()

        waitUntil("Preview shows the revision again") { previewHtml().contains(OLDER) }
        assertTrue(historySheet()!!.isHistoryLoaded)
    }

    @Test
    fun aHistorySheetRebuiltOverPreviewDoesNotStayLoading() {
        storeNote()
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_history)
        // The request of the editor that goes is cancelled with it.
        historySheet()!!.beginRevisionsRequest()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))
        waitForNote()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        settle()

        assertNull(historySheet())
        assertEquals(application.getString(R.string.error_history), ShadowToast.getTextOfLatestToast())
    }

    // Before Android 10 a hidden dialog still counts as showing, and dismissing it on a stopped screen can throw.
    @Test
    @Config(sdk = [28])
    fun aHistorySheetOverPreviewThatTimesOutWhileAwayIsDismissed() {
        storeNote()
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_history)
        // No versions arrive; rebuild the sheet so the rebuilt-sheet timeout path runs behind Preview.
        historySheet()!!.beginRevisionsRequest()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))
        waitForNote()

        controller.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        controller.restart().resume().visible()
        settle()

        assertNull(historySheet())
    }

    @Test
    fun comingBackToPreviewLeavesTheRevisionShown() {
        storeNote()
        open()
        selectPreviewTab()
        previewOlderRevision()
        waitUntil("Preview shows the revision") { previewHtml().contains(OLDER) }

        leaveAndComeBack { applyRemote(Note.CONTENT_PROPERTY, REMOTE) }

        assertTrue(previewHtml(), previewHtml().contains(OLDER))

        historySheet()!!.requireDialog().findViewById<View>(R.id.cancel_history_button).performClick()
        waitUntil("Preview shows the synced text") { previewHtml().contains(REMOTE) }
    }

    @Test
    fun aPublishConfirmedWhileAwayIsReportedOnReturnAndStays() {
        storeNote()
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        leaveAndComeBack { applyRemote(Note.PUBLISH_URL_PROPERTY, PUBLISH_URL) }

        waitForSnackbar(R.string.publish_successful)
        assertPublishedAfterTheTimeout(true)
    }

    @Test
    fun anUnpublishConfirmedWhileAwayIsReportedOnReturnAndStays() {
        storeNote(published = true)
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_publish, checked = true)
        waitUntil("the unpublish is stored") { !isTaggedPublished() }

        leaveAndComeBack { applyRemote(Note.PUBLISH_URL_PROPERTY, "") }

        waitForSnackbar(R.string.unpublish_successful)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25))
        settle()
        assertFalse(isTaggedPublished())
    }

    @Test
    fun aPublishConfirmedWithAnEditWhileAwayIsReportedAsPublished() {
        storeNote()
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        leaveAndComeBack {
            applyRemote(Note.CONTENT_PROPERTY to REMOTE, Note.PUBLISH_URL_PROPERTY to PUBLISH_URL)
        }

        waitForSnackbar(R.string.publish_successful)
    }

    // The server may have acted on a request whose answer never arrived, so nothing is put back.
    @Test
    fun anUnpublishUnansweredOnReturnIsDroppedWithoutRepublishing() {
        storeNote(published = true)
        open()
        selectPreviewTab()
        chooseFromMenu(R.id.menu_publish, checked = true)
        waitUntil("the unpublish is stored") { !isTaggedPublished() }

        leaveAndComeBack()
        assertGivenUp(R.string.unpublishing)

        assertFalse(isTaggedPublished())
    }

    @Test
    fun aPublishFromTheEditTabUnansweredOnReturnIsDropped() {
        storeNote()
        open()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        leaveAndComeBack()
        assertGivenUp(R.string.publishing)

        assertTrue(isTaggedPublished())
    }

    // Another window or a system dialog over the editor pauses it without stopping it.
    @Test
    fun aPublishLeftUnansweredByAPauseIsDropped() {
        storeNote()
        open()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        controller.pause()
        settle()
        controller.resume()
        settle()

        assertGivenUp(R.string.publishing)
    }

    @Test
    fun aLaterReturnStartsTheWaitForAPublishOver() {
        storeNote()
        open()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        leaveAndComeBack()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
        leaveAndComeBack()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        settle()

        assertGivenUp(R.string.publishing)
    }

    // Switching to Preview pauses the editor, which goes on hearing of changes there.
    @Test
    fun aPublishLeftForThePreviewTabStillTimesOut() {
        storeNote()
        open()
        chooseFromMenu(R.id.menu_publish)
        waitUntil("the publish is stored") { isTaggedPublished() }

        selectPreviewTab()

        assertGivenUp(R.string.publishing)
    }

    // A search keeps a new editor on the Edit tab, but a rebuilt one goes back to the tab it was on.
    @Test
    fun unpublishingFromAPreviewRebuiltOverASearchStays() {
        storeNote(published = true)
        val search = intent(preview = false).putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 0 0 7")
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, search).setup()
        waitForNote()
        selectPreviewTab()
        controller.recreate()
        waitForNote()
        assertEquals(1, pager().currentItem)

        unpublishAndConfirm()

        assertPublishedAfterTheTimeout(false)
    }

    private fun unpublishAndConfirm() {
        chooseFromMenu(R.id.menu_publish, checked = true)
        waitUntil("the unpublish is stored") { !stored().isPublished }
        applyRemote(Note.PUBLISH_URL_PROPERTY, "")
    }

    // The editor reverses a publish or unpublish it heard nothing about for twenty seconds.
    private fun assertPublishedAfterTheTimeout(isPublished: Boolean) {
        settle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25))
        settle()
        assertEquals(isPublished, stored().isPublished)
    }

    private fun storeNote(
        published: Boolean = false,
        markdown: Boolean = true,
        preview: Boolean = false,
        modified: Calendar = Calendar.getInstance(),
    ) {
        val bucket = application.mBuckets.notes
        val note: Note = bucket.newObject(NOTE_KEY)
        note.content = CONTENT
        note.isMarkdownEnabled = markdown
        note.isPreviewEnabled = preview
        // Without a stored date each read says "now", and the editor takes a later read for a newer note.
        note.modificationDate = modified
        note.isPublished = published
        note.setProperty(Note.PUBLISH_URL_PROPERTY, if (published) PUBLISH_URL else "")
        note.save()
        waitUntil("the note is stored") { bucket.count() == 1 }
        settle()
        markSynced()
    }

    // Synced at version 2, so that it has older versions and a change from another device can be merged into it.
    private fun markSynced() {
        val bucket = application.mBuckets.notes
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(NOTE_KEY, GHOST_VERSION, JSONObject(bucket.get(NOTE_KEY).properties.toString())))
    }

    private fun applyRemote(property: String, value: Any) = applyRemote(property to value)

    private fun applyRemote(vararg changes: Pair<String, Any>) {
        val patch = JSONObject()
        changes.forEach { (property, value) -> patch.put(property, JSONObject().put("o", "r").put("v", value)) }
        application.mBuckets.notes.applyRemoteChange(
            RemoteChange(
                "another-device",
                NOTE_KEY,
                JSONArray(listOf("change-id")),
                "change-version",
                GHOST_VERSION,
                GHOST_VERSION + 1,
                RemoteChange.OPERATION_MODIFY,
                patch,
            )
        )
        settle()
    }

    private fun intent(preview: Boolean) = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
        .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, preview)

    // Returns the keys of the notes saved from here on, whether or not the save changed anything.
    private fun openFromARow(markdown: Boolean, preview: Boolean): List<String> {
        val saves = CopyOnWriteArrayList<String>()
        application.mBuckets.notes.addOnSaveObjectListener { _, note -> saves.add(note.simperiumKey) }
        val row = intent(preview).putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, markdown)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, row).setup()
        waitForNote()
        return saves
    }

    // Reads of notes off the main thread wait, as behind a slow database.
    private fun holdNoteReads(): CountDownLatch {
        val bucket = application.mBuckets.notes
        val ghosts = ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
        val release = CountDownLatch(1)
        val held = object : GhostStorageProvider by ghosts {
            override fun getGhost(of: Bucket<*>?, key: String?): Ghost {
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    release.await(10, TimeUnit.SECONDS)
                }
                return ghosts.getGhost(of, key)
            }
        }
        ReflectionHelpers.setField(bucket, "mGhostStore", held)
        return release
    }

    private fun leaveAndAssertNothingSaved(saves: List<String>) {
        controller.pause().stop()
        settle()

        assertEquals(emptyList<String>(), saves.toList())
    }

    private fun open(preview: Boolean = false) {
        if (preview) {
            val note: Note = application.mBuckets.notes.get(NOTE_KEY)
            note.isPreviewEnabled = true
            note.save()
        }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview)).setup()
        waitForNote()
    }

    private fun waitForNote() {
        waitUntil("the editor shows the note") { findEditor()?.text?.toString() == CONTENT }
        settle()
    }

    private fun selectPreviewTab() {
        controller.get().findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        settle()
    }

    private fun menuItem(id: Int): MenuItem {
        controller.get().invalidateOptionsMenu()
        idle()
        return shadowOf(controller.get()).optionsMenu.findItem(id)
    }

    private fun chooseFromMenu(id: Int, checked: Boolean = false) {
        val item = menuItem(id)
        assertTrue("the menu item is enabled", item.isEnabled)
        assertEquals(checked, item.isChecked)
        controller.get().onOptionsItemSelected(item)
        idle()
    }

    private fun pressControl(key: Int) {
        val press = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, key, 0, KeyEvent.META_CTRL_ON)
        assertTrue(controller.get().onKeyUp(key, press))
        idle()
    }

    private inline fun <reified T : DialogFragment> closeSheet() {
        val sheet = controller.get().supportFragmentManager.fragments.filterIsInstance<T>().single()
        assertTrue(sheet.requireDialog().isShowing)
        sheet.dismiss()
        settle()
    }

    private fun sharedText(): String? {
        chooseFromMenu(R.id.menu_share)
        val sheet = controller.get().supportFragmentManager.fragments
            .filterIsInstance<ShareBottomSheetDialog>()
            .single()
        sheet.requireDialog().findViewById<View>(R.id.share_other_button).performClick()
        idle()
        @Suppress("DEPRECATION")
        val sent = shadowOf(controller.get()).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        return sent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    }

    private fun previewOlderRevision(): Note {
        chooseFromMenu(R.id.menu_history)
        waitUntil("the history preview is open") {
            ReflectionHelpers.getField<Boolean>(editorFragment(), "mIsHistoryPreviewActive")
        }
        val sheet = controller.get().supportFragmentManager.fragments
            .filterIsInstance<HistoryBottomSheetDialog>()
            .single()
        val olderRevision = Note(NOTE_KEY).apply {
            content = OLDER
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()
        assertEquals(OLDER, editor().text.toString())
        return olderRevision
    }

    private fun historySheet() = controller.get().supportFragmentManager
        .findFragmentByTag(HistoryBottomSheetDialog.TAG) as? HistoryBottomSheetDialog

    // The system saves the activity's state when it stops, then kills the process in the background.
    private fun returnAfterProcessDeath(loadRevisions: () -> RevisionsResult) {
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent(preview = false)).create(state)
        val editor = editorFragment()
        val repository = object : NotesRepository by editor.notesRepository {
            override suspend fun getRevisions(key: String, max: Int) = loadRevisions()
        }
        ReflectionHelpers.setField(editor, "mNoteEditorStreams", NoteEditorStreams(repository, editor.lifecycleScope))
        controller.start().restoreInstanceState(state).postCreate(state).resume().visible()
    }

    private fun leaveAndComeBack(whileAway: () -> Unit = {}) {
        controller.pause().stop()
        settle()
        whileAway()
        controller.restart().resume().visible()
        settle()
    }

    private fun pager(): ViewPager = controller.get().findViewById(R.id.pager)

    private fun tabs(): View = controller.get().findViewById(R.id.tabs)

    // A tapped tab scrolls there smoothly, which finishes here only once the pager is asked to compute it.
    private fun finishPageScroll() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        pager().computeScroll()
    }

    private fun clipboardText(): String? = application.getSystemService(ClipboardManager::class.java)
        .primaryClip?.getItemAt(0)?.text?.toString()

    private fun snackbarText(): String? = controller.get()
        .findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        ?.text?.toString()

    private fun waitForSnackbar(message: Int) {
        val expected = application.getString(message)
        waitUntil("the snackbar says $expected") { snackbarText() == expected }
    }

    // The message for a pending request stays up until the editor hears an answer or gives up.
    private fun assertGivenUp(message: Int) {
        val pending = application.getString(message)
        assertEquals(pending, snackbarText())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25))
        waitUntil("$pending is gone") { snackbarText() != pending }
        settle()
    }

    private fun isTaggedPublished() = stored().getSystemTags().toString().contains("published")

    private fun previewHtml(): String {
        val webView = controller.get().findViewById<View>(R.id.markdown) as WebView
        return shadowOf(webView).lastLoadDataWithBaseURL?.data.orEmpty()
    }

    private fun stored(): Note = application.mBuckets.notes.get(NOTE_KEY)

    private fun findEditor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editor(): EditText = findEditor()!!

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    // The editor reads and writes its note on a background thread and hands the result to the main thread.
    private fun waitUntil(what: String, condition: () -> Boolean) {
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

    private fun settle() = RobolectricTestSync.settle(Duration.ofSeconds(1))

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "preview-sync-note"
        private const val CONTENT = "Preview sync\n\nbody"
        private const val OLDER = "Older version"
        private const val REMOTE = "Edited on another device"
        private const val TYPED = " typed"
        private const val PUBLISH_URL = "abc123"
        private const val GHOST_VERSION = 2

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
