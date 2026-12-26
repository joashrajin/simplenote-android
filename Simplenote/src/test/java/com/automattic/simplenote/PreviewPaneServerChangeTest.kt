package com.automattic.simplenote

import android.content.Context
import android.content.pm.PackageInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.view.Window
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * On a large screen in landscape the Preview takes the editor's place. A change to the note that arrives meanwhile,
 * such as the server's answer to a publish, must leave the Preview open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewPaneServerChangeTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>

    @Before
    fun openThePreview() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        // Publishing needs a network.
        val connectivity = application.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        storeSyncedNote()

        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the note") {
            ReflectionHelpers.getField<EditText>(pane(), "mContentEditText").text.toString() == CONTENT
        }
        choose(R.id.menu_markdown_preview)
        waitForPreview(CONTENT)
        // The choice is stored with the note. Unless it has synced too, a change from elsewhere is rebased on it.
        waitUntil("the choice is stored") { application.mBuckets.notes.get(KEY).isPreviewEnabled }
        markSynced(version = 1)
    }

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun theServersAnswerToAPublishLeavesThePreviewOpen() {
        choose(R.id.menu_publish)
        waitUntil("the publish is stored") { hasSystemTag(Note.PUBLISHED_TAG) }

        applyRemote(
            sourceVersion = 1,
            Note.SYSTEM_TAGS_PROPERTY to JSONArray(listOf("markdown", "preview", Note.PUBLISHED_TAG)),
            Note.PUBLISH_URL_PROPERTY to "published-note",
        )

        val published = controller.get().getString(R.string.publish_successful)
        waitUntil("the pane reports the publish") { snackbarText() == published }
        assertEquals("after the server's answer", View.VISIBLE, preview().visibility)
        applyRemote(sourceVersion = 2, Note.CONTENT_PROPERTY to "Edited elsewhere")
        waitForPreview("Edited elsewhere")
        assertEquals("after an edit from elsewhere", View.VISIBLE, preview().visibility)
    }

    @Test
    fun markdownTurnedOffElsewhereClosesThePreview() {
        applyRemote(sourceVersion = 1, Note.SYSTEM_TAGS_PROPERTY to JSONArray(listOf("preview")))

        waitUntil("the Preview is closed") { preview().visibility == View.INVISIBLE }
        assertFalse(hasSystemTag(Note.MARKDOWN_TAG))
        assertFalse(ReflectionHelpers.getField<Boolean>(controller.get(), "mIsShowingMarkdown"))
    }

    @Test
    fun anEditFromElsewhereLeavesThePreviewWhereItWasNotWhereThePreferenceSays() {
        val text = (1..400).joinToString("\n") { "Line $it" }
        applyRemote(sourceVersion = 1, Note.CONTENT_PROPERTY to text)
        waitForPreview("Line 400")
        val scroll = pane().requireView().findViewById<NestedScrollView>(R.id.note_editor)
        waitUntil("the text is laid out") { scroll.getChildAt(0).height > scroll.height + 100 }
        scroll.scrollTo(0, 100)
        // As after a clamp that was not saved.
        application.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)
            .edit().putInt(KEY, 3000).commit()

        applyRemote(sourceVersion = 2, Note.CONTENT_PROPERTY to "$text\nEdited elsewhere")
        waitForPreview("Edited elsewhere")
        shadowOf(preview()).webViewClient.onPageFinished(preview(), "about:blank")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(100, scroll.scrollY)
    }

    private fun storeSyncedNote() {
        val bucket = application.mBuckets.notes
        val note: Note = bucket.newObject(KEY)
        note.content = CONTENT
        note.isMarkdownEnabled = true
        note.setProperty(Note.PUBLISH_URL_PROPERTY, "")
        note.save()
        waitUntil("the note is stored") { bucket.count() == 1 }
        markSynced(version = 1)
    }

    // What a sync leaves behind: the stored copy is the server's, so a change from the server merges into it.
    private fun markSynced(version: Int) {
        val bucket = application.mBuckets.notes
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(KEY, version, JSONObject(bucket.get(KEY).properties.toString())))
    }

    private fun hasSystemTag(tag: String): Boolean =
        application.mBuckets.notes.get(KEY).getSystemTags().toString().contains(tag)

    private fun applyRemote(sourceVersion: Int, vararg properties: Pair<String, Any>) {
        val patch = JSONObject()
        properties.forEach { (name, value) -> patch.put(name, JSONObject().put("o", "r").put("v", value)) }
        application.mBuckets.notes.applyRemoteChange(
            RemoteChange(
                "another-device",
                KEY,
                JSONArray(listOf("change-id")),
                "change-version",
                sourceVersion,
                sourceVersion + 1,
                RemoteChange.OPERATION_MODIFY,
                patch,
            )
        )
    }

    private fun choose(itemId: Int) {
        controller.get().invalidateOptionsMenu()
        idle()
        val item = shadowOf(controller.get()).optionsMenu.findItem(itemId)
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, item)
        idle()
    }

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun preview(): WebView = pane().requireView().findViewById(R.id.markdown)

    private fun snackbarText(): String? = controller.get()
        .findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString()

    // The Markdown is parsed off the main thread.
    private fun waitForPreview(expected: String) = waitUntil("the Preview shows $expected") {
        shadowOf(preview()).lastLoadDataWithBaseURL?.data.orEmpty().contains(expected)
    }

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

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val KEY = "preview-pane-note"
        private const val CONTENT = "Pane note"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // The Simperium client loads a version 1 key store, which Robolectric refuses unless told otherwise.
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
