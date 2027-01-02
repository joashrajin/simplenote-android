package com.automattic.simplenote

import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.markdown.MAX_TEXT_ZOOM
import com.automattic.simplenote.utils.markdown.MIN_TEXT_ZOOM
import com.automattic.simplenote.utils.markdown.calculateTextZoom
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
            .edit()
            .remove(PrefUtils.PREF_FONT_SIZE)
            .commit()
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
    fun noteMarkdownFragmentDoesNotInflateAnOptionsMenu() {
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

            assertEquals(0, menu.size())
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

        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult =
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

    // The library walks the text recursively, once for each level.
    @Test
    fun textNestedTooDeeplyToConvertIsShownAsItIs() {
        var html = ""
        var failure: Throwable? = null
        val thread = Thread(null, {
            html = NoteMarkdownFragment.getMarkdownFormattedContent("", ">".repeat(5_000) + " a <b> & c")
        }, "small-stack", 256L * 1024)
        thread.setUncaughtExceptionHandler { _, exception -> failure = exception }
        thread.start()
        thread.join()

        assertNull(failure)
        assertTrue(html.contains("&gt;&gt; a &lt;b&gt; &amp; c"))
        assertFalse(html.contains("<b>"))
    }

    @Test
    fun markdownContentInjectsFontSizeOverrideAfterThemeCssAcrossAllThemes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val themes = listOf(
            "light_default.css",
            "dark_default.css",
            "light_black.css",
            "dark_black.css",
            "light_classic.css",
            "dark_classic.css",
            "light_matrix.css",
            "dark_matrix.css",
            "light_mono.css",
            "dark_mono.css",
            "light_publication.css",
            "dark_publication.css",
            "light_sepia.css",
            "dark_sepia.css"
        )
        val validSizes = listOf(12, 14, 16, 18, 22)

        for (theme in themes) {
            val css = requireNotNull(ContextUtils.readCssFile(context, theme)) { "Missing theme asset $theme" }
            assertTrue("$theme should preserve em heading rules", css.contains("font-size: 2em;"))
            assertTrue("$theme should preserve percentage code rules", css.contains("font-size: 85%;"))

            for (size in validSizes) {
                val html = NoteMarkdownFragment.getMarkdownFormattedContent(css, "# Heading\n\nBody", size)
                val overrideStyle = NoteMarkdownFragment.fontSizeStyle(size)
                val cssIndex = html.indexOf(css)
                val overrideIndex = html.indexOf(overrideStyle)
                val headCloseIndex = html.indexOf("</head>")

                assertTrue("Expected theme CSS in $theme", cssIndex >= 0)
                assertTrue("Expected font-size override for ${size}px in $theme", overrideIndex > cssIndex)
                assertTrue("Expected font-size override before </head> in $theme", overrideIndex < headCloseIndex)
            }
        }
    }

    @Test
    fun defaultFontSizeKeepsTheThemeSizesAtBothWidths() {
        val html = NoteMarkdownFragment.getMarkdownFormattedContent("", "body")

        assertTrue(
            html.contains(
                "<style>.note-detail-markdown { font-size: 18px; } " +
                    "@media only screen and (max-width: 480px) { " +
                    ".note-detail-markdown { font-size: 16px; } }</style>"
            )
        )
    }

    @Test
    fun chosenFontSizeKeepsTheThemeRatioOnWideWindows() {
        val html = NoteMarkdownFragment.getMarkdownFormattedContent("", "body", 22)

        assertTrue(
            html.contains(
                "<style>.note-detail-markdown { font-size: 24.75px; } " +
                    "@media only screen and (max-width: 480px) { " +
                    ".note-detail-markdown { font-size: 22px; } }</style>"
            )
        )
    }

    @Test
    fun markdownContentClampsOutOfRangeFontSizes() {
        val css = "<style>.note-detail-markdown { font-size: 18px; }</style>"

        assertTrue(
            NoteMarkdownFragment.getMarkdownFormattedContent(css, "body", 4)
                .contains(NoteMarkdownFragment.fontSizeStyle(12))
        )
        assertTrue(
            NoteMarkdownFragment.getMarkdownFormattedContent(css, "body", -20)
                .contains(NoteMarkdownFragment.fontSizeStyle(12))
        )
        assertTrue(
            NoteMarkdownFragment.getMarkdownFormattedContent(css, "body", 99)
                .contains(NoteMarkdownFragment.fontSizeStyle(22))
        )
    }

    @Test
    fun calculateTextZoomRoundsAndClampsCorruptValues() {
        assertEquals(85, calculateTextZoom(0.85f))
        assertEquals(100, calculateTextZoom(1.0f))
        assertEquals(115, calculateTextZoom(1.15f))
        assertEquals(130, calculateTextZoom(1.3f))
        assertEquals(200, calculateTextZoom(2.0f))
        assertEquals(MIN_TEXT_ZOOM, calculateTextZoom(0f))
        assertEquals(MIN_TEXT_ZOOM, calculateTextZoom(-1.5f))
        assertEquals(MAX_TEXT_ZOOM, calculateTextZoom(10f))
        assertEquals(100, calculateTextZoom(Float.NaN))
        assertEquals(100, calculateTextZoom(Float.POSITIVE_INFINITY))
    }

    @Test
    fun phonePreviewSyncsTextZoomOnCreateResumeAndConfigChange() {
        val activityController = Robolectric.buildActivity(TestNoteMarkdownHostActivity::class.java).create()
        try {
            val activity = activityController.get()
            activity.resources.configuration.fontScale = 1.15f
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

            activityController.start().resume()
            val fragment = NoteMarkdownFragment()
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "markdown_fragment")
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val webView = fragment.requireView().findViewById<WebView>(R.id.markdown)
            assertEquals(115, webView.settings.textZoom)

            activityController.pause()
            activity.resources.configuration.fontScale = 1.3f
            activityController.resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(130, webView.settings.textZoom)

            val newConfig = Configuration(activity.resources.configuration).apply { fontScale = 1.5f }
            fragment.onConfigurationChanged(newConfig)
            assertEquals(150, webView.settings.textZoom)
        } finally {
            activityController.pause().stop().destroy()
        }
    }

    @Test
    fun phonePreviewReRendersOnResumeWhenFontSizePreferenceChanges() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "14").commit()

        val note = Note("note1").apply {
            content = "# Heading\n\nBody text"
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = note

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

            fragment.updateMarkdown(note.content)
            runCurrent()
            shadowOf(Looper.getMainLooper()).idle()

            val webView = fragment.requireView().findViewById<WebView>(R.id.markdown)
            val initialHtml = shadowOf(webView).lastLoadDataWithBaseURL?.data ?: ""
            assertTrue(initialHtml.contains(NoteMarkdownFragment.fontSizeStyle(14)))

            // Simulate opening Settings, changing font size to Extra Large (22), and returning.
            activityController.pause()
            prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "22").commit()
            activityController.resume()
            runCurrent()
            shadowOf(Looper.getMainLooper()).idle()

            val updatedHtml = shadowOf(webView).lastLoadDataWithBaseURL?.data ?: ""
            assertTrue(updatedHtml.contains(NoteMarkdownFragment.fontSizeStyle(22)))
        } finally {
            activityController.pause().stop().destroy()
        }
    }
}
