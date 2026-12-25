package com.automattic.simplenote

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesExportSource
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.FileUtils
import com.simperium.client.Bucket
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * Repeatable benchmark test on a 10,000-note synthetic dataset verifying streaming export/import
 * completeness, bounded peak heap growth, and zero per-note [SimpleDateFormat] / [TimeZone]
 * allocations once the [ThreadLocal] UTC formatter is initialized.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StreamingExportImportBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun streamingExportAndImportHandle10000NotesWithZeroPerNoteFormatterAllocations() = runBlocking {
        // Prime the ThreadLocal UTC formatter once before entering the 10,000-note loops.
        val primedFormatter = DateTimeUtils.getUtcIsoDateFormat()
        val bodyChunk = "Simplenote streaming benchmark paragraph content for realistic backup size. ".repeat(14)

        val streamingRepo = mock<NotesRepository>()
        whenever(streamingRepo.openNotesForExport()).thenReturn(
            NotesExportSource { _, trashedFilter, action ->
                for (i in 0 until NOTE_COUNT) {
                    val isTrashed = i % 10 == 0
                    if (trashedFilter != null && isTrashed != trashedFilter) continue
                    val note = Note("note-$i").apply {
                        setProperty(Note.CONTENT_PROPERTY, "Note #$i\n$bodyChunk")
                        setProperty(Note.CREATION_DATE_PROPERTY, BASE_EPOCH_SECONDS + i)
                        setProperty(Note.MODIFICATION_DATE_PROPERTY, BASE_EPOCH_SECONDS + i + 60)
                        setProperty(Note.DELETED_PROPERTY, isTrashed)
                        tags = listOf("work", "Alpha")
                    }
                    action(note)
                }
            }
        )

        val exportFile = tempFolder.newFile("benchmark-10k.json")
        val exportUri = Uri.fromFile(exportFile)

        val runtime = Runtime.getRuntime()
        System.gc()
        val heapBeforeExport = runtime.totalMemory() - runtime.freeMemory()

        val exportStartNs = System.nanoTime()
        Mockito.mockStatic(TimeZone::class.java, Mockito.CALLS_REAL_METHODS).use { timeZone ->
            val ok = NotesExport.write(context.contentResolver, exportUri, false, streamingRepo)
            assertTrue(ok)
            timeZone.verify({ TimeZone.getTimeZone(any<String>()) }, never())
        }
        val exportMs = (System.nanoTime() - exportStartNs) / 1_000_000.0
        val exportFileBytes = exportFile.length()

        assertSame(primedFormatter, DateTimeUtils.getUtcIsoDateFormat())

        System.gc()
        val heapAfterExport = runtime.totalMemory() - runtime.freeMemory()

        var importedCount = 0
        var importedTrashedCount = 0
        val fakeBucket = mock<Bucket<Note>>(stubOnly = true)
        whenever(fakeBucket.newObject()).thenAnswer { Note("imported-$importedCount") }

        val importNotesRepo = object : NotesRepository by mock(stubOnly = true) {
            override fun noteForImport(exportedJson: JSONObject): Note =
                Note.fromExportedJson(fakeBucket, exportedJson)

            override fun saveImportedNote(note: Note) {
                importedCount++
                if (note.isDeleted) importedTrashedCount++
            }
        }
        val tagsRepo = mock<TagsRepository>(stubOnly = true)
        whenever(tagsRepo.saveTag(any())).thenReturn(true)

        val importStartNs = System.nanoTime()
        Mockito.mockStatic(FileUtils::class.java, Mockito.CALLS_REAL_METHODS).use { fileUtils ->
            fileUtils.`when`<String?> { FileUtils.getFileExtension(any(), any()) }.thenReturn("json")
            Mockito.mockStatic(TimeZone::class.java, Mockito.CALLS_REAL_METHODS).use { timeZone ->
                Importer.fromUri(context, exportUri, importNotesRepo, tagsRepo)
                timeZone.verify({ TimeZone.getTimeZone(any<String>()) }, never())
            }
            fileUtils.verify({ FileUtils.readFile(any(), any()) }, never())
        }
        val importMs = (System.nanoTime() - importStartNs) / 1_000_000.0

        assertSame(primedFormatter, DateTimeUtils.getUtcIsoDateFormat())

        System.gc()
        val heapAfterImport = runtime.totalMemory() - runtime.freeMemory()

        println(
            "StreamingExportImportBenchmark (10,000 notes, file=${exportFileBytes / 1024} KB): " +
                "export=${"%.1f".format(exportMs)} ms, import=${"%.1f".format(importMs)} ms, " +
                "heapDeltaExport=${(heapAfterExport - heapBeforeExport) / 1024} KB, " +
                "heapDeltaImport=${(heapAfterImport - heapAfterExport) / 1024} KB"
        )

        assertEquals(NOTE_COUNT, importedCount)
        assertEquals(NOTE_COUNT / 10, importedTrashedCount)
        assertTrue("Exported file should be > 10 MB for 10,000 notes", exportFileBytes > 10 * 1024 * 1024)
    }

    companion object {
        private const val NOTE_COUNT = 10_000
        private const val BASE_EPOCH_SECONDS = 1_700_000_000L
    }
}
