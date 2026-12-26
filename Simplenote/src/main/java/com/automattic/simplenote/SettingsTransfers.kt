package com.automattic.simplenote

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Import and export as Settings starts them, and the messages that report their results. It keeps no state: what is
 * running lives in [PreferencesStreams], and a transfer holds the [Screen] that started it only weakly. The message
 * goes to that screen if it can show it, and becomes a Toast if not.
 */
@Singleton
class SettingsTransfers @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val notesRepository: NotesRepository,
    private val tagsRepository: TagsRepository,
) {
    enum class Retry { IMPORT, EXPORT, EXPORT_UNSYNCED }

    data class Message(val text: String, val retry: Retry? = null)

    fun interface Screen {
        /** False if the screen is not visible, so that the message is shown another way. */
        fun show(message: Message): Boolean
    }

    /**
     * As [PreferencesStreams.importNotes]: returns [inFlight] while it is active, and null while an import started
     * elsewhere is running.
     */
    fun import(scope: CoroutineScope, uri: Uri, screen: Screen, inFlight: Job?): Job? {
        if (inFlight?.isActive == true) {
            return inFlight
        }

        AppLog.add(AppLog.Type.IMPORT, "Importing notes from $uri.")

        // Neither the import nor its message may hold the screen: both outlive it.
        val screenRef = WeakReference(screen)
        val job = PreferencesStreams.importNotes(
            scope,
            inFlight,
            { Importer.fromUri(appContext, uri, notesRepository, tagsRepository) },
            { deliver(screenRef, importMessage(it)) },
            onFinished = ::logImportResult,
        )
        if (job == null) {
            AppLog.add(AppLog.Type.IMPORT, "Another import is still running.")
        }
        return job
    }

    fun export(scope: CoroutineScope, uri: Uri, unsyncedOnly: Boolean, screen: Screen) {
        val resolver = appContext.contentResolver
        val screenRef = WeakReference(screen)
        PreferencesStreams.exportNotes(
            scope,
            export = { NotesExport.write(resolver, uri, unsyncedOnly, notesRepository, appContext.cacheDir) },
            onToast = {},
            onFinished = { deliver(screenRef, exportMessage(it, unsyncedOnly)) },
        )
    }

    /** The picker for [transfer] returned no file. */
    fun missingUri(transfer: Retry, screen: Screen) {
        val text = if (transfer == Retry.IMPORT) R.string.import_error_file else R.string.export_message_failure
        deliver(WeakReference(screen), Message(string(text), transfer))
    }

    private fun importMessage(result: PreferencesStreams.ImportResult): Message = when (result) {
        is PreferencesStreams.ImportResult.Success ->
            Message(quantityString(R.plurals.import_message_success_count, result.noteCount))
        is PreferencesStreams.ImportResult.Failure -> {
            val text = when (result.reason) {
                Importer.FailureReason.FileError -> R.string.import_error_file
                Importer.FailureReason.ParseError -> R.string.import_error_parse
                Importer.FailureReason.UnknownExportType -> R.string.import_unknown
            }
            Message(string(text), Retry.IMPORT)
        }
    }

    private fun exportMessage(result: PreferencesStreams.ExportResult, unsyncedOnly: Boolean): Message =
        when (result) {
            is PreferencesStreams.ExportResult.Success ->
                Message(quantityString(R.plurals.export_message_success_count, result.noteCount))
            PreferencesStreams.ExportResult.Failure -> Message(
                string(R.string.export_message_failure),
                if (unsyncedOnly) Retry.EXPORT_UNSYNCED else Retry.EXPORT,
            )
        }

    // Before Android 13 the app language reaches screens, not the application context these are read with.
    private fun localizedContext(): Context = ContextCompat.getContextForLanguage(appContext)

    private fun string(@StringRes id: Int): String = localizedContext().getString(id)

    private fun quantityString(id: Int, count: Int): String =
        localizedContext().resources.getQuantityString(id, count, count)

    private fun deliver(screenRef: WeakReference<Screen>, message: Message) {
        if (screenRef.get()?.show(message) != true) {
            Toast.makeText(appContext, message.text, Toast.LENGTH_SHORT).show()
        }
    }

    // Runs for every import, also when Settings closed before it ended.
    private fun logImportResult(result: PreferencesStreams.ImportResult) {
        val message = when (result) {
            is PreferencesStreams.ImportResult.Success -> "Notes imported correctly!"
            is PreferencesStreams.ImportResult.Failure -> when (result.reason) {
                Importer.FailureReason.FileError ->
                    "File error while importing note. Exception: " + result.message
                Importer.FailureReason.ParseError ->
                    "Parse error while importing note. Exception: " + result.message
                Importer.FailureReason.UnknownExportType ->
                    "Unknown error while importing note. Exception: " + result.message
            }
        }
        AppLog.add(AppLog.Type.IMPORT, message)
    }
}
