package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.wheneverBlocking
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteWidgetDarkConfigureActivityTest {
    @Test
    fun testCreateNoteClickPendingIntent() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val intent = Intent(context, NoteEditorActivity::class.java)
        val pendingIntent = NoteWidgetDarkConfigureActivity.createNoteClickPendingIntent(context, 1, intent)
        assertNotNull(pendingIntent)
    }

    @Test
    fun showDialogRequestsUnboundedNoteListQuery() {
        val activity = Robolectric.buildActivity(NoteWidgetDarkConfigureActivity::class.java).get()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenReturn(NoteQueryResult.InvalidQuery)
        activity.notesRepository = repository
        val requestCaptor = argumentCaptor<NoteSearchRequest>()

        val showDialogMethod = BaseNoteWidgetConfigureActivity::class.java.getDeclaredMethod("showPickerDialog")
        showDialogMethod.isAccessible = true
        showDialogMethod.invoke(activity)
        shadowOf(Looper.getMainLooper()).idle()

        verifyBlocking(repository) { search(requestCaptor.capture()) }
        assertNull(requestCaptor.firstValue.limit)
    }
}
