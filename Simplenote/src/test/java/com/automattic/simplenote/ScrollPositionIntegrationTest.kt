package com.automattic.simplenote

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.ScrollPositionStoreTest.CountingSharedPreferences
import com.automattic.simplenote.repositories.SharedPreferencesScrollPositionStore
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.BrowserUtils
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScrollPositionIntegrationTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private lateinit var countingPrefs: CountingSharedPreferences
    private lateinit var store: SharedPreferencesScrollPositionStore
    private val notesRepository = FakeNotesRepository()
    private var controller: ActivityController<HiltTestActivity>? = null
    private var containerId: Int = 0

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        countingPrefs = CountingSharedPreferences()
        store = SharedPreferencesScrollPositionStore(preferencesProvider = { countingPrefs })
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { if (!it.get().isDestroyed) it.pause().stop().destroy() } }
        controller = null
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun markdownFragmentScrolling100FramesWritesZeroTimesDuringScrollAndOnceAfterIdle() {
        val note = Note("md-note").apply { content = "# Title\n\nBody" }
        val (_, fragment) = launchMarkdown(note)
        val scrollView = fragment.requireView() as NestedScrollView
        layoutScrollable(scrollView)

        for (frame in 1..100) {
            scrollView.scrollTo(0, frame * 10)
        }

        assertEquals(1000, scrollView.scrollY)
        assertEquals(0, countingPrefs.editCount)
        assertEquals(0, countingPrefs.applyCount)
        assertEquals(1000, store.get("md-note"))

        shadowOf(Looper.getMainLooper()).idleFor(
            SharedPreferencesScrollPositionStore.IDLE_FLUSH_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )

        assertEquals(1, countingPrefs.editCount)
        assertEquals(1, countingPrefs.applyCount)
        assertEquals(1000, countingPrefs.getInt("md-note", 0))
    }

    @Test
    fun markdownFragmentRestoreViaSmoothScrollWritesZeroEntriesToSharedPreferences() {
        countingPrefs = CountingSharedPreferences(mutableMapOf("md-restore" to 420))
        store = SharedPreferencesScrollPositionStore(preferencesProvider = { countingPrefs })

        val note = Note("md-restore").apply { content = "# Title\n\nLong body" }
        val (activity, fragment) = launchMarkdown(note)
        val scrollView = fragment.requireView() as NestedScrollView
        layoutScrollable(scrollView)

        val webView = scrollView.findViewById<WebView>(R.id.markdown)
        val delay = activity.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()

        shadowOf(webView).webViewClient.onPageFinished(webView, "about:blank")
        shadowOf(Looper.getMainLooper()).idleFor(delay, TimeUnit.MILLISECONDS)

        // Simulate multi-frame smoothScrollTo animation callbacks advancing toward target 420.
        scrollView.scrollTo(0, 120)
        scrollView.scrollTo(0, 260)
        scrollView.scrollTo(0, 420)

        shadowOf(Looper.getMainLooper()).idleFor(
            SharedPreferencesScrollPositionStore.IDLE_FLUSH_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )

        assertEquals(0, countingPrefs.editCount)
        assertEquals(0, countingPrefs.applyCount)
        assertEquals(420, countingPrefs.getInt("md-restore", 0))
    }

    @Test
    fun editorFragmentRestoreWritesZeroAnd100ScrollCallbacksBatchToOneWrite() {
        countingPrefs = CountingSharedPreferences(mutableMapOf("ed-note" to 300))
        store = SharedPreferencesScrollPositionStore(preferencesProvider = { countingPrefs })

        val note = testNote("ed-note", "Line\n".repeat(200))
        val (_, fragment) = launchEditor(note)
        val scrollView = fragment.requireView() as NestedScrollView
        layoutScrollable(scrollView)

        // Trigger setScroll() after layout so scrollViewportTo can restore to 300.
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "setScroll")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(300, scrollView.scrollY)
        assertEquals(0, countingPrefs.editCount)

        // Simulate 100 user scroll frames.
        for (frame in 1..100) {
            scrollView.scrollTo(0, 300 + frame * 5)
        }
        assertEquals(0, countingPrefs.editCount)
        assertEquals(0, countingPrefs.applyCount)
        assertEquals(800, store.get("ed-note"))

        // Pausing flushes once immediately and cancels the 500 ms idle timer.
        controller!!.pause()
        assertEquals(1, countingPrefs.editCount)
        assertEquals(1, countingPrefs.applyCount)
        assertEquals(800, countingPrefs.getInt("ed-note", 0))

        shadowOf(Looper.getMainLooper()).idleFor(
            SharedPreferencesScrollPositionStore.IDLE_FLUSH_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )
        assertEquals(1, countingPrefs.editCount)
    }

    @Test
    fun twoPaneSwitchFlushesPreviousNoteBeforeRemoveScrollListenerAndRestoresNextWithoutWriting() {
        countingPrefs = CountingSharedPreferences(mutableMapOf("note-b" to 550))
        store = SharedPreferencesScrollPositionStore(preferencesProvider = { countingPrefs })

        val noteA = testNote("note-a", "Note A\n".repeat(200))
        val noteB = testNote("note-b", "Note B\n".repeat(200))
        notesRepository.notes["note-b"] = noteB

        val (_, fragment) = launchEditor(noteA)
        val scrollView = fragment.requireView() as NestedScrollView
        layoutScrollable(scrollView)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "setScroll")
        shadowOf(Looper.getMainLooper()).idle()

        scrollView.scrollTo(0, 275)
        assertEquals(0, countingPrefs.editCount)

        // Two-pane switch: removeScrollListener() flushes note-a before switching to note-b.
        fragment.removeScrollListener()
        assertEquals(1, countingPrefs.editCount)
        assertEquals(275, countingPrefs.getInt("note-a", 0))

        // Switch to note-b and restore its saved scroll offset without writing.
        fragment.setNote("note-b", null)
        shadowOf(Looper.getMainLooper()).idle()
        layoutScrollable(scrollView)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "setScroll")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(550, scrollView.scrollY)
        assertEquals(1, countingPrefs.editCount)
        assertEquals(550, countingPrefs.getInt("note-b", 0))
    }

    @Test
    fun switchingEditAndPreviewTabsPreservesActiveTabOffsetWithoutInactiveOverwrite() {
        val note = testNote("md-shared", "# Heading\n\n" + "Paragraph\n".repeat(120)).apply {
            isMarkdownEnabled = true
        }
        notesRepository.notes[note.simperiumKey] = note

        val activity = startHost()
        val editorFragment = NoteEditorFragment().apply {
            arguments = Bundle().apply { putString(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey) }
        }
        val markdownFragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, note.simperiumKey) }
        }

        activity.supportFragmentManager.beginTransaction()
            .add(containerId, markdownFragment, "preview")
            .commitNow()
        ReflectionHelpers.setField(editorFragment, "mNoteMarkdownFragment", markdownFragment)
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, editorFragment, "edit")
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val editorScroll = editorFragment.requireView() as NestedScrollView
        val markdownScroll = markdownFragment.requireView() as NestedScrollView
        layoutScrollable(editorScroll)
        layoutScrollable(markdownScroll)
        ReflectionHelpers.callInstanceMethod<Unit>(editorFragment, "setScroll")
        shadowOf(Looper.getMainLooper()).idle()

        // User scrolls Edit tab to 350, then switches to Preview tab and scrolls to 900.
        editorScroll.scrollTo(0, 350)
        editorFragment.onPause()
        assertEquals(350, countingPrefs.getInt("md-shared", 0))

        markdownScroll.scrollTo(0, 900)
        assertEquals(900, store.get("md-shared"))

        // App backgrounds: both fragments pause; inactive Edit tab must NOT overwrite Preview's 900.
        editorFragment.onPause()
        markdownFragment.onPause()

        assertEquals(900, store.get("md-shared"))
        assertEquals(900, countingPrefs.getInt("md-shared", 0))
    }

    private fun startHost(): HiltTestActivity {
        val activityController = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        controller = activityController
        val activity = activityController.get()
        val toolbar = Toolbar(activity)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        containerId = container.id
        activity.setContentView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar)
                addView(container)
            }
        )
        activity.setSupportActionBar(toolbar)
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(fm: FragmentManager, f: Fragment, context: Context) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = notesRepository
                        f.scrollPositionStore = store
                    } else if (f is NoteEditorFragment) {
                        f.notesRepository = notesRepository
                        f.scrollPositionStore = store
                    }
                }
            },
            false,
        )
        return activity
    }

    private fun launchMarkdown(note: Note): Pair<HiltTestActivity, NoteMarkdownFragment> {
        val activity = startHost()
        notesRepository.notes[note.simperiumKey] = note
        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, note.simperiumKey) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, fragment, "markdown")
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to fragment
    }

    private fun launchEditor(note: Note): Pair<HiltTestActivity, NoteEditorFragment> {
        val activity = startHost()
        notesRepository.notes[note.simperiumKey] = note
        val fragment = NoteEditorFragment().apply {
            arguments = Bundle().apply { putString(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, fragment, "editor")
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to fragment
    }

    private fun testNote(key: String, content: String): Note = Note(key).apply {
        this.content = content
        this.tags = emptyList()
    }

    private fun layoutScrollable(scrollView: NestedScrollView) {
        if (scrollView.childCount > 0) {
            val child = scrollView.getChildAt(0)
            child.minimumHeight = 4000
            child.layoutParams = child.layoutParams.apply { height = 4000 }
        }
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        scrollView.measure(widthSpec, heightSpec)
        scrollView.layout(0, 0, 1080, 800)
        if (scrollView.childCount > 0) {
            val child = scrollView.getChildAt(0)
            child.layout(0, 0, 1080, 4000)
            child.bottom = 4000
        }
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

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
