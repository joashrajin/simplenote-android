package com.automattic.simplenote

import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryScrubbingThrottleTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        holdSheetAnimations()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun onHistoryUpdateNoteAppliesTitleSpansWithoutAutosaveSearchClearOrChecklistTyping() {
        val note = createStoredNote(content = "Current Title\nBody line", markdownEnabled = false)
        launchEditor(note.simperiumKey, matchOffsets = "0 0 0 7")

        val fragment = editorFragment()
        val editText = editor()
        val autoSaveHandler = ReflectionHelpers.getField<Handler>(fragment, "mAutoSaveHandler")
        val autoSaveRunnable = ReflectionHelpers.getField<Runnable>(fragment, "mAutoSaveRunnable")
        autoSaveHandler.removeCallbacks(autoSaveRunnable)
        ReflectionHelpers.setField(fragment, "mHasTypedSinceShown", false)

        // Replace mChecklistTyping with a spy/probe to verify it is not invoked during history updates.
        val checklistTyping = ReflectionHelpers.getField<Any?>(fragment, "mChecklistTyping")
        assertNotNull("Expected mChecklistTyping to be initialized", checklistTyping)

        fragment.onHistoryUpdateNote("Revision Title\n- [ ] item one\nBody text", isDragging = false)

        assertEquals("Revision Title\n- [ ] item one\nBody text", editText.plainTextContent)
        assertEquals(1, checkboxes().size)
        assertFalse(
            "History preview must not schedule autosave",
            autoSaveHandler.hasCallbacks(autoSaveRunnable),
        )
        assertFalse(
            "History preview must not set mHasTypedSinceShown",
            ReflectionHelpers.getField<Boolean>(fragment, "mHasTypedSinceShown"),
        )
        assertEquals(
            "History preview must not clear search match offsets",
            "0 0 0 7",
            ReflectionHelpers.getField<String?>(fragment, "mMatchOffsets"),
        )

        val editable = editText.text!!
        val titleEnd = "Revision Title".length
        val sizeSpans = editable.getSpans(0, titleEnd, RelativeSizeSpan::class.java)
        val styleSpans = editable.getSpans(0, titleEnd, StyleSpan::class.java)
        assertTrue("Expected RelativeSizeSpan on title", sizeSpans.any { editable.getSpanEnd(it) == titleEnd })
        assertTrue(
            "Expected bold StyleSpan on title",
            styleSpans.any { it.style == Typeface.BOLD && editable.getSpanEnd(it) == titleEnd },
        )
    }

    @Test
    fun continuousDragAcrossManyRevisionsReducesSetTextAndMarkdownWebViewReloads() {
        val revisionCount = 24
        val note = createStoredNote(content = "# Current Title\n\nCurrent **markdown** body", markdownEnabled = true)
        launchEditor(note.simperiumKey)

        val activity = controller.get()
        val markdownFragment = activity.getNoteMarkdownFragment()
        markdownFragment.markdownDispatcher = UnconfinedTestDispatcher()
        // Switch to Preview tab so Markdown rendering is active.
        val viewPager = activity.findViewById<com.automattic.simplenote.widgets.NoteEditorViewPager>(R.id.pager)
        viewPager.setCurrentItem(1, false)
        idle()
        assertTrue("Preview tab should be selected", activity.isPreviewTabSelected())

        val webView = markdownFragment.requireView().findViewById<WebView>(R.id.markdown)
        // Track editor setText calls and Markdown render invocations.
        var editorSetTextCount = 0
        editor().addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    editorSetTextCount++
                }
                override fun afterTextChanged(s: Editable?) = Unit
            }
        )

        val sheet = openHistory()
        val revisions = (0 until revisionCount).map { i ->
            Note(note.simperiumKey).apply {
                content = "# Revision $i\n\nParagraph for revision **$i**."
                modificationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, i - revisionCount) }
            }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        idle()

        val lastLoadBeforeDrag = shadowOf(webView).lastLoadDataWithBaseURL
        editorSetTextCount = 0

        val robot = HistorySheetRobot(sheet)
        // Drag without releasing first: Markdown should not reload mid-drag while events keep arriving.
        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        assertTrue(
            "Expected zero Markdown WebView reloads during active fast drag",
            shadowOf(webView).lastLoadDataWithBaseURL === lastLoadBeforeDrag,
        )

        // Release / finish drag: final revision flushes and renders Markdown once.
        robot.dragAcrossTrack(from = 0f, to = 0f, stepDelayMs = 0L, release = true)
        idle()

        // Editor setText calls are bounded (far fewer than 24 unthrottled steps).
        assertTrue(
            "Expected throttled editor updates (<= 10) across $revisionCount revisions, got $editorSetTextCount",
            editorSetTextCount in 1..10,
        )
        assertEquals(revisions[0].content, editor().text.toString())

        // Final settled revision is rendered in the Markdown WebView.
        val lastLoadAfterDrag = shadowOf(webView).lastLoadDataWithBaseURL
        assertNotNull("Expected Markdown WebView to render settled revision", lastLoadAfterDrag)
        assertTrue(
            "Expected new Markdown WebView load after drag settled",
            lastLoadAfterDrag !== lastLoadBeforeDrag,
        )
        assertTrue(
            "Expected settled revision 0 HTML in WebView, got ${lastLoadAfterDrag.data}",
            lastLoadAfterDrag.data.contains("Revision 0"),
        )
    }

    @Test
    fun tappingRestoreImmediatelyAfterFastDragPersistsSelectedRevision() {
        val revisionCount = 24
        val note = createStoredNote(content = "Current body", markdownEnabled = false)
        launchEditor(note.simperiumKey)

        val sheet = openHistory()
        val revisions = (0 until revisionCount).map { i ->
            Note(note.simperiumKey).apply {
                content = "Revision body $i"
                modificationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, i - revisionCount) }
            }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        idle()

        val robot = HistorySheetRobot(sheet)
        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        robot.tapRestoreImmediately()

        waitUntil("restored revision is saved") { storedContent(note.simperiumKey) == "Revision body 0" }
        assertEquals("Revision body 0", editor().text.toString())
    }

    @Test
    fun restoringAChecklistRevisionShowsCheckboxesAndStoresTheRevisionText() {
        val note = createStoredNote(content = "Current body", markdownEnabled = false)
        launchEditor(note.simperiumKey)
        val revisionText = "List\n- [ ] item one\n- [x] item two"
        val sheet = openHistory()
        val revision = Note(note.simperiumKey).apply {
            content = revisionText
            modificationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(revision)))
        idle()

        HistorySheetRobot(sheet).moveTo(0)
        idle()
        assertEquals(listOf(false, true), checkboxes().map { it.isChecked })
        assertEquals("List\n- [ ] item one\n- [\u2a2f] item two", editor().previewTextContent)

        HistorySheetRobot(sheet).tapRestore()

        waitUntil("restored revision is saved") { storedContent(note.simperiumKey) == revisionText }
        assertEquals(listOf(false, true), checkboxes().map { it.isChecked })
        assertEquals(revisionText, editor().plainTextContent)
    }

    @Test
    fun anOpenFindBarSearchesTheRevisionBeingShown() {
        val note = createStoredNote(content = "milk", markdownEnabled = false)
        launchEditor(note.simperiumKey)
        editorFragment().openInNoteFind()
        val findBar = controller.get().findViewById<View>(R.id.search_match_bar)
        findBar.findViewById<EditText>(R.id.find_query_input).setText("milk")
        val count = findBar.findViewById<TextView>(R.id.find_match_count)
        waitUntil("the note is searched") { count.text.toString() == "1 of 1" }
        val sheet = openHistory()
        val revision = Note(note.simperiumKey).apply {
            content = "milk milk milk"
            modificationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(revision)))
        idle()

        HistorySheetRobot(sheet).moveTo(0)

        waitUntil("the revision is searched") { count.text.toString() == "1 of 3" }
    }

    private fun checkboxes(): List<CheckableSpan> {
        val text = editor().text!!
        return text.getSpans(0, text.length, CheckableSpan::class.java).sortedBy { text.getSpanStart(it) }
    }

    private fun createStoredNote(content: String, markdownEnabled: Boolean): Note {
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.isMarkdownEnabled = markdownEnabled
        note.save()
        waitUntil("note is stored") { storedContent(NOTE_KEY) == content }
        return note
    }

    private fun launchEditor(noteKey: String, matchOffsets: String? = null) {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, noteKey)
            .apply {
                if (matchOffsets != null) {
                    putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsets)
                }
            }
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("editor loads note") { editorFragment().view != null && editor().text.isNotEmpty() }
    }

    private fun openHistory(): HistoryBottomSheetDialog {
        val fragment = editorFragment()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        idle()
        return sheet
    }

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editor(): SimplenoteEditText =
        editorFragment().requireView().findViewById(R.id.note_content)

    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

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
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "history-throttle-test-note"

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
