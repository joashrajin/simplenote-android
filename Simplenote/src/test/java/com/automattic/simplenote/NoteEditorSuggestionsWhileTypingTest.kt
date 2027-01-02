package com.automattic.simplenote

import android.content.Intent
import android.database.MatrixCursor
import android.os.Looper
import android.text.Spanned
import android.text.style.TextAppearanceSpan
import android.widget.CursorAdapter
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorSuggestionsWhileTypingTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openEditor() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        saveNote("other-note", "Alpha plans")
        saveNote(OPEN_KEY, "Open text")
        waitUntil("the notes are stored") { application.mBuckets.notes.count() == 2 }
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, OPEN_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        idle()
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    // A query given up for the next one answers with nothing, which closes the dropdown until that one is read.
    @Test
    fun typingOnKeepsTheSuggestionsOfTheQueryInFlight() {
        val editor = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        val started = CountDownLatch(1)
        val answer = CompletableDeferred<Unit>()
        val real = WidgetStreams.notesRepository(application)
        val slow = object : NotesRepository by real {
            override suspend fun interlinkSuggestions(
                titleFilter: String,
                sort: SortOrder,
                excludeNoteKey: String?,
            ): NoteQueryResult {
                started.countDown()
                answer.await()
                return real.interlinkSuggestions(titleFilter, sort, excludeNoteKey)
            }
        }
        ReflectionHelpers.setField(editor, "mNoteEditorStreams", NoteEditorStreams(slow, CoroutineScope(SupervisorJob())))
        val adapter = ReflectionHelpers.getField<CursorAdapter>(editor, "mLinkAutocompleteAdapter")
        var rows: Int? = null
        val query = thread { rows = adapter.runQueryOnBackgroundThread("alp")?.use { it.count } }
        assertTrue(started.await(10, TimeUnit.SECONDS))

        editor.requireView().findViewById<EditText>(R.id.note_content).append("h")
        answer.complete(Unit)
        query.join(10_000)

        assertEquals(1, rows)
    }

    @Test
    fun suggestionsExcludeCurrentlyOpenNote() {
        val editor = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        val adapter = ReflectionHelpers.getField<CursorAdapter>(editor, "mLinkAutocompleteAdapter")

        var matchedKeys = emptyList<String>()
        val query = thread {
            adapter.runQueryOnBackgroundThread("Open")?.use { cursor ->
                val keyColumn = cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)
                matchedKeys = buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(keyColumn).replace("note", ""))
                    }
                }
            }
        }
        query.join(10_000)

        assertFalse("Open note should not be suggested", OPEN_KEY in matchedKeys)
    }

    @Test
    fun untitledNoteRendersMutedItalicFallbackAndConvertsToNonEmptyTitle() {
        val editor = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        val adapter = ReflectionHelpers.getField<CursorAdapter>(editor, "mLinkAutocompleteAdapter")
        val cursor = MatrixCursor(arrayOf("_id", Note.KEY_PROPERTY, Note.TITLE_INDEX_NAME)).apply {
            addRow(arrayOf<Any>(1L, "noteuntitled-1", ""))
            addRow(arrayOf<Any>(2L, "notetitled-2", "Project Roadmap"))
        }

        cursor.moveToFirst()
        val view = adapter.newView(editor.requireContext(), cursor, null) as TextView
        adapter.bindView(view, editor.requireContext(), cursor)

        val expectedFallback = editor.requireContext().getString(R.string.new_note_list)
        assertEquals(expectedFallback, view.text.toString())
        val spanned = view.text as Spanned
        val spans = spanned.getSpans(0, spanned.length, TextAppearanceSpan::class.java)
        assertEquals(1, spans.size)

        val convertedUntitled = adapter.convertToString(cursor)
        assertEquals(expectedFallback, convertedUntitled.toString())
        assertFalse(convertedUntitled is Spanned)

        cursor.moveToNext()
        adapter.bindView(view, editor.requireContext(), cursor)
        assertEquals("Project Roadmap", view.text.toString())
        assertFalse(view.text is Spanned)
        cursor.close()
    }

    @Test
    fun typingAfterChecklistOrCompletedLinkTriggersZeroSuggestionQueries() {
        val editor = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        val real = WidgetStreams.notesRepository(application)
        var queryCount = 0
        val counting = object : NotesRepository by real {
            override suspend fun interlinkSuggestions(
                titleFilter: String,
                sort: SortOrder,
                excludeNoteKey: String?,
            ): NoteQueryResult {
                queryCount++
                return real.interlinkSuggestions(titleFilter, sort, excludeNoteKey)
            }
        }
        ReflectionHelpers.setField(
            editor,
            "mNoteEditorStreams",
            NoteEditorStreams(counting, CoroutineScope(SupervisorJob())),
        )
        val contentEditText = editor.requireView().findViewById<SimplenoteEditText>(R.id.note_content)

        contentEditText.setText("- [x] Task\nWriting normal text")
        contentEditText.setSelection(contentEditText.length())
        assertFalse(contentEditText.enoughToFilter())

        contentEditText.setText("[Doc](simplenote://note/abc)\nMore prose")
        contentEditText.setSelection(contentEditText.length())
        assertFalse(contentEditText.enoughToFilter())

        idle()
        assertEquals(0, queryCount)
    }

    private fun saveNote(key: String, content: String) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.save()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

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

    companion object {
        private const val OPEN_KEY = "open-note"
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
