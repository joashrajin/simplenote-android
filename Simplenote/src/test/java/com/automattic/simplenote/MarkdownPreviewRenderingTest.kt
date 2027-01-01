package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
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
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.SimplenoteEditText
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MarkdownPreviewRenderingTest {

    private val controllers = mutableListOf<ActivityController<*>>()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
            .edit()
            .remove(PrefUtils.PREF_FONT_SIZE)
            .commit()
        controllers.forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        controllers.clear()
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        AppLog.clearForTesting()
    }

    @Test
    fun phoneHiddenPreviewSkipsPreviewTextParsingAndWebViewLoadAcrossAutosaves() {
        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val (activity, editorFragment, markdownFragment) = launchPhoneEditor(
            isPreviewEnabled = false,
            markdownDispatcher = testDispatcher
        )

        val countingEditText = installCountingEditText(editorFragment, "# Initial")
        val countingWebView = installCountingWebView(markdownFragment)

        // Simulate 5 autosaves while editing on the Edit tab (preview is hidden).
        repeat(5) { index ->
            countingEditText.setText("# Draft $index")
            invokeUpdateMarkdownView(editorFragment)
            idleMain()
        }

        assertEquals(0, countingEditText.previewReadCount.get())
        assertEquals(0, dispatchCount.get())
        assertEquals(0, countingWebView.loadCount.get())

        // Switch to Preview tab -> renders latest content once.
        val viewPager = activity.findViewById<NoteEditorViewPager>(R.id.pager)
        viewPager.currentItem = 1
        idleMain()

        assertEquals(1, countingEditText.previewReadCount.get())
        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue(
            "Preview WebView must contain the latest edited Markdown",
            (countingWebView.lastLoadedHtml ?: "").contains("<h1>Draft 4</h1>")
        )
    }

    @Test
    fun phoneTabSwitchingWithoutEditsSkipsRedundantParsingAndWebViewReloads() {
        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val (activity, editorFragment, markdownFragment) = launchPhoneEditor(
            isPreviewEnabled = false,
            markdownDispatcher = testDispatcher
        )

        installCountingEditText(editorFragment, "# Unchanged Heading")
        val countingWebView = installCountingWebView(markdownFragment)
        val viewPager = activity.findViewById<NoteEditorViewPager>(R.id.pager)

        // Switch Edit -> Preview -> Edit -> Preview -> Edit -> Preview without editing.
        viewPager.currentItem = 1
        idleMain()
        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())

        viewPager.currentItem = 0
        idleMain()
        viewPager.currentItem = 1
        idleMain()
        viewPager.currentItem = 0
        idleMain()
        viewPager.currentItem = 1
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
    }

    @Test
    fun phoneOpeningDirectlyInPreviewModeRendersLatestMarkdown() {
        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val (activity, editorFragment, markdownFragment) = launchPhoneEditor(
            isPreviewEnabled = true,
            markdownDispatcher = testDispatcher
        )

        installCountingEditText(editorFragment, "# Opened in Preview")
        val countingWebView = installCountingWebView(markdownFragment)

        assertTrue(activity.isPreviewTabSelected())
        invokeUpdateMarkdownView(editorFragment)
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue((countingWebView.lastLoadedHtml ?: "").contains("<h1>Opened in Preview</h1>"))
    }

    @Test
    fun tabletHiddenPreviewSkipsRenderingAndShowMarkdownRendersOnDemandWithDeduplication() {
        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val controller = Robolectric.buildActivity(NotesActivity::class.java).create().start().resume()
        controllers.add(controller)
        val activity = controller.get()

        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.findViewById<ViewGroup>(android.R.id.content).addView(container)

        val editorFragment = NoteEditorFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, editorFragment)
            .commitNow()
        idleMain()
        editorFragment.markdownDispatcher = testDispatcher

        val countingEditText = installCountingEditText(editorFragment, "# Tablet Note")
        val countingWebView = CountingWebView(activity).apply { visibility = View.INVISIBLE }
        ReflectionHelpers.setField(editorFragment, "mMarkdown", countingWebView)
        ReflectionHelpers.setField(editorFragment, "mCss", "<style></style>")
        ReflectionHelpers.setField(editorFragment, "mIsMarkdownEnabled", true)
        ReflectionHelpers.setField(editorFragment, "mIsLoadingNote", false)

        // setMarkdownEnabled and repeated autosave updateMarkdownView while INVISIBLE must do zero work.
        ReflectionHelpers.callInstanceMethod<Any?>(
            editorFragment,
            "setMarkdownEnabled",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        repeat(5) { index ->
            countingEditText.setText("# Tablet Draft $index")
            invokeUpdateMarkdownView(editorFragment)
            idleMain()
        }

        assertEquals(0, countingEditText.previewReadCount.get())
        assertEquals(0, dispatchCount.get())
        assertEquals(0, countingWebView.loadCount.get())

        // Toggling preview ON renders on demand.
        editorFragment.showMarkdown()
        idleMain()

        assertEquals(View.VISIBLE, countingWebView.visibility)
        assertEquals(1, countingEditText.previewReadCount.get())
        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue((countingWebView.lastLoadedHtml ?: "").contains("<h1>Tablet Draft 4</h1>"))

        // Calling updateMarkdownView or hide/show with identical text skips redundant parsing/loading.
        invokeUpdateMarkdownView(editorFragment)
        editorFragment.hideMarkdown()
        editorFragment.showMarkdown()
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())

        // clearMarkdown invalidates the cache so the next showMarkdown re-renders.
        editorFragment.clearMarkdown()
        val loadsAfterClear = countingWebView.loadCount.get()
        editorFragment.showMarkdown()
        idleMain()

        assertEquals(2, dispatchCount.get())
        assertEquals(loadsAfterClear + 1, countingWebView.loadCount.get())
    }

    @Test
    fun tabletPreviewSyncsTextZoomAndUpdatesOnResumeAfterFontSizeChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "14").commit()

        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val controller = Robolectric.buildActivity(NotesActivity::class.java).create().start().resume()
        controllers.add(controller)
        val activity = controller.get()

        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.findViewById<ViewGroup>(android.R.id.content).addView(container)

        val editorFragment = NoteEditorFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, editorFragment)
            .commitNow()
        idleMain()
        editorFragment.markdownDispatcher = testDispatcher

        installCountingEditText(editorFragment, "# Tablet Font Size")
        val countingWebView = CountingWebView(activity).apply { visibility = View.INVISIBLE }
        ReflectionHelpers.setField(editorFragment, "mMarkdown", countingWebView)
        ReflectionHelpers.setField(editorFragment, "mCss", "<style></style>")
        ReflectionHelpers.setField(editorFragment, "mIsMarkdownEnabled", true)
        ReflectionHelpers.setField(editorFragment, "mIsLoadingNote", false)

        editorFragment.showMarkdown()
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue(
            (countingWebView.lastLoadedHtml ?: "")
                .contains("<style>.note-detail-markdown { font-size: 14px; }</style>")
        )

        // Resuming without changing PREF_FONT_SIZE updates textZoom and skips redundant re-render.
        controller.pause()
        activity.resources.configuration.fontScale = 1.25f
        controller.resume()
        idleMain()

        assertEquals(125, countingWebView.settings.textZoom)
        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())

        // Changing PREF_FONT_SIZE in Settings and resuming re-renders the open tablet preview.
        controller.pause()
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "22").commit()
        controller.resume()
        idleMain()

        assertEquals(2, dispatchCount.get())
        assertEquals(2, countingWebView.loadCount.get())
        assertTrue(
            (countingWebView.lastLoadedHtml ?: "")
                .contains("<style>.note-detail-markdown { font-size: 22px; }</style>")
        )

        // Configuration change updates textZoom immediately.
        val newConfig = Configuration(activity.resources.configuration).apply { fontScale = 1.5f }
        editorFragment.onConfigurationChanged(newConfig)
        assertEquals(150, countingWebView.settings.textZoom)
    }

    @Test
    fun phoneOpenPreviewTabUpdatesOnResumeAfterFontSizeChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "16").commit()

        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val (activity, editorFragment, markdownFragment) = launchPhoneEditor(
            isPreviewEnabled = true,
            markdownDispatcher = testDispatcher
        )

        installCountingEditText(editorFragment, "# Phone Resume Font")
        val countingWebView = installCountingWebView(markdownFragment)

        invokeUpdateMarkdownView(editorFragment)
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue(
            (countingWebView.lastLoadedHtml ?: "")
                .contains("<style>.note-detail-markdown { font-size: 16px; }</style>")
        )

        // Returning from Settings with unchanged font size does not redundantly reload.
        val controller = controllers.last()
        controller.pause()
        controller.resume()
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())

        // Changing font size in Settings and resuming re-renders the open Preview tab.
        controller.pause()
        prefs.edit().putString(PrefUtils.PREF_FONT_SIZE, "22").commit()
        controller.resume()
        idleMain()

        assertEquals(2, dispatchCount.get())
        assertEquals(2, countingWebView.loadCount.get())
        assertTrue(
            (countingWebView.lastLoadedHtml ?: "")
                .contains("<style>.note-detail-markdown { font-size: 22px; }</style>")
        )
    }

    @Test
    fun rapidUpdatesCancelEarlierJobsAndOnlyFinalHtmlReachesWebView() {
        val standardDispatcher = StandardTestDispatcher()
        val (_, fragment) = launchStandaloneMarkdownFragment(standardDispatcher)
        val countingWebView = installCountingWebView(fragment)

        fragment.updateMarkdown("# First")
        fragment.updateMarkdown("# Second")
        fragment.updateMarkdown("# Final")

        assertEquals(0, countingWebView.loadCount.get())

        standardDispatcher.scheduler.advanceUntilIdle()
        idleMain()

        assertEquals(1, countingWebView.loadCount.get())
        assertTrue((countingWebView.lastLoadedHtml ?: "").contains("<h1>Final</h1>"))
    }

    @Test
    fun destroyingViewMidParseDoesNotCrashOrLoadIntoWebView() {
        val standardDispatcher = StandardTestDispatcher()
        val (activity, fragment) = launchStandaloneMarkdownFragment(standardDispatcher)
        val countingWebView = installCountingWebView(fragment)

        fragment.updateMarkdown("# Mid-parse content")
        assertEquals(0, countingWebView.loadCount.get())

        // Destroy the view before the background parse finishes.
        activity.supportFragmentManager.beginTransaction()
            .detach(fragment)
            .commitNow()
        idleMain()

        standardDispatcher.scheduler.advanceUntilIdle()
        idleMain()

        assertEquals(0, countingWebView.loadCount.get())
    }

    @Test
    fun parsingRunsOffAndroidMainThreadWhileWebViewLoadsOnMainThread() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "markdown-parse-bg")
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        try {
            val parseThreadRef = AtomicReference<Thread?>()
            val parseLooperRef = AtomicReference<Looper?>()
            val loadLatch = CountDownLatch(1)
            val loadThreadRef = AtomicReference<Thread?>()

            val observingDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    bgDispatcher.dispatch(context) {
                        parseThreadRef.set(Thread.currentThread())
                        parseLooperRef.set(Looper.myLooper())
                        block.run()
                    }
                }
            }

            val (_, fragment) = launchStandaloneMarkdownFragment(observingDispatcher)
            val countingWebView = object : CountingWebView(fragment.requireContext()) {
                override fun loadDataWithBaseURL(
                    baseUrl: String?,
                    data: String,
                    mimeType: String?,
                    encoding: String?,
                    historyUrl: String?
                ) {
                    loadThreadRef.set(Thread.currentThread())
                    super.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl)
                    loadLatch.countDown()
                }
            }
            ReflectionHelpers.setField(fragment, "mMarkdown", countingWebView)

            val mainThread = Looper.getMainLooper().thread
            fragment.updateMarkdown("# Off-main parse")

            // Drain main looper until the background thread finishes and posts back to Main.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (loadLatch.count > 0 && System.nanoTime() < deadline) {
                idleMain()
                Thread.sleep(10)
            }

            assertEquals("WebView load must complete", 0, loadLatch.count)
            assertNotEquals("Markdown parsing must run off the main thread", mainThread, parseThreadRef.get())
            assertNotEquals("Markdown parsing must not run on MainLooper", Looper.getMainLooper(), parseLooperRef.get())
            assertEquals("WebView.loadDataWithBaseURL must run on the main thread", mainThread, loadThreadRef.get())
            assertTrue((countingWebView.lastLoadedHtml ?: "").contains("<h1>Off-main parse</h1>"))
        } finally {
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun remoteEditWhileHiddenMarksDirtyAndRendersWhenResumed() {
        val dispatchCount = AtomicInteger(0)
        val testDispatcher = CountingDispatcher(dispatchCount)
        val (activity, fragment) = launchStandaloneMarkdownFragment(testDispatcher)
        val countingWebView = installCountingWebView(fragment)

        // Move fragment to STARTED (simulating hidden tab under BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT).
        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.STARTED)
            .commitNow()
        idleMain()

        val remoteNote = Note("note1").apply {
            content = "# Remote Update While Hidden"
            tags = emptyList()
            isMarkdownEnabled = true
        }
        fragment.onNoteModifiedRemotely(remoteNote)
        idleMain()

        assertEquals(0, dispatchCount.get())
        assertEquals(0, countingWebView.loadCount.get())

        // Resume fragment (user returns to Preview tab) -> renders the dirty remote update.
        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.RESUMED)
            .commitNow()
        idleMain()

        assertEquals(1, dispatchCount.get())
        assertEquals(1, countingWebView.loadCount.get())
        assertTrue((countingWebView.lastLoadedHtml ?: "").contains("<h1>Remote Update While Hidden</h1>"))
    }

    // The preview is now rendered when it is opened, so anything that changes the text has to mark it stale.
    @Test
    fun returningToPreviewBeforeTheAutosaveShowsWhatWasJustTyped() {
        val (activity, editor) = openStoredNote("typed-note", "# First")
        selectTab(activity, 1)
        waitForPreview(activity, "<h1>First</h1>")
        selectTab(activity, 0)

        forgetOtherStaleMarks(activity, editor)
        ReflectionHelpers.getField<SimplenoteEditText>(editor, "mContentEditText").setText("# Typed")
        selectTab(activity, 1)

        waitForPreview(activity, "<h1>Typed</h1>")
    }

    @Test
    fun returningToPreviewBeforeTheAutosaveShowsABoxThatWasJustTicked() {
        val (activity, editor) = openStoredNote("ticked-note", "- [ ] task")
        selectTab(activity, 1)
        waitForPreview(activity, "task")
        val unticked = previewHtml(activity)
        selectTab(activity, 0)

        val editText = ReflectionHelpers.getField<SimplenoteEditText>(editor, "mContentEditText")
        forgetOtherStaleMarks(activity, editor)
        editText.text.getSpans(0, editText.length(), CheckableSpan::class.java).single().onClick(editText)
        selectTab(activity, 1)

        waitUntil("the preview shows the ticked box") { previewHtml(activity) != unticked }
    }

    // A save that lands after a tab switch marks the preview stale too, which would hide a missing mark.
    private fun forgetOtherStaleMarks(activity: NoteEditorActivity, editor: NoteEditorFragment) {
        ReflectionHelpers.setField(activity.getNoteMarkdownFragment(), "mIsPreviewDirty", false)
        ReflectionHelpers.setField(editor, "mIsMarkdownDirty", false)
    }

    private fun openStoredNote(key: String, content: String): Pair<NoteEditorActivity, NoteEditorFragment> {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.isMarkdownEnabled = true
        note.modificationDate = Calendar.getInstance()
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        controllers.add(controller)
        val activity = controller.get()
        val editor = ReflectionHelpers.getField<NoteEditorFragment>(activity, "mNoteEditorFragment")
        waitUntil("the editor shows the note") {
            ReflectionHelpers.getField<Note?>(editor, "mNote") != null &&
                !ReflectionHelpers.getField<Boolean>(editor, "mIsLoadingNote")
        }
        return activity to editor
    }

    private fun selectTab(activity: NoteEditorActivity, position: Int) {
        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = position
        idleMain()
    }

    private fun previewHtml(activity: NoteEditorActivity): String {
        val preview = activity.getNoteMarkdownFragment().requireView().findViewById<WebView>(R.id.markdown)
        return shadowOf(preview).lastLoadDataWithBaseURL?.data ?: ""
    }

    private fun waitForPreview(activity: NoteEditorActivity, expected: String) =
        waitUntil("the preview contains $expected") { previewHtml(activity).contains(expected) }

    // The note is read and the Markdown parsed off the main thread.
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.nanoTime() < deadline)
            idleMain()
            Thread.sleep(10)
        }
    }

    private fun launchPhoneEditor(
        isPreviewEnabled: Boolean,
        markdownDispatcher: CoroutineDispatcher
    ): Triple<NoteEditorActivity, NoteEditorFragment, NoteMarkdownFragment> {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorFragment.ARG_ITEM_ID, "note1")
            putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, isPreviewEnabled)
        }
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        controllers.add(controller)
        val activity = controller.get()
        idleMain()

        val note = Note("note1").apply {
            content = "# Initial"
            tags = emptyList()
            isMarkdownEnabled = true
            this.isPreviewEnabled = isPreviewEnabled
        }
        ReflectionHelpers.setField(activity, "mNote", note)

        val editorFragment = ReflectionHelpers.getField<NoteEditorFragment>(activity, "mNoteEditorFragment")
        val markdownFragment = activity.getNoteMarkdownFragment()
        editorFragment.markdownDispatcher = markdownDispatcher
        markdownFragment.markdownDispatcher = markdownDispatcher

        ReflectionHelpers.setField(editorFragment, "mNote", note)
        ReflectionHelpers.setField(editorFragment, "mIsMarkdownEnabled", true)
        ReflectionHelpers.setField(editorFragment, "mIsPreviewEnabled", isPreviewEnabled)
        ReflectionHelpers.setField(editorFragment, "mIsLoadingNote", false)
        ReflectionHelpers.setField(editorFragment, "mNoteMarkdownFragment", markdownFragment)
        ReflectionHelpers.setField(markdownFragment, "mNote", note)

        return Triple(activity, editorFragment, markdownFragment)
    }

    private fun launchStandaloneMarkdownFragment(
        markdownDispatcher: CoroutineDispatcher
    ): Pair<TestHostActivity, NoteMarkdownFragment> {
        val controller = Robolectric.buildActivity(TestHostActivity::class.java).setup()
        controllers.add(controller)
        val activity = controller.get()
        val repository = EmptyNotesRepository()

        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(fm: FragmentManager, f: Fragment, context: Context) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                        f.markdownDispatcher = markdownDispatcher
                    }
                }
            },
            false
        )

        val fragment = NoteMarkdownFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown")
            .commitNow()
        idleMain()
        return activity to fragment
    }

    private fun installCountingEditText(fragment: NoteEditorFragment, initialText: String): CountingEditText {
        val editText = CountingEditText(fragment.requireContext()).apply {
            setText(initialText)
        }
        ReflectionHelpers.setField(fragment, "mContentEditText", editText)
        return editText
    }

    private fun installCountingWebView(fragment: NoteMarkdownFragment): CountingWebView {
        val webView = CountingWebView(fragment.requireContext())
        ReflectionHelpers.setField(fragment, "mMarkdown", webView)
        return webView
    }

    private fun invokeUpdateMarkdownView(fragment: NoteEditorFragment) {
        ReflectionHelpers.callInstanceMethod<Any?>(fragment, "updateMarkdownView")
    }

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private class CountingEditText(context: Context) : SimplenoteEditText(context) {
        val previewReadCount = AtomicInteger(0)

        override val previewTextContent: String
            get() {
                previewReadCount.incrementAndGet()
                return super.previewTextContent
            }
    }

    private open class CountingWebView(context: Context) : WebView(context) {
        val loadCount = AtomicInteger(0)
        var lastLoadedHtml: String? = null

        override fun loadDataWithBaseURL(
            baseUrl: String?,
            data: String,
            mimeType: String?,
            encoding: String?,
            historyUrl: String?
        ) {
            loadCount.incrementAndGet()
            lastLoadedHtml = data
            super.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl)
        }
    }

    private class CountingDispatcher(
        private val count: AtomicInteger
    ) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            count.incrementAndGet()
            block.run()
        }
    }

    class TestHostActivity : AppCompatActivity(), GeneratedComponentManagerHolder {
        private val componentManager by lazy { ActivityComponentManager(this) }

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()
    }

    private class EmptyNotesRepository : NotesRepository {
        private val changes = MutableSharedFlow<NoteChange>()
        override suspend fun getNote(key: String): Note? = null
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
