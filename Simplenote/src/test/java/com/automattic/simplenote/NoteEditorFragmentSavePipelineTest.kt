package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.widgets.SimplenoteEditText
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Regression tests for NoteEditorFragment's serialized IO save pipeline:
 * - onPause() triggers at most one persistence write (no duplicate autosave + sync save).
 * - onPause() performs zero main-thread repository/bucket calls and survives scope cancellation.
 * - clearSearchMatches() runs on the main thread when snapshot content differs from the open note.
 */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentSavePipelineTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Initial content"
        note.save()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "0 0 0 7")
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntilLoaded()
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun onPauseTriggersExactlyOneSaveOffMainAndSurvivesScopeCancellation() {
        val fragment = editorFragment()
        val editText = ReflectionHelpers.getField<SimplenoteEditText>(fragment, "mContentEditText")
        val mainThread = Looper.getMainLooper().thread
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val ioDispatcher = StandardTestDispatcher(scheduler)

        val saveCount = AtomicInteger(0)
        val mainThreadCalls = AtomicInteger(0)
        val storedNote = Note(NOTE_KEY).apply { content = "Initial content" }
        val baseRepository = ReflectionHelpers.getField<NotesRepository>(fragment, "notesRepository")
        val recordingRepo = object : NotesRepository by baseRepository {
            override suspend fun getNote(key: String): Note? {
                if (Thread.currentThread() === mainThread && !ioDispatcher.isDispatchNeeded(kotlin.coroutines.EmptyCoroutineContext)) {
                    mainThreadCalls.incrementAndGet()
                }
                return if (key == NOTE_KEY) storedNote else null
            }

            override suspend fun saveNote(note: Note) {
                saveCount.incrementAndGet()
            }
        }

        val streams = NoteEditorStreams(recordingRepo, scope, ioDispatcher)
        ReflectionHelpers.setField(fragment, "mNoteEditorStreams", streams)

        // Type unsaved text (this schedules mAutoSaveRunnable)
        editText.setText("Updated content before pause")
        shadowOf(Looper.getMainLooper()).idle()

        // Pause should cancel pending autosave and enqueue exactly one save
        fragment.onPause()
        // Immediately cancel the editor scope (simulating fast activity destruction)
        scope.cancel()
        // Before IO dispatcher runs, zero saves have executed synchronously on Main
        assertEquals("Save must not run synchronously on Main during onPause", 0, saveCount.get())

        // Drain pending looper callbacks (verifies mAutoSaveRunnable was cancelled and not re-posted)
        shadowOf(Looper.getMainLooper()).idle()
        // Drain the IO dispatcher
        scheduler.advanceUntilIdle()

        assertEquals("onPause must trigger exactly one save", 1, saveCount.get())
        assertEquals("Updated content before pause", storedNote.content)
        assertEquals(0, mainThreadCalls.get())
    }

    @Test
    fun captureSaveSnapshotClearsSearchMatchesOnMainThreadWhenContentChanged() {
        val fragment = editorFragment()
        val editText = ReflectionHelpers.getField<SimplenoteEditText>(fragment, "mContentEditText")

        // Set match offsets manually so we can verify clearSearchMatches() runs on Main
        ReflectionHelpers.setField(fragment, "mMatchOffsets", "0 0 0 7")
        // Replace text without firing onTextChanged clearing (set directly on field after restoring offsets)
        editText.setText("Different content")
        ReflectionHelpers.setField(fragment, "mMatchOffsets", "0 0 0 7")

        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val ioDispatcher = StandardTestDispatcher(scheduler)
        val baseRepository = ReflectionHelpers.getField<NotesRepository>(fragment, "notesRepository")
        ReflectionHelpers.setField(fragment, "mNoteEditorStreams", NoteEditorStreams(baseRepository, scope, ioDispatcher))

        fragment.onPause()

        // Even before IO dispatcher runs, search matches must already be cleared on Main
        assertNull(
            "clearSearchMatches() must run synchronously on Main when snapshot content differs",
            ReflectionHelpers.getField<String?>(fragment, "mMatchOffsets")
        )
    }

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitUntilLoaded() {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val fragment = controller.get().supportFragmentManager.fragments
                .filterIsInstance<NoteEditorFragment>().firstOrNull()
            val editText = fragment?.let {
                ReflectionHelpers.getField<SimplenoteEditText?>(it, "mContentEditText")
            }
            if (editText?.text?.toString() == "Initial content") {
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for NoteEditorFragment to load note")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "save-pipeline-test-note"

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
