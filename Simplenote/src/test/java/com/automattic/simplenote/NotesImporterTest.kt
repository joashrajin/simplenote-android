package com.automattic.simplenote

import android.net.Uri
import com.automattic.simplenote.Importer.FailureReason
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.AppLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

class NotesImporterTest {

    @Test
    fun eachFailureMapsToItsMessage() {
        assertEquals(R.string.import_error_file, NotesImporter.messageFor(FailureReason.FileError))
        assertEquals(R.string.import_error_parse, NotesImporter.messageFor(FailureReason.ParseError))
        assertEquals(R.string.import_unknown, NotesImporter.messageFor(FailureReason.UnknownExportType))
    }

    @Test
    fun everyFailureReasonHasADistinctMessage() {
        val messages = FailureReason.entries.map(NotesImporter::messageFor)

        assertEquals(FailureReason.entries.size, messages.toSet().size)
    }

    @Test
    fun withoutAnActivityNothingIsImportedOrShown() {
        val uri = mock<Uri> { on { toString() } doReturn "content://notes/without-activity" }
        val notesRepository = mock<NotesRepository>()
        val tagsRepository = mock<TagsRepository>()

        assertNull(NotesImporter.importNotes(null, uri, notesRepository, tagsRepository))

        verifyNoInteractions(notesRepository, tagsRepository)
        val log = AppLog.get()
        assertTrue(log.contains("IMPORT: Importing notes from content://notes/without-activity."))
        assertTrue(log.contains("IMPORT: Could not import notes since activity is null"))
    }
}
