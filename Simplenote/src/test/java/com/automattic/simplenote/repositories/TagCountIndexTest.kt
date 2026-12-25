package com.automattic.simplenote.repositories

import android.database.CursorWrapper
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The tag counts come from the index of a stored database, without reading the notes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagCountIndexTest {
    private val application: Simplenote = ApplicationProvider.getApplicationContext()
    private val notesBucket = application.mBuckets.notes
    private val tagsBucket = application.mBuckets.tags
    private var notesRead = 0
    private var tagsRead = 0

    @Test
    fun countsAreThoseOfTheNotesThemselves() = runBlocking {
        // A tag's key is not its name.
        saveTag("work", "Work")
        saveTag("home", "home")
        saveTag("unused", "unused")
        saveNote("one", listOf("Work"))
        saveNote("repeated", listOf("Work", "Work", "home"))
        saveNote("trashed", listOf("home"), isDeleted = true)
        saveNote("other-case", listOf("work"))
        saveNote("untagged", emptyList())
        saveNote("empty-name", listOf(""))
        waitForIndexedNotes(5)
        // The reindex can write the rows of a note again just after it was deleted for good.
        application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
            database.execSQL("INSERT INTO indexes (bucket, key, name, value) VALUES ('note', 'gone', 'tags', 'Work')")
        }

        val items = SimperiumTagsRepository(application.mBuckets.tags, countingNotesBucket(), Dispatchers.Unconfined)
            .allTags()

        val counts = items.associate { it.tag.name to it.noteCount }
        assertEquals(mapOf("Work" to 2, "home" to 2, "unused" to 0), counts)
        assertEquals(counts, counts.mapValues { (name, _) -> walkCount(name) })
        assertEquals("notes read in full", 0, notesRead)
    }

    @Test
    fun suggestTagsOrdersByLiveIndexCountsWithoutReadingTagsOrNotes() = runBlocking {
        saveTag("alpha", "Alpha")
        saveTag("beta", "Beta")
        saveTag("gamma", "Gamma")
        // Notes are saved after tags without re-saving existing tags.
        saveNote("one", listOf("Gamma"))
        saveNote("two", listOf("Gamma", "Alpha"))
        saveNote("three", listOf("Gamma"), isDeleted = true)
        waitForIndexedNotes(3)

        val suggestions = SimperiumTagsRepository(
            countingTagsBucket(),
            countingNotesBucket(),
            Dispatchers.Unconfined,
        ).suggestTags(SearchQueryBuilder.TAG_PREFIX)

        assertEquals(listOf("Gamma", "Alpha", "Beta"), suggestions)
        assertEquals("tags read in full", 0, tagsRead)
        assertEquals("notes read in full", 0, notesRead)
    }

    @Test
    fun suggestTagsDoesNotCountTrashedNotes() = runBlocking {
        saveTag("trashed", "Trashed")
        saveTag("used", "Used")
        saveNote("live", listOf("Used"))
        saveNote("restored", listOf("Used"), isDeleted = false)
        saveNote("trashed-1", listOf("Trashed"), isDeleted = true)
        saveNote("trashed-2", listOf("Trashed"), isDeleted = true)
        saveNote("trashed-3", listOf("Trashed"), isDeleted = true)
        waitForIndexedNotes(5)

        val suggestions = SimperiumTagsRepository(tagsBucket, countingNotesBucket(), Dispatchers.Unconfined)
            .suggestTags(SearchQueryBuilder.TAG_PREFIX)

        assertEquals(listOf("Used", "Trashed"), suggestions)
        assertEquals("notes read in full", 0, notesRead)
    }

    private fun walkCount(name: String): Int = notesBucket.query().execute().use { notes ->
        var count = 0
        while (notes.moveToNext()) {
            if (name in notes.getObject().tags) count++
        }
        count
    }

    private fun countingTagsBucket(): Bucket<Tag> {
        val counting = spy(tagsBucket)
        doAnswer { CountingTagsCursor(tagsBucket.searchObjects(it.getArgument<Query<Tag>>(0))) }
            .whenever(counting).searchObjects(any())
        return counting
    }

    private inner class CountingTagsCursor(private val rows: Bucket.ObjectCursor<Tag>) :
        CursorWrapper(rows), Bucket.ObjectCursor<Tag> {
        override fun getSimperiumKey(): String = rows.simperiumKey

        override fun getObject(): Tag {
            tagsRead++
            return rows.getObject()
        }
    }

    private fun countingNotesBucket(): Bucket<Note> {
        val counting = spy(notesBucket)
        doAnswer { CountingCursor(notesBucket.searchObjects(it.getArgument<Query<Note>>(0))) }
            .whenever(counting).searchObjects(any())
        return counting
    }

    private inner class CountingCursor(private val rows: Bucket.ObjectCursor<Note>) :
        CursorWrapper(rows), Bucket.ObjectCursor<Note> {
        override fun getSimperiumKey(): String = rows.simperiumKey

        override fun getObject(): Note {
            notesRead++
            return rows.getObject()
        }
    }

    private fun saveTag(key: String, name: String) {
        application.mBuckets.tags.newObject(key).apply { this.name = name }.save()
        val expected = ++tagsSaved
        waitUntil("the tag $name") { application.mBuckets.tags.query().count() == expected }
    }

    private var tagsSaved = 0

    private fun saveNote(key: String, tags: List<String>, isDeleted: Boolean = false) {
        val note = notesBucket.newObject(key)
        note.content = key
        note.tags = tags
        note.isDeleted = isDeleted
        note.save()
    }

    // A note's index is written after the note, so wait for it.
    private fun waitForIndexedNotes(count: Int) = waitUntil("the notes' tags in the index") {
        application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
            database.rawQuery("SELECT count(DISTINCT key) FROM indexes WHERE bucket = 'note' AND name = 'tags'", null)
                .use {
                    it.moveToFirst()
                    it.getInt(0) == count
                }
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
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
