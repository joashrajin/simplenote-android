package com.automattic.simplenote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.BrowserUtils
import com.simperium.client.Bucket
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWebView

@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteMarkdownFragmentTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val repository = FakeNotesRepository()

    @Before
    fun setUp() {
        hiltRule.inject()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun markdownContentDoesNotInjectRemoteStylesheets() {
        val css = "<style>body { color: #123456; }</style>"
        val html = NoteMarkdownFragment.getMarkdownFormattedContent(css, "# Local heading")
        val remoteStylesheet = Regex("""<link\b[^>]*href=["']https?://""", RegexOption.IGNORE_CASE)

        assertFalse(
            "Generated preview HTML must not reference Google Fonts",
            html.contains("fonts.googleapis.com", ignoreCase = true)
        )
        assertFalse(
            "Generated preview HTML must not inject remote stylesheet links",
            remoteStylesheet.containsMatchIn(html)
        )
        assertTrue(html.contains("<meta name=\"viewport\""))
        assertTrue(html.contains(css))
        assertTrue(html.contains("<h1>Local heading</h1>"))
    }

    @Test
    fun thePageLimitsWhatItLoadsBeforeAnyOfItsContent() {
        val html = NoteMarkdownFragment.getMarkdownFormattedContent("<style></style>", "text")
        val policy = "default-src 'none'; img-src http: https: data:; style-src 'unsafe-inline'; " +
            "form-action 'none'; base-uri 'none'"

        assertTrue(html.startsWith("<html><head><meta http-equiv=\"Content-Security-Policy\" content=\"$policy\">"))
    }

    @Test
    fun `crlf and lf notes render identically`() {
        val lf = "```\ncode\n```\n\ntext after"
        val crlf = lf.replace("\n", "\r\n")
        assertEquals(
            NoteMarkdownFragment.getMarkdownFormattedContent("", lf),
            NoteMarkdownFragment.getMarkdownFormattedContent("", crlf)
        )
    }

    @Test
    fun initialLoadRendersMarkdown() = runTest {
        val note = Note("note1").apply { content = "# Title\n\nBody text" }
        repository.notes["note1"] = note

        val streams = NoteEditorStreams(repository, backgroundScope)
        var loadedNote: Note? = null

        streams.loadNote("note1") { noteResult ->
            loadedNote = noteResult
        }
        runCurrent()

        assertEquals("note1", loadedNote?.simperiumKey)
        assertEquals("# Title\n\nBody text", loadedNote?.content)
        val html = NoteMarkdownFragment.getMarkdownFormattedContent("", loadedNote!!.content)
        assertTrue(html.contains("<h1>Title</h1>"))
    }

    @Test
    fun remoteChangeToOpenNoteRendersUpdatedMarkdown() = runTest {
        val initialNote = Note("note1").apply { content = "Old Content" }
        val updatedNote = Note("note1").apply { content = "Updated Content" }
        repository.notes["note1"] = initialNote

        val streams = NoteEditorStreams(repository, backgroundScope)
        var currentOpenNote: Note? = initialNote
        val renderedContent = mutableListOf<String>()

        val listener = object : NoteEditorStreams.ChangeListener {
            override fun currentNoteKey(): String? = currentOpenNote?.simperiumKey

            override fun onNoteModifiedRemotely(refreshed: Note) {
                currentOpenNote = refreshed
                renderedContent.add(refreshed.content)
            }

            override fun onNoteSaved(note: Note) {}
        }

        streams.startChangeCollection(listener)
        runCurrent()

        repository.notes["note1"] = updatedNote
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note1"))
        runCurrent()

        assertEquals(listOf("Updated Content"), renderedContent)
        assertEquals("Updated Content", currentOpenNote?.content)
    }

    @Test
    fun changeToDifferentNoteDoesNotReRenderOpenNote() = runTest {
        val openNote = Note("note1").apply { content = "Open Note Content" }
        val otherNote = Note("note2").apply { content = "Other Note Content" }
        repository.notes["note1"] = openNote
        repository.notes["note2"] = otherNote

        val streams = NoteEditorStreams(repository, backgroundScope)
        var currentOpenNote: Note? = openNote
        val renderedContent = mutableListOf<String>()

        val listener = object : NoteEditorStreams.ChangeListener {
            override fun currentNoteKey(): String? = currentOpenNote?.simperiumKey

            override fun onNoteModifiedRemotely(refreshed: Note) {
                currentOpenNote = refreshed
                renderedContent.add(refreshed.content)
            }

            override fun onNoteSaved(note: Note) {}
        }

        streams.startChangeCollection(listener)
        runCurrent()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note2"))
        runCurrent()

        assertTrue(renderedContent.isEmpty())
    }

    @Test
    fun remoteUpdateAfterDestroyViewDoesNotCrashAndRecreatedViewReceivesUpdates() = runTest {
        val initialNote = Note("note1").apply {
            content = "Initial content"
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = initialNote

        val activityController = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup()
        val activity = activityController.get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: android.content.Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                        f.markdownDispatcher = coroutinesTestRule.testDispatcher
                    }
                }
            },
            false
        )

        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note1") }
        }

        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        // Initial remote update to render initial content in WebView
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note1"))
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        // Capture the old WebView before detaching
        val oldWebView = fragment.requireView().findViewById<WebView>(R.id.markdown)
        val oldShadowWebView = shadowOf(oldWebView)
        assertTrue(
            "Old WebView should initially contain loaded content",
            (oldShadowWebView.lastLoadDataWithBaseURL?.data ?: "").contains("Initial content")
        )

        // Destroy view (simulating view destruction while fragment remains)
        activity.supportFragmentManager.beginTransaction()
            .detach(fragment)
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        // Remote update while view is destroyed - should not update old WebView or crash
        val updatedNote = Note("note1").apply {
            content = "Updated content while detached"
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = updatedNote
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note1"))
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "Old WebView must not receive updates after view destruction",
            (oldShadowWebView.lastLoadDataWithBaseURL?.data ?: "").contains("Updated content while detached")
        )

        // Recreate view
        activity.supportFragmentManager.beginTransaction()
            .attach(fragment)
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        val newWebView = fragment.requireView().findViewById<WebView>(R.id.markdown)
        val newShadowWebView = shadowOf(newWebView)

        // Remote update after view recreation - should update new WebView
        val finalNote = Note("note1").apply {
            content = "Final content after attach"
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = finalNote
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note1"))
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "New WebView must receive rendered content after re-attaching",
            (newShadowWebView.lastLoadDataWithBaseURL?.data ?: "").contains("Final content after attach")
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onCreateOptionsMenuDimsEveryMenuItemWithAnIcon() {
        val activityController = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup()
        try {
            val activity = activityController.get()
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
                object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentAttached(
                        fm: androidx.fragment.app.FragmentManager,
                        f: androidx.fragment.app.Fragment,
                        context: android.content.Context
                    ) {
                        if (f is NoteMarkdownFragment) {
                            f.notesRepository = repository
                        }
                    }
                },
                false
            )

            val fragment = NoteMarkdownFragment()
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "markdown_fragment")
                .commitNow()

            val menu = androidx.appcompat.view.menu.MenuBuilder(activity)
            activity.onCreatePanelMenu(android.view.Window.FEATURE_OPTIONS_PANEL, menu)

            val expectedAlpha = (0.3 * 255).toInt()
            assertEquals(expectedAlpha, menu.findItem(R.id.menu_checklist).icon?.alpha)
            assertEquals(expectedAlpha, menu.findItem(R.id.menu_info).icon?.alpha)
        } finally {
            // Tear the activity down: a RESUMED activity left behind leaks its window into the
            // shared Robolectric sandbox and races the screenshot tests' ActivityScenario idling.
            activityController.pause().stop().destroy()
        }
    }

    @Test
    fun missingWebViewShowsErrorStateWithWorkingRecoveryButton() = runTest {
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()

        val note = Note("note1").apply { content = "# Title" }
        repository.notes["note1"] = note

        val activity = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup().get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: android.content.Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )

        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note1") }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        val view = fragment.requireView()
        assertEquals(
            "Error layout must be visible when the WebView is unavailable",
            View.VISIBLE,
            view.findViewById<View>(R.id.error).visibility
        )
        assertNull(
            "Markdown WebView must not be inflated in the error state",
            view.findViewById<WebView>(R.id.markdown)
        )

        view.findViewById<View>(R.id.button).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(
            "Robolectric has no browser, so the recovery button must not start an activity",
            shadowOf(activity).nextStartedActivity
        )
        assertNotNull("Recovery button must open the browser error dialog", ShadowDialog.getLatestDialog())
    }

    @Test
    fun copyLinkMenuIsEnabledForPublishedNoteAndCopiesPublishedUrl() = runTest {
        val publishedNote = Note("note-pub").apply {
            content = "# Published note"
            setProperty(Note.PUBLISH_URL_PROPERTY, "xyz789")
            isPublished = true
            isMarkdownEnabled = true
        }
        repository.notes["note-pub"] = publishedNote

        val activity = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup().get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )

        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note-pub") }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        val menuProvider = org.robolectric.util.ReflectionHelpers.getField<MenuProvider>(fragment, "menuProvider")
        val menu = PopupMenu(activity, fragment.requireView()).menu
        menuProvider.onCreateMenu(menu, activity.menuInflater)
        menuProvider.onPrepareMenu(menu)

        val copyItem = menu.findItem(R.id.menu_copy)
        assertTrue("Copy Link must be enabled for published notes", copyItem.isEnabled)

        assertTrue(menuProvider.onMenuItemSelected(copyItem))
        shadowOf(Looper.getMainLooper()).idle()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(publishedNote.publishedUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun copyLinkMenuIsDisabledForUnpublishedNote() = runTest {
        val unpublishedNote = Note("note-unpub").apply {
            content = "# Draft note"
            isMarkdownEnabled = true
        }
        repository.notes["note-unpub"] = unpublishedNote

        val activity = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup().get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )

        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note-unpub") }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        val menuProvider = org.robolectric.util.ReflectionHelpers.getField<MenuProvider>(fragment, "menuProvider")
        val menu = PopupMenu(activity, fragment.requireView()).menu
        menuProvider.onCreateMenu(menu, activity.menuInflater)
        menuProvider.onPrepareMenu(menu)

        val copyItem = menu.findItem(R.id.menu_copy)
        assertFalse("Copy Link must be disabled for unpublished notes", copyItem.isEnabled)
    }

    @Test
    fun copyLinkFollowsAnUnpublishMadeBeforeThePreviewResumed() = runTest {
        repository.notes["note-pub"] = publishedNote()
        val (activity, fragment) = addPreview("note-pub")
        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.STARTED)
            .commitNow()
        repository.notes["note-pub"] = Note("note-pub").apply { content = "# Published note" }

        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.RESUMED)
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(copyLinkItem(activity, fragment).second.isEnabled)
    }

    @Test
    fun copyLinkFromAMenuLeftOpenOverAnUnpublishedNoteKeepsTheClipboard() = runTest {
        repository.notes["note-pub"] = publishedNote()
        val (activity, fragment) = addPreview("note-pub")
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("mine", "keep me"))
        val (menuProvider, copy) = copyLinkItem(activity, fragment)

        fragment.onNoteModifiedRemotely(Note("note-pub").apply { content = "# Published note" })
        menuProvider.onMenuItemSelected(copy)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    private fun publishedNote() = Note("note-pub").apply {
        content = "# Published note"
        setProperty(Note.PUBLISH_URL_PROPERTY, "xyz789")
        isPublished = true
        isMarkdownEnabled = true
    }

    private fun TestScope.addPreview(key: String): Pair<AppCompatActivity, NoteMarkdownFragment> {
        val activity = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).setup().get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )
        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, key) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to fragment
    }

    private fun copyLinkItem(
        activity: AppCompatActivity,
        fragment: NoteMarkdownFragment
    ): Pair<MenuProvider, MenuItem> {
        val menuProvider = org.robolectric.util.ReflectionHelpers.getField<MenuProvider>(fragment, "menuProvider")
        val menu = PopupMenu(activity, fragment.requireView()).menu
        menuProvider.onCreateMenu(menu, activity.menuInflater)
        menuProvider.onPrepareMenu(menu)
        return menuProvider to menu.findItem(R.id.menu_copy)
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
