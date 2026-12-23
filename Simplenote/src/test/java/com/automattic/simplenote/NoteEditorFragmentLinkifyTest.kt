package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.text.style.URLSpan
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.CoroutineDispatcher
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentLinkifyTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private lateinit var fragment: NoteEditorFragment
    private lateinit var editText: SimplenoteEditText
    private lateinit var linkifyDispatcher: ControllableDispatcher

    @Before
    fun setUp() {
        AppLog.clearForTesting()
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        setDetectLinksPref(true)

        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = INITIAL_CONTENT
        note.save()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") { currentEditor()?.text?.toString() == INITIAL_CONTENT }

        fragment = editorFragment()
        editText = currentEditor()!!
        // Wait for initial load linkification to finish before replacing dispatcher for deterministic tests
        waitUntil("initial linkify applies URLSpan") {
            editText.text!!.getSpans(0, editText.length(), URLSpan::class.java).isNotEmpty()
        }

        linkifyDispatcher = ControllableDispatcher()
        val streams = NoteEditorStreams(
            fragment.notesRepository,
            fragment.lifecycleScope,
            defaultDispatcher = linkifyDispatcher
        )
        ReflectionHelpers.setField(fragment, "mNoteEditorStreams", streams)
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
        AppLog.clearForTesting()
    }

    // Counting words splits the whole text, which stalls the main thread on a long note.
    @Test
    fun openingAndSavingANoteCountsNoWordsForTheLog() {
        editText.setText("$INITIAL_CONTENT with more words")
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "saveAndSyncNote")
        waitUntil("the save is logged") { AppLog.get().contains("Saved note callback in NoteEditorFragment") }

        val log = AppLog.get()
        assertTrue(log, log.contains("Loaded note"))
        assertFalse(log, log.contains("Words:"))
    }

    @Test
    fun unchangedAutosaveCheckboxToggleAndPausePerformZeroLinkScans() {
        // After initial load, mLinksDirty is false
        invokeLinkifyEditorContent()
        assertEquals(0, linkifyDispatcher.dispatchCount)

        // Checkbox toggle does not mark links dirty
        fragment.onCheckboxToggled()
        invokeLinkifyEditorContent()
        assertEquals(0, linkifyDispatcher.dispatchCount)

        // Pause without text changes triggers no link scan
        controller.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(0, linkifyDispatcher.dispatchCount)
    }

    @Test
    fun loadingANoteLeavesItsLinkScanToTheBackgroundDispatcher() {
        val otherNote: Note = application.mBuckets.notes.newObject(OTHER_NOTE_KEY)
        otherNote.content = "Open https://other.example"
        otherNote.save()
        waitUntil("second note persisted") {
            runCatching { application.mBuckets.notes.get(OTHER_NOTE_KEY) }.isSuccess
        }

        fragment.setNote(OTHER_NOTE_KEY, null)
        waitUntil("second note loaded") { editText.text.toString() == "Open https://other.example" }

        // The note shows before its scan has run
        assertEquals(1, linkifyDispatcher.dispatchCount)
        assertTrue(currentUrls().isEmpty())

        linkifyDispatcher.runAll()
        idle()

        assertEquals(listOf("https://other.example"), currentUrls())
    }

    @Test
    fun detectLinksPreferenceDisabledSkipsScan() {
        setDetectLinksPref(false)
        editText.text!!.append(" https://disabled.example")

        invokeLinkifyEditorContent()

        assertEquals(0, linkifyDispatcher.dispatchCount)
    }

    @Test
    fun editingTextTriggersAsyncScanAndSelectionChangedDetectsUrlSpan() {
        editText.text!!.append(" and https://added.example")

        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)
        // Not yet applied before background dispatcher executes
        assertFalse(currentUrls().contains("https://added.example"))

        linkifyDispatcher.runAll()
        idle()

        assertTrue(currentUrls().contains("https://added.example"))

        // Tapping/moving cursor onto the newly detected link opens the contextual action bar
        val linkStart = editText.text!!.indexOf("https://added.example")
        fragment.onSelectionChanged(linkStart + 2, linkStart + 2)
        val actionMode: Any? = ReflectionHelpers.getField(fragment, "mActionMode")
        assertNotNull(actionMode)
        assertEquals("https://added.example", ReflectionHelpers.getField<String>(fragment, "mLinkUrl"))
    }

    @Test
    fun typingWhileScanInFlightDiscardsStaleResultWithoutCorruptingSpans() {
        editText.text!!.append(" https://stale.example")

        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)

        // The user deletes the URL and types a longer line above the other link while the background scan is still
        // queued/in-flight, so every offset the scan found is in the text, but at other characters.
        val staleStart = editText.text!!.indexOf(" https://stale.example")
        editText.text!!.delete(staleStart, editText.length())
        editText.text!!.insert(0, "A line typed above the links\n")

        // Now complete the stale scan; it must be discarded without throwing IndexOutOfBoundsException
        linkifyDispatcher.runAll()
        idle()

        assertFalse(currentUrls().contains("https://stale.example"))
        assertEquals(listOf("https://initial.example"), currentUrls())
        assertEquals(currentUrls(), currentLinkedTexts())
    }

    @Test
    fun setNoteAndPlaceholderVisibleCancelInFlightScanAndResetDirty() {
        editText.text!!.append(" https://pending.example")
        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)

        // Showing placeholder cancels the in-flight scan and resets dirty state
        fragment.setPlaceholderVisible(true)
        linkifyDispatcher.runAll()
        idle()

        assertTrue(currentUrls().isEmpty())
        assertFalse(ReflectionHelpers.getField<Boolean>(fragment, "mLinksDirty"))

        // Subsequent linkifyEditorContent does not dispatch
        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)
    }

    @Test
    fun setNoteCancelsInFlightScanBeforeLoadingNextNote() {
        val otherNote: Note = application.mBuckets.notes.newObject(OTHER_NOTE_KEY)
        otherNote.content = "Plain note without links"
        otherNote.save()
        waitUntil("second note persisted") {
            runCatching { application.mBuckets.notes.get(OTHER_NOTE_KEY) }.isSuccess
        }

        editText.text!!.append(" https://first-note.example")
        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)

        fragment.setNote(OTHER_NOTE_KEY, null)
        // Release the old scan; it must be cancelled/discarded
        linkifyDispatcher.runAll()
        waitUntil("second note loaded") { editText.text.toString() == "Plain note without links" }
        linkifyDispatcher.runAll()
        idle()

        assertTrue(currentUrls().isEmpty())
    }

    @Test
    fun onDestroyViewCancelsInFlightScanAndResetsDirty() {
        editText.text!!.append(" https://closing.example")
        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)

        controller.pause().stop().destroy()
        linkifyDispatcher.runAll()
        idle()

        assertFalse(ReflectionHelpers.getField<Boolean>(fragment, "mLinksDirty"))
        assertFalse(currentUrls().contains("https://closing.example"))
    }

    @Test
    fun historyUpdateMarksLinksDirty() {
        assertFalse(ReflectionHelpers.getField<Boolean>(fragment, "mLinksDirty"))

        fragment.onHistoryUpdateNote("Revision https://revision.example")

        assertTrue(ReflectionHelpers.getField<Boolean>(fragment, "mLinksDirty"))
        invokeLinkifyEditorContent()
        assertEquals(1, linkifyDispatcher.dispatchCount)
        linkifyDispatcher.runAll()
        idle()
        assertEquals(listOf("https://revision.example"), currentUrls())
    }

    private fun invokeLinkifyEditorContent() {
        ReflectionHelpers.callInstanceMethod<Any?>(fragment, "linkifyEditorContent")
    }

    private fun currentUrls(): List<String> {
        val editable = editText.text ?: return emptyList()
        return editable.getSpans(0, editable.length, URLSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
            .map { it.url }
    }

    // The characters each link covers, in the order of currentUrls().
    private fun currentLinkedTexts(): List<String> {
        val editable = editText.text ?: return emptyList()
        return editable.getSpans(0, editable.length, URLSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
            .map { editable.substring(editable.getSpanStart(it), editable.getSpanEnd(it)) }
    }

    private fun setDetectLinksPref(enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(application)
            .edit()
            .putBoolean(PrefUtils.PREF_DETECT_LINKS, enabled)
            .commit()
    }

    private fun currentEditor(): SimplenoteEditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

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

    private class ControllableDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        var dispatchCount = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount++
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "linkify-test-note-1"
        private const val OTHER_NOTE_KEY = "linkify-test-note-2"
        private const val INITIAL_CONTENT = "Visit https://initial.example for details"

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
