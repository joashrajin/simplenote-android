package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonWriter
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.android.SearchStatements
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.util.Calendar

/** Streaming JSON imports against a real note database. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ImporterStreamingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val database: SQLiteDatabase = SQLiteDatabase.create(null)
    private lateinit var fixture: NotesBucketFixture
    private lateinit var repository: SimperiumNotesRepository
    private lateinit var tagsRepository: TagsRepository

    @Before
    fun setUp() {
        fixture = NotesBucketFixture(database)
        fixture.pool.holds = false
        val statements = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
        repository = SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined) {
            statements
        }
        tagsRepository = mock {
            whenever(it.saveTag(any())).thenReturn(true)
        }
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun aLongImportHoldsOneNoteAtATime() = runBlocking {
        val exportFile = folder.newFile("simplenote.json")
        val body = "word ".repeat(800)
        JsonWriter(exportFile.bufferedWriter()).use { writer ->
            writer.beginObject()
            writer.name("activeNotes").beginArray()
            repeat(LONG_IMPORT - TRASHED_COUNT) { index ->
                writer.beginObject()
                writer.name("id").value("active-$index")
                writer.name("content").value("Active $index\n$body")
                writer.name("creationDate").value("2024-01-15T10:20:30.123Z")
                writer.name("lastModified").value("2024-01-16T11:21:31.456Z")
                writer.endObject()
            }
            writer.endArray()
            writer.name("trashedNotes").beginArray()
            repeat(TRASHED_COUNT) { index ->
                writer.beginObject()
                writer.name("id").value("trashed-$index")
                writer.name("content").value("Trashed $index\n$body")
                writer.name("creationDate").value("2024-01-15T10:20:30.123Z")
                writer.name("lastModified").value("2024-01-16T11:21:31.456Z")
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }

        val created = ArrayList<WeakReference<Note>>()
        var mostHeld = 0
        val counting = object : NotesRepository by repository {
            override fun noteForImport(exportedJson: JSONObject): Note =
                repository.noteForImport(exportedJson).also { note ->
                    created.add(WeakReference(note))
                    if (created.size % 500 == 0) {
                        System.gc()
                        mostHeld = maxOf(mostHeld, created.count { it.get() != null })
                    }
                }
        }

        val count = Mockito.mockStatic(AnalyticsTracker::class.java).use {
            Importer.fromUri(context, Uri.fromFile(exportFile), counting, tagsRepository)
        }

        assertEquals(LONG_IMPORT, count)
        assertEquals(LONG_IMPORT, repository.allNotesForExport().size)
        assertEquals(TRASHED_COUNT, repository.trashedNoteCount())
        assertTrue("$mostHeld notes held at once", mostHeld in 1..2)
    }

    @Test
    fun streamingImportPreservesAllExportedNoteFields() = runBlocking {
        val exportFile = folder.newFile("roundtrip.json")
        fixture.addSyncedNote("a", "Title\nBody with café 🚀") {
            creationDate = Calendar.getInstance().apply { timeInMillis = 1705314030000L }
            modificationDate = Calendar.getInstance().apply { timeInMillis = 1705400491000L }
            isPinned = true
            isMarkdownEnabled = true
            tags = listOf("alpha", "beta")
        }
        fixture.addSyncedNote("b", "In the trash") {
            creationDate = Calendar.getInstance().apply { timeInMillis = 1705314030000L }
            modificationDate = Calendar.getInstance().apply { timeInMillis = 1705314030000L }
            isDeleted = true
        }
        assertEquals(
            2,
            NotesExport.write(context.contentResolver, Uri.fromFile(exportFile), false, repository, folder.root),
        )

        val targetDb = SQLiteDatabase.create(null)
        try {
            val targetFixture = NotesBucketFixture(targetDb)
            targetFixture.pool.holds = false
            val targetStatements = SearchStatements(targetDb, Note.BUCKET_NAME, Note.Schema())
            val targetRepo = SimperiumNotesRepository(
                targetFixture.bucket,
                SearchQueryBuilder(),
                Dispatchers.Unconfined,
            ) { targetStatements }

            val importedCount = Mockito.mockStatic(AnalyticsTracker::class.java).use {
                Importer.fromUri(context, Uri.fromFile(exportFile), targetRepo, tagsRepository)
            }

            assertEquals(2, importedCount)
            val imported = targetRepo.allNotesForExport()
            assertEquals(2, imported.size)

            val active = imported.single { !it.isDeleted }
            assertEquals("Title\nBody with café 🚀", active.content)
            assertTrue(active.isPinned)
            assertTrue(active.isMarkdownEnabled)
            assertEquals(listOf("alpha", "beta"), active.tags)
            assertEquals("2024-01-15T10:20:30.000Z", active.creationDateString)
            assertEquals("2024-01-16T10:21:31.000Z", active.modificationDateString)

            val trashed = imported.single { it.isDeleted }
            assertEquals("In the trash", trashed.content)
            assertFalse(trashed.isPinned)
            assertFalse(trashed.isMarkdownEnabled)
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun aJsonImportThatCannotBeStoredThrowsFileError() {
        val exportFile = folder.newFile("full.json")
        exportFile.writeText("""{"activeNotes":[{"content":"a"},{"content":"b"}]}""")
        val failingRepo = object : NotesRepository by repository {
            override fun failedToStore(notes: List<Note>): Boolean = true
        }

        val failure = Mockito.mockStatic(AnalyticsTracker::class.java).use {
            assertThrows(Importer.ImportException::class.java) {
                Importer.fromUri(context, Uri.fromFile(exportFile), failingRepo, tagsRepository)
            }
        }

        assertEquals(Importer.FailureReason.FileError, failure.reason)
    }

    private companion object {
        const val LONG_IMPORT = 2_500
        const val TRASHED_COUNT = 250
    }
}
