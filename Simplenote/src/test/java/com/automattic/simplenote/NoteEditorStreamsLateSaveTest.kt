package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Bucket.sync hands the write to a background executor, so a read straight after a save can still return the copy from
 * before it. These run the editor's writes against a bucket that stores a save only when the test says it has landed.
 */
@ExperimentalCoroutinesApi
class NoteEditorStreamsLateSaveTest {

    private val stored = mutableMapOf(KEY to """{"content":"body","tags":[],"systemTags":[]}""")
    private val pending = mutableListOf<Pair<String, String>>()
    private val bucket = mock<Bucket<Note>>()

    init {
        doAnswer { read(it.getArgument(0)) }.whenever(bucket).get(any())
        doAnswer {
            val note = it.getArgument<Note>(0)
            pending.add(note.simperiumKey to note.diffableValue.toString())
            Unit
        }.whenever(bucket).sync(any())
    }

    @Test
    fun aTagAddedAfterPinningKeepsTheNotePinned() = runTest {
        var held: Note? = null

        streams().setPinned(KEY, true) { held = it }
        land()
        // The tag field edits and saves whatever object the editor holds.
        held!!.addTag("work")
        held!!.save()
        land()

        assertTrue(read(KEY).isPinned)
        assertEquals(listOf("work"), read(KEY).tags)
    }

    @Test
    fun theEditorHoldsTheNewPreviewFlagBeforeTheWriteLands() = runTest {
        stored[KEY] = """{"content":"body","tags":[],"systemTags":["markdown"]}"""
        var held: Note? = null

        streams().setPreviewEnabled(KEY, true) { held = it }

        assertTrue(held!!.isPreviewEnabled)
    }

    @Test
    fun theEditorHoldsThePublishedNoteBeforeTheWriteLands() = runTest {
        var held: Note? = null

        streams().setPublished(KEY, true) { held = it }

        // The tag is all this write sets; isPublished also needs the URL the server answers with.
        assertEquals("[\"published\"]", held!!.getSystemTags().toString())
    }

    private fun TestScope.streams(): NoteEditorStreams {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repository = SimperiumNotesRepository(bucket, SearchQueryBuilder(), dispatcher)
        return NoteEditorStreams(repository, CoroutineScope(dispatcher), dispatcher)
    }

    private fun read(key: String) = Note(key, JSONObject(stored.getValue(key))).also { it.bucket = bucket }

    private fun land() {
        pending.forEach { (key, properties) -> stored[key] = properties }
        pending.clear()
    }

    private companion object {
        const val KEY = "note"
    }
}
