package com.automattic.simplenote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Window
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.menu.MenuBuilder
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWebView
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Pins NoteMarkdownFragment's WebView client (which links leave the preview and where they go, and the scroll position
 * restored once a page finishes), its saved-note callback, the collaborators navigation and its teardown.
 *
 * The collaborators item is selected through the host activity's menu rather than the fragment's options-menu
 * callbacks, so these tests hold once the menu moves to a MenuProvider. Rendering and remote-change cases live in
 * NoteMarkdownFragmentTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteMarkdownFragmentWebViewTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val repository = FakeNotesRepository()
    private var controller: ActivityController<TestNoteMarkdownHostActivity>? = null

    @Before
    fun setUp() {
        hiltRule.inject()
        AppLog.clearForTesting()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun webLinksLeaveThePreviewForTheBrowser() {
        val (activity, fragment) = launch()
        installBrowser(activity)

        val handled = client(fragment).shouldOverrideUrlLoading(webView(fragment), request("https://example.com/page"))

        assertTrue("The preview must never navigate itself", handled)
        val started = shadowOf(activity.application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://example.com/page"), started.data)
    }

    @Test
    fun webLinksWithoutABrowserShowTheBrowserErrorInstead() {
        val (activity, fragment) = launch()

        val handled = client(fragment).shouldOverrideUrlLoading(webView(fragment), request("https://example.com/page"))
        idle()

        assertTrue(handled)
        assertNull(shadowOf(activity.application).nextStartedActivity)
        assertNotNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun noteLinksOpenTheLinkedNoteInsideTheApp() {
        val (activity, fragment) = launch()
        installBrowser(activity)

        mockStatic(SimplenoteLinkify::class.java).use { linkify ->
            val url = SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX + "linked-key"
            val handled = client(fragment).shouldOverrideUrlLoading(webView(fragment), request(url))

            assertTrue(handled)
            linkify.verify { SimplenoteLinkify.openNote(activity, "linked-key") }
        }
        assertNull("Note links must not reach the browser", shadowOf(activity.application).nextStartedActivity)
    }

    @Test
    fun aTappedLinkThatNoAppOpensShowsTheLinkError() {
        val (activity, fragment) = launch()
        installBrowser(activity)
        shadowOf(activity.application).checkActivities(true)

        val handled = client(fragment).shouldOverrideUrlLoading(webView(fragment), request("example-app://page"))
        idle()

        assertTrue(handled)
        assertEquals(activity.getString(R.string.dialog_browser_exception_message), latestDialogMessage())
    }

    @Test
    fun aPageThatNavigatesWithoutATapOpensNothing() {
        val (activity, fragment) = launch()
        installBrowser(activity)
        val noteLink = SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX + "linked-key"

        mockStatic(SimplenoteLinkify::class.java).use { linkify ->
            listOf("https://example.com/page", "mailto:someone@example.com", noteLink).forEach { url ->
                val handled = client(fragment)
                    .shouldOverrideUrlLoading(webView(fragment), request(url, tapped = false))

                assertTrue(url, handled)
            }
            linkify.verifyNoInteractions()
        }
        assertNull(shadowOf(activity.application).nextStartedActivity)
    }

    @Test
    fun linksToScriptsFilesAndAppDataShowTheLinkErrorInstead() {
        val (activity, fragment) = launch()
        installBrowser(activity)
        val urls = listOf(
            "javascript:void(0)",
            "FILE:///sdcard/notes.txt",
            "content://com.example.provider/item",
            "data:text/plain,hello",
            "Intent://scan/#Intent;scheme=example;end",
            "blob:https://example.com/id"
        )

        urls.forEach { url ->
            val dialogs = ShadowDialog.getShownDialogs().size

            client(fragment).shouldOverrideUrlLoading(webView(fragment), request(url))
            idle()

            assertNull(url, shadowOf(activity.application).nextStartedActivity)
            assertEquals(url, dialogs + 1, ShadowDialog.getShownDialogs().size)
        }
    }

    @Test
    fun linksForOtherAppsOpenWithALowercaseScheme() {
        val (activity, fragment) = launch()
        installBrowser(activity)
        val urls = mapOf(
            "HTTPS://example.com/Page" to "https://example.com/Page",
            "http://example.com" to "http://example.com",
            "MailTo:someone@example.com" to "mailto:someone@example.com",
            "tel:5551234" to "tel:5551234",
            "sms:5551234" to "sms:5551234",
            "geo:0,0?q=somewhere" to "geo:0,0?q=somewhere",
            "example-app://page" to "example-app://page"
        )

        urls.forEach { (tapped, opened) ->
            client(fragment).shouldOverrideUrlLoading(webView(fragment), request(tapped))

            assertEquals(Uri.parse(opened), shadowOf(activity.application).nextStartedActivity.data)
        }
    }

    @Test
    fun thePreviewHasNoFileOrContentAccess() {
        val (_, fragment) = launch()

        assertFalse(webView(fragment).settings.allowFileAccess)
        assertFalse(webView(fragment).settings.allowContentAccess)
    }

    // The restore itself (smoothScrollTo the saved offset) can't be observed under Robolectric: its WebView has no
    // height, so the scroll view has no range, and smooth scrolls never advance. What's pinned is the scheduling.
    @Test
    fun finishedPageSchedulesTheScrollRestoreAfterTheMediumAnimationDelay() {
        val (activity, fragment) = launch(Note("note1").apply { content = "# Title" })
        activity.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE).edit()
            .putInt("note1", 120).commit()
        val delay = activity.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idle()

        client(fragment).onPageFinished(webView(fragment), "about:blank")

        assertEquals(Duration.ofMillis(delay), mainLooper.nextScheduledTaskTime.minusMillis(SystemClock.uptimeMillis()))
        mainLooper.idleFor(delay, TimeUnit.MILLISECONDS)
        assertTrue("The restore must not throw once it runs", mainLooper.isIdle)
    }

    // The saved-note callback only swaps in the saved note and refreshes the menu; it does not re-render the preview.
    @Test
    fun savedNoteDoesNotReRenderThePreview() {
        val note = Note("note1").apply { content = "# Original" }
        val (_, fragment) = launch(note)
        fragment.updateMarkdown("# Original")
        val rendered = shadowOf(webView(fragment)).lastLoadDataWithBaseURL

        fragment.onNoteSaved(note.apply { content = "# Saved" })
        idle()

        assertSame(rendered, shadowOf(webView(fragment)).lastLoadDataWithBaseURL)
        assertEquals("note1", fragment.currentNoteKey())
    }

    @Test
    fun collaboratorsItemOpensCollaboratorsForTheOpenNote() {
        val (activity, _) = launch(Note("note1").apply { content = "# Title" })

        selectMenuItem(activity, R.id.menu_collaborators)

        val started = shadowOf(activity.application).nextStartedActivity
        assertEquals(ComponentName(activity, CollaboratorsActivity::class.java), started.component)
        assertEquals("note1", started.getStringExtra(CollaboratorsActivity.NOTE_ID_ARG))
    }

    @Test
    fun collaboratorsItemDoesNothingBeforeTheNoteLoads() {
        val (activity, _) = launch()

        selectMenuItem(activity, R.id.menu_collaborators)

        assertNull(shadowOf(activity.application).nextStartedActivity)
    }

    @Test
    fun destroyLogsTheListenerRemovalAndTheScreenTeardown() {
        launch(Note("note1").apply { content = "# Title" })
        val removedBefore = logCount(REMOVED_LISTENER)
        val destroyedBefore = logCount(DESTROYED)

        controller!!.pause().stop().destroy()

        assertEquals(removedBefore + 1, logCount(REMOVED_LISTENER))
        assertEquals(destroyedBefore + 1, logCount(DESTROYED))
    }

    @Test
    fun destroyBeforeTheViewExistsIsSafe() {
        val activity = startHost()
        val fragment = NoteMarkdownFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .setMaxLifecycle(fragment, Lifecycle.State.CREATED)
            .commitNow()
        assertNull(fragment.view)
        val destroyedBefore = logCount(DESTROYED)

        activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()

        assertEquals(destroyedBefore + 1, logCount(DESTROYED))
    }

    private fun startHost(): TestNoteMarkdownHostActivity {
        val activityController = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup()
        controller = activityController
        val activity = activityController.get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(fm: FragmentManager, f: Fragment, context: Context) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                        f.markdownDispatcher = coroutinesTestRule.testDispatcher
                    }
                }
            },
            false
        )
        return activity
    }

    private fun launch(note: Note? = null): Pair<TestNoteMarkdownHostActivity, NoteMarkdownFragment> {
        val activity = startHost()
        val fragment = NoteMarkdownFragment()
        if (note != null) {
            repository.notes[note.simperiumKey] = note
            fragment.arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, note.simperiumKey) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        idle()
        return activity to fragment
    }

    private fun webView(fragment: NoteMarkdownFragment): WebView =
        fragment.requireView().findViewById(R.id.markdown)

    private fun client(fragment: NoteMarkdownFragment) = shadowOf(webView(fragment)).webViewClient

    private fun latestDialogMessage() =
        ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString()

    private fun request(url: String, tapped: Boolean = true): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = tapped
        override fun getMethod() = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    // BrowserUtils treats a browser as installed when something resolves a VIEW intent for the Simplenote site.
    private fun installBrowser(activity: AppCompatActivity) {
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url))),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.browser"
                    name = "com.example.browser.Browser"
                }
            },
        )
    }

    private fun selectMenuItem(activity: AppCompatActivity, itemId: Int) {
        val menu = MenuBuilder(activity)
        activity.onCreatePanelMenu(Window.FEATURE_OPTIONS_PANEL, menu)
        activity.onPreparePanel(Window.FEATURE_OPTIONS_PANEL, null, menu)
        activity.onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menu.findItem(itemId)!!)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun logCount(line: String): Int = AppLog.get().split(line).size - 1

    private companion object {
        const val REMOVED_LISTENER = "Removed note bucket listener (NoteMarkdownFragment)"
        const val DESTROYED = "Destroyed (NoteMarkdownFragment)"
    }

    class TestNoteMarkdownHostActivity :
        AppCompatActivity(),
        GeneratedComponentManagerHolder {

        private val componentManager by lazy { ActivityComponentManager(this) }

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()

        override suspend fun getNote(key: String): Note? = notes[key]

        override suspend fun setPinned(keys: List<String>, pinned: Boolean) = emptyList<Note>()

        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null

        override suspend fun setPublished(key: String, published: Boolean): Note? = null

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = emptyList<Note>()

        override suspend fun permanentlyDelete(key: String) {}

        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure

        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()

        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult =
            NoteQueryResult.InvalidQuery

        override fun noteChanges(): Flow<NoteChange> = changes

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")

        override suspend fun createNote(content: String, key: String?): Note = error("unused")

        override suspend fun saveNote(note: Note) = error("unused")

        override suspend fun emptyTrash() = error("unused")

        override suspend fun trashedNoteCount(): Int = error("unused")

        override suspend fun hasUnsyncedNotes(): Boolean = error("unused")

        override suspend fun allNotesForExport(): List<Note> = error("unused")

        override fun noteForImport(content: String): Note = error("unused")

        override fun noteForImport(exportedJson: JSONObject): Note = error("unused")

        override fun saveImportedNote(note: Note) = error("unused")
    }
}
