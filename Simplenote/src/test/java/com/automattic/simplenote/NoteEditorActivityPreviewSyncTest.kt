package com.automattic.simplenote

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.SeekBar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.BrowserUtils
import com.google.android.material.tabs.TabLayout
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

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

    private fun storeNote(published: Boolean = false) {
        val bucket = application.mBuckets.notes
        val note: Note = bucket.newObject(NOTE_KEY)
        note.content = CONTENT
        note.isMarkdownEnabled = true
        note.isPreviewEnabled = false
        note.isPublished = published
        note.setProperty(Note.PUBLISH_URL_PROPERTY, if (published) PUBLISH_URL else "")
        note.save()
        waitUntil("the note is stored") { bucket.count() == 1 }
        settle()
        // Synced at version 2, so that it has older versions and a change from another device can be merged into it.
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(NOTE_KEY, GHOST_VERSION, JSONObject(bucket.get(NOTE_KEY).properties.toString())))
    }

    private fun applyRemote(property: String, value: Any) {
        val patch = JSONObject().put(property, JSONObject().put("o", "r").put("v", value))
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

    private fun sharedText(): String? {
        chooseFromMenu(R.id.menu_share)
        val sheet = controller.get().supportFragmentManager.fragments.filterIsInstance<ShareBottomSheetDialog>().single()
        sheet.requireDialog().findViewById<View>(R.id.share_other_button).performClick()
        idle()
        @Suppress("DEPRECATION")
        val sent = shadowOf(controller.get()).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        return sent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    }

    private fun previewOlderRevision() {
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
    }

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

    private fun settle() {
        repeat(20) {
            idle()
            Thread.sleep(20)
        }
    }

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
