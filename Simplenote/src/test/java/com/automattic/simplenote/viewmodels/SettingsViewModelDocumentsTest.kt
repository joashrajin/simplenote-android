package com.automattic.simplenote.viewmodels

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.ImportDocumentsProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.automattic.simplenote.viewmodels.SettingsEffect.OpenDocument
import com.automattic.simplenote.viewmodels.SettingsEffect.ShowToast
import com.simperium.Simperium
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The import, export and unsynced-export effects of [SettingsViewModel], ported from the document tests in
 * PreferencesFragmentTest: the same intents, analytics, files and messages, with the picker result sent back as
 * [SettingsEvent.DocumentResult] instead of going through an activity.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsViewModelDocumentsTest {
    @get:Rule
    val coroutineTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val preferencesRepository = mock<PreferencesRepository> {
        onBlocking { isAnalyticsEnabled() } doReturn true
        onBlocking { wasSustainer() } doReturn false
    }
    private val simperium = mock<Simperium>()
    private val notesRepository = mock<NotesRepository>()
    private val tagsRepository = mock<TagsRepository>()

    private val effects = mutableListOf<SettingsEffect>()
    private var collection: Job? = null
    private lateinit var analytics: MockedStatic<AnalyticsTracker>

    @Before
    fun setUp() {
        analytics = mockStatic(AnalyticsTracker::class.java)
        ImportDocumentsProvider.root = tempFolder.root
        Robolectric.setupContentProvider(ImportDocumentsProvider::class.java, DOCUMENTS_AUTHORITY)
        shadowOf(MimeTypeMap.getSingleton()).apply {
            addExtensionMimeTypeMapping("txt", "text/plain")
            addExtensionMimeTypeMapping("json", "application/json")
            addExtensionMimeTypeMapping("pdf", "application/pdf")
        }
    }

    @After
    fun tearDown() {
        collection?.cancel()
        analytics.close()
    }

    // Opening the pickers

    @Test
    fun importClickOpensAJsonOrTextDocumentAndTracks() {
        val viewModel = open()

        viewModel.onEvent(SettingsEvent.ImportClicked)

        val effect = effects.single() as OpenDocument
        assertEquals(SettingsDocument.Import, effect.document)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, effect.intent.action)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), effect.intent.categories)
        assertEquals("*/*", effect.intent.type)
        assertArrayEquals(
            arrayOf("text/*", "application/json"),
            effect.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        analytics.verify {
            AnalyticsTracker.track(
                Stat.SETTINGS_IMPORT_NOTES,
                AnalyticsTracker.CATEGORY_NOTE,
                "preferences_import_data_button",
            )
        }
    }

    @Test
    fun exportClickCreatesANamedJsonDocumentWithoutTracking() {
        val viewModel = open()

        viewModel.onEvent(SettingsEvent.ExportClicked)

        val effect = effects.single() as OpenDocument
        assertEquals(SettingsDocument.Export, effect.document)
        assertCreatesExportDocument(effect.intent)
        verifyNothingTracked()
    }

    @Test
    fun unsyncedExportClickCreatesTheSameDocument() {
        val viewModel = open()

        viewModel.onEvent(SettingsEvent.ExportUnsyncedClicked)

        val effect = effects.single() as OpenDocument
        assertEquals(SettingsDocument.ExportUnsynced, effect.document)
        assertCreatesExportDocument(effect.intent)
        verifyNothingTracked()
    }

    // Document results

    @Test
    fun importResultImportsTheChosenFile() {
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        // FileUtils.readFile ends every line with a newline.
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        val viewModel = open()

        viewModel.onEvent(result(SettingsDocument.Import, fileUri("notes.txt", "imported note")))

        verify(notesRepository).saveImportedNote(note)
        assertEquals(listOf(ShowToast(R.string.import_message_success)), effects)
        analytics.verify {
            AnalyticsTracker.track(Stat.SETTINGS_IMPORT_NOTES, AnalyticsTracker.CATEGORY_NOTE, "import_notes_type_txt")
        }
    }

    @Test
    fun importResultReportsEachImportFailure() {
        val viewModel = open()
        val failures = listOf(
            fileUri("notes.pdf", "binary") to R.string.import_unknown,
            fileUri("notes.json", "not json") to R.string.import_error_parse,
            documentUri("missing.txt") to R.string.import_error_file,
        )

        failures.forEach { (uri, _) -> viewModel.onEvent(result(SettingsDocument.Import, uri)) }

        assertEquals(failures.map { (_, message) -> ShowToast(message) }, effects)
        verify(notesRepository, never()).saveImportedNote(any())
    }

    @Test
    fun exportResultWritesEveryNote() {
        val active = note("a", "Alpha", tags = listOf("b", "A"), pinned = true, markdown = true, url = "https://x")
        val trashed = note("t", "Trashed", deleted = true)
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn listOf(active, trashed) }
        val file = tempFolder.newFile("export.json")
        val viewModel = open()

        viewModel.onEvent(result(SettingsDocument.Export, Uri.fromFile(file)))

        assertEquals(listOf(ShowToast(R.string.export_message_success)), effects)
        val export = JSONObject(file.readText())
        val activeJson = export.getJSONArray("activeNotes").getJSONObject(0)
        assertEquals(1, export.getJSONArray("activeNotes").length())
        assertEquals("a", activeJson.getString("id"))
        assertEquals("Alpha", activeJson.getString("content"))
        assertEquals("created-a", activeJson.getString("creationDate"))
        assertEquals("modified-a", activeJson.getString("lastModified"))
        assertTrue(activeJson.getBoolean("pinned"))
        assertTrue(activeJson.getBoolean("markdown"))
        assertEquals("[\"A\",\"b\"]", activeJson.getJSONArray("tags").toString())
        assertEquals("https://x", activeJson.getString("publicURL"))
        val trashedJson = export.getJSONArray("trashedNotes").getJSONObject(0)
        assertEquals("t", trashedJson.getString("id"))
        assertEquals(
            setOf("id", "content", "creationDate", "lastModified"),
            trashedJson.keys().asSequence().toSet(),
        )
    }

    @Test
    fun exportFailureToastsFailure() {
        notesRepository.stub { onBlocking { allNotesForExport() } doThrow IllegalStateException("bucket") }
        val viewModel = open()

        viewModel.onEvent(result(SettingsDocument.Export, Uri.fromFile(tempFolder.newFile("x.json"))))

        assertEquals(listOf(ShowToast(R.string.export_message_failure)), effects)
    }

    @Test
    fun unsyncedExportResultWritesOnlyNewAndModifiedNotes() {
        val notes = listOf(
            note("new", "New", isNew = true),
            note("modified", "Modified", modified = true),
            note("synced", "Synced"),
        )
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn notes }
        val file = tempFolder.newFile("unsynced.json")
        val viewModel = open()

        viewModel.onEvent(result(SettingsDocument.ExportUnsynced, Uri.fromFile(file)))

        assertEquals(listOf(ShowToast(R.string.export_message_success)), effects)
        val activeNotes = JSONObject(file.readText()).getJSONArray("activeNotes")
        val ids = (0 until activeNotes.length()).map { activeNotes.getJSONObject(it).getString("id") }
        assertEquals(listOf("new", "modified"), ids)
    }

    @Test
    fun exportFinishingAfterTheScreenClosesIsWrittenWithoutAToast() {
        val notes = listOf(note("a", "Alpha"))
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn notes }
        val file = tempFolder.newFile("late.json")
        val io = StandardTestDispatcher(coroutineTestRule.testDispatcher.scheduler)
        val owner = ViewModelStore()
        val viewModel = createIn(owner, io)

        viewModel.onEvent(result(SettingsDocument.Export, Uri.fromFile(file)))
        owner.clear()
        coroutineTestRule.testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("a", JSONObject(file.readText()).getJSONArray("activeNotes").getJSONObject(0).getString("id"))
        assertTrue(effects.isEmpty())
    }

    @Test
    fun canceledOrEmptyResultsDoNothing() {
        val viewModel = open()

        viewModel.onEvent(
            SettingsEvent.DocumentResult(
                SettingsDocument.Export,
                Activity.RESULT_CANCELED,
                Intent().setData(Uri.fromFile(tempFolder.newFile("canceled.json"))),
            )
        )
        viewModel.onEvent(SettingsEvent.DocumentResult(SettingsDocument.Import, Activity.RESULT_OK, null))

        assertTrue(effects.isEmpty())
        verify(notesRepository, never()).noteForImport(any<String>())
        assertEquals(0L, tempFolder.root.resolve("canceled.json").length())
    }

    @Test
    fun resultWithoutAUriToastsExportFailure() {
        val viewModel = open()

        viewModel.onEvent(SettingsEvent.DocumentResult(SettingsDocument.Import, Activity.RESULT_OK, Intent()))

        assertEquals(listOf(ShowToast(R.string.export_message_failure)), effects)
        verify(notesRepository, never()).noteForImport(any<String>())
    }

    private fun open(): SettingsViewModel = newViewModel(coroutineTestRule.testDispatcher).also(::collectEffects)

    private fun createIn(owner: ViewModelStore, io: CoroutineDispatcher): SettingsViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = newViewModel(io) as T
        }
        return ViewModelProvider(owner, factory)[SettingsViewModel::class.java].also(::collectEffects)
    }

    private fun newViewModel(io: CoroutineDispatcher) = SettingsViewModel(
        SettingsPrefsStore(application),
        preferencesRepository,
        simperium,
        notesRepository,
        tagsRepository,
        application,
        io,
    )

    private fun collectEffects(viewModel: SettingsViewModel) {
        collection = CoroutineScope(coroutineTestRule.testDispatcher).launch {
            viewModel.effects.collect { effects += it }
        }
    }

    private fun result(document: SettingsDocument, uri: Uri) =
        SettingsEvent.DocumentResult(document, Activity.RESULT_OK, Intent().setData(uri))

    // Imports resolve their type through the content resolver, so they are served by a content provider.
    private fun fileUri(name: String, content: String): Uri {
        tempFolder.newFile(name).writeText(content)
        return documentUri(name)
    }

    private fun documentUri(name: String): Uri = Uri.parse("content://$DOCUMENTS_AUTHORITY/$name")

    private fun assertCreatesExportDocument(intent: Intent) {
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
        assertEquals("application/json", intent.type)
        assertEquals(application.getString(R.string.export_file), intent.getStringExtra(Intent.EXTRA_TITLE))
    }

    private fun verifyNothingTracked() {
        analytics.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull(), anyOrNull()) }, never())
        analytics.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull(), anyOrNull(), anyOrNull()) }, never())
        analytics.verify({ AnalyticsTracker.track(any<Stat>()) }, never())
        analytics.verify({ AnalyticsTracker.track(any<Stat>(), anyOrNull<Map<String, *>>()) }, never())
    }

    private fun note(
        key: String,
        content: String,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        markdown: Boolean = false,
        url: String = "",
        deleted: Boolean = false,
        isNew: Boolean = false,
        modified: Boolean = false,
    ): Note = mock {
        on { simperiumKey } doReturn key
        on { this.content } doReturn content
        on { creationDateString } doReturn "created-$key"
        on { modificationDateString } doReturn "modified-$key"
        on { isPinned } doReturn pinned
        on { isMarkdownEnabled } doReturn markdown
        on { this.tags } doReturn ArrayList(tags)
        on { publishedUrl } doReturn url
        on { isDeleted } doReturn deleted
        on { this.isNew } doReturn isNew
        on { isModified } doReturn modified
    }

    private companion object {
        const val DOCUMENTS_AUTHORITY = "com.automattic.simplenote.test.documents"
    }
}
