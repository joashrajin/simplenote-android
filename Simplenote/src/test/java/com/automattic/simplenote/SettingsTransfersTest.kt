package com.automattic.simplenote

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.core.app.AppLocalesStorageHelper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.SettingsTransfers.Message
import com.automattic.simplenote.SettingsTransfers.Retry
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsTransfersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notesRepository = mock<NotesRepository>()
    private val transfers = SettingsTransfers(context, notesRepository, mock<TagsRepository>())
    private val scope = MainScope()

    private class RecordingScreen(private val visible: Boolean = true) : SettingsTransfers.Screen {
        val messages = mutableListOf<Message>()

        override fun show(message: Message): Boolean {
            if (visible) messages.add(message)
            return visible
        }
    }

    @Before
    fun setUp() {
        ImportDocumentsProvider.root = tempFolder.root
        Robolectric.setupContentProvider(ImportDocumentsProvider::class.java, AUTHORITY)
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("txt", "text/plain")
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn emptyList() }
        stubImportedNote {}
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun aScreenThatCanShowTheMessageGetsItWithoutAToast() {
        val screen = RecordingScreen()

        transfers.import(scope, textFile(), screen, inFlight = null)
        await { screen.messages.isNotEmpty() }

        assertEquals(listOf(Message(imported(1))), screen.messages)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aScreenThatCannotShowTheMessageGetsAToast() {
        transfers.export(scope, exportFile(), unsyncedOnly = false, RecordingScreen(visible = false))
        await { ShadowToast.getLatestToast() != null }

        assertEquals(exported(0), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aFailedImportOffersToImportAgain() {
        val screen = RecordingScreen()

        transfers.import(scope, Uri.parse("content://$AUTHORITY/missing.txt"), screen, inFlight = null)
        await { screen.messages.isNotEmpty() }

        assertEquals(listOf(Message(context.getString(R.string.import_error_file), Retry.IMPORT)), screen.messages)
    }

    @Test
    fun aFailedExportOffersTheSameExportAgain() {
        notesRepository.stub { onBlocking { allNotesForExport() } doThrow IllegalStateException("bucket") }
        val all = RecordingScreen()
        val unsynced = RecordingScreen()

        transfers.export(scope, exportFile(), unsyncedOnly = false, all)
        transfers.export(scope, exportFile(), unsyncedOnly = true, unsynced)
        await { all.messages.isNotEmpty() && unsynced.messages.isNotEmpty() }

        val text = context.getString(R.string.export_message_failure)
        assertEquals(listOf(Message(text, Retry.EXPORT)), all.messages)
        assertEquals(listOf(Message(text, Retry.EXPORT_UNSYNCED)), unsynced.messages)
    }

    @Test
    fun aPickerWithoutAFileIsReportedAsThatTransferFailing() {
        val screen = RecordingScreen()

        Retry.values().forEach { transfers.missingUri(it, screen) }

        val exportFailure = context.getString(R.string.export_message_failure)
        assertEquals(
            listOf(
                Message(context.getString(R.string.import_error_file), Retry.IMPORT),
                Message(exportFailure, Retry.EXPORT),
                Message(exportFailure, Retry.EXPORT_UNSYNCED),
            ),
            screen.messages,
        )
    }

    // Settings can be closed or rebuilt while a transfer runs, which then has to let the old screen go.
    @Test
    fun aRunningExportDoesNotKeepItsScreenAlive() {
        val read = CompletableDeferred<Unit>()
        notesRepository.stub {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                read.await()
                emptyList()
            }
        }

        try {
            val screen = startExport()
            idle()
            assertCollected(screen)
        } finally {
            read.complete(Unit)
            await { ShadowToast.getLatestToast() != null }
        }
        assertEquals(exported(0), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aRunningImportDoesNotKeepItsScreenAlive() {
        val saving = CountDownLatch(1)
        val release = CountDownLatch(1)
        stubImportedNote {
            saving.countDown()
            release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        // An import that is left running would stop every later test from starting one.
        try {
            val screen = startImport()
            idle()
            assertTrue(saving.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertCollected(screen)
        } finally {
            release.countDown()
            await { !PreferencesStreams.isImportRunning }
        }
        await { ShadowToast.getLatestToast() != null }
        assertEquals(imported(1), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aSecondImportDoesNotStart() {
        val release = CountDownLatch(1)
        stubImportedNote { release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        val screen = RecordingScreen()
        val first = transfers.import(scope, textFile(), screen, inFlight = null)

        try {
            assertNotNull(first)
            assertSame(first, transfers.import(scope, textFile("again.txt"), screen, inFlight = first))
            assertNull(transfers.import(scope, textFile("other.txt"), screen, inFlight = null))
        } finally {
            release.countDown()
            await { !PreferencesStreams.isImportRunning }
        }
        assertEquals(listOf(Message(imported(1))), screen.messages)
    }

    @Test
    @Config(sdk = [32])
    fun beforeAndroid13AToastIsInTheAppLanguage() {
        AppLocalesStorageHelper.persistLocales(context, "fr")

        transfers.missingUri(Retry.IMPORT, RecordingScreen(visible = false))

        val french = Configuration(context.resources.configuration).apply { setLocale(Locale.FRENCH) }
        val expected = context.createConfigurationContext(french).getString(R.string.import_error_file)
        assertNotEquals(context.getString(R.string.import_error_file), expected)
        assertEquals(expected, ShadowToast.getTextOfLatestToast())
    }

    // Separate functions, so that no local of the test still points at the screen.
    private fun startExport(): WeakReference<RecordingScreen> {
        val screen = RecordingScreen()
        transfers.export(scope, exportFile(), unsyncedOnly = false, screen)
        return WeakReference(screen)
    }

    private fun startImport(): WeakReference<RecordingScreen> {
        val screen = RecordingScreen()
        transfers.import(scope, textFile(), screen, inFlight = null)
        return WeakReference(screen)
    }

    private fun assertCollected(reference: WeakReference<*>) {
        repeat(100) {
            if (reference.get() == null) return
            System.gc()
            Thread.sleep(10)
        }
        assertNull("The transfer still holds its screen", reference.get())
    }

    private fun stubImportedNote(onSave: () -> Unit) {
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        notesRepository.stub { on { saveImportedNote(note) }.thenAnswer { onSave() } }
    }

    private fun textFile(name: String = "notes.txt"): Uri {
        tempFolder.newFile(name).writeText("imported note")
        return Uri.parse("content://$AUTHORITY/$name")
    }

    private fun exportFile(): Uri = Uri.fromFile(tempFolder.newFile())

    private fun imported(count: Int) =
        context.resources.getQuantityString(R.plurals.import_message_success_count, count, count)

    private fun exported(count: Int) =
        context.resources.getQuantityString(R.plurals.export_message_success_count, count, count)

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (!condition()) {
            assertTrue("Timed out", System.nanoTime() < deadline)
            Thread.sleep(10)
            idle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val AUTHORITY = "com.automattic.simplenote.test.transfers"
        const val TIMEOUT_SECONDS = 20L
    }
}
