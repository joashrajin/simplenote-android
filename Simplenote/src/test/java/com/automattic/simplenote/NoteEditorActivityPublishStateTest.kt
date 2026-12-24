package com.automattic.simplenote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * Publish and unpublish, against changes from another device. The production Simplenote application runs, because the
 * editor loads its note from the application's notes bucket, and a change from another device is applied by that
 * bucket as Simperium applies one. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told
 * otherwise, and the Simperium client loads one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityPublishStateTest {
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
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun anOpenShareSheetFollowsARemoteUnpublish() {
        open(published = true)
        val sheet = openShareSheet()

        unpublishElsewhere()

        assertEquals(View.VISIBLE, sheet.view(R.id.share_publish_button).visibility)
        assertEquals(View.GONE, sheet.view(R.id.share_published_link_container).visibility)
    }

    @Test
    fun anOpenShareSheetFollowsARemotePublish() {
        open(published = false)
        val sheet = openShareSheet()

        publishElsewhere()
        sheet.view(R.id.share_copy_link_button).performClick()
        idle()

        assertEquals(stored().publishedUrl, clipboardText())
    }

    @Test
    fun anOpenShareSheetFollowsAnUnpublishMadeWhileTheEditorWasAway() {
        open(published = true)
        val sheet = openShareSheet()
        controller.pause().stop()
        settle()

        unpublishElsewhere()
        controller.restart().resume()
        settle()

        assertEquals(View.VISIBLE, sheet.view(R.id.share_publish_button).visibility)
    }

    @Test
    fun publishingAnAlreadyPublishedNoteFromAMenuLeftOpenKeepsItPublished() {
        open(published = false)
        val publish = menuItem(R.id.menu_publish)
        publishElsewhere()

        choose(publish)
        val result = snackbarText()
        waitOutTheTimeout()

        assertTrue(hasPublishedTag())
        assertEquals(application.getString(R.string.publish_successful), result)
    }

    @Test
    fun unpublishingAnAlreadyPrivateNoteFromAMenuLeftOpenKeepsItPrivate() {
        open(published = true)
        val unpublish = menuItem(R.id.menu_publish)
        unpublishElsewhere()

        choose(unpublish)
        val result = snackbarText()
        waitOutTheTimeout()

        assertFalse(hasPublishedTag())
        assertEquals(application.getString(R.string.unpublish_successful), result)
    }

    @Test
    fun aPublishThatIsNeverConfirmedIsTakenBack() {
        open(published = false)

        choose(menuItem(R.id.menu_publish))
        waitUntil("the publish is stored") { hasPublishedTag() }
        val result = waitOutTheTimeout()

        assertFalse(hasPublishedTag())
        assertEquals(application.getString(R.string.publish_error), result)
    }

    @Test
    fun anUnpublishThatIsNeverConfirmedIsTakenBack() {
        open(published = true)

        choose(menuItem(R.id.menu_publish))
        waitUntil("the unpublish is stored") { !hasPublishedTag() }
        val result = waitOutTheTimeout()

        assertTrue(hasPublishedTag())
        assertEquals(application.getString(R.string.unpublish_error), result)
    }

    // The menu offers Publish again until the server gives the note a URL, and the first request still stands.
    @Test
    fun publishingAgainWhileAPublishWaitsForTheServerKeepsIt() {
        open(published = false)
        choose(menuItem(R.id.menu_publish))
        waitUntil("the publish is stored") { hasPublishedTag() }

        choose(menuItem(R.id.menu_publish))
        val result = waitOutTheTimeout()

        assertTrue(hasPublishedTag())
        assertEquals(application.getString(R.string.publish_error), result)
    }

    @Test
    fun aSecondRequestGetsItsOwnTwentySeconds() {
        open(published = true)
        choose(menuItem(R.id.menu_publish))
        waitUntil("the unpublish is stored") { !hasPublishedTag() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))

        choose(menuItem(R.id.menu_publish))
        waitUntil("the publish is stored") { hasPublishedTag() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        settle()

        assertTrue(hasPublishedTag())
    }

    private fun open(published: Boolean) {
        val bucket = application.mBuckets.notes
        val note: Note = bucket.newObject(NOTE_KEY)
        note.content = CONTENT
        note.isPublished = published
        note.setProperty(Note.PUBLISH_URL_PROPERTY, if (published) PUBLISH_URL else "")
        note.save()
        waitUntil("the note is stored") { bucket.count() == 1 }
        settle()
        // Synced, so that a change from another device can be merged into it.
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(NOTE_KEY, GHOST_VERSION, JSONObject(bucket.get(NOTE_KEY).properties.toString())))

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") { findEditor()?.text?.toString() == CONTENT }
        settle()
    }

    private fun publishElsewhere() = applyRemote(
        Note.SYSTEM_TAGS_PROPERTY to JSONArray(listOf(Note.PUBLISHED_TAG)),
        Note.PUBLISH_URL_PROPERTY to PUBLISH_URL,
    )

    private fun unpublishElsewhere() = applyRemote(
        Note.SYSTEM_TAGS_PROPERTY to JSONArray(),
        Note.PUBLISH_URL_PROPERTY to "",
    )

    private fun applyRemote(vararg properties: Pair<String, Any>) {
        val patch = JSONObject()
        properties.forEach { (name, value) -> patch.put(name, JSONObject().put("o", "r").put("v", value)) }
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

    private fun openShareSheet(): ShareBottomSheetDialog {
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single().shareNote()
        idle()
        return controller.get().supportFragmentManager.fragments.filterIsInstance<ShareBottomSheetDialog>().single()
    }

    private fun ShareBottomSheetDialog.view(id: Int): View = requireDialog().findViewById(id)

    private fun menuItem(id: Int): MenuItem {
        controller.get().invalidateOptionsMenu()
        idle()
        return shadowOf(controller.get()).optionsMenu.findItem(id)
    }

    private fun choose(item: MenuItem) {
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, item)
        settle()
    }

    // The editor gives up on a publish or unpublish it heard nothing about for twenty seconds.
    // Returns the message shown when it gave up, which is gone again a few seconds later.
    private fun waitOutTheTimeout(): String? {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        idle()
        val message = snackbarText()
        settle()
        return message
    }

    private fun snackbarText(): String? = controller.get()
        .findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        ?.text
        ?.toString()

    private fun clipboardText(): String? {
        val clipboard = application.getSystemService(ClipboardManager::class.java)
        return clipboard.primaryClip?.getItemAt(0)?.text?.toString()
    }

    private fun stored(): Note = application.mBuckets.notes.get(NOTE_KEY)

    private fun hasPublishedTag(): Boolean = stored().getSystemTags().toString().contains(Note.PUBLISHED_TAG)

    private fun findEditor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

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
        private const val NOTE_KEY = "publish-state-note"
        private const val CONTENT = "Publish state\n\nbody"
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
