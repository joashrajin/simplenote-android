package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import kotlinx.coroutines.Job
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
        activity.notesRepository = mock<NotesRepository>()
        val requestCaptor = argumentCaptor<NoteSearchRequest>()

        mockStatic(WidgetStreams::class.java, Mockito.CALLS_REAL_METHODS).use { streams ->
            streams.`when`<Job> {
                WidgetStreams.search(any(), any(), any(), any())
            }.thenReturn(mock())

            val showDialogMethod = BaseNoteWidgetConfigureActivity::class.java.getDeclaredMethod("showPickerDialog")
            showDialogMethod.isAccessible = true
            showDialogMethod.invoke(activity)

            streams.verify { WidgetStreams.search(any(), any(), requestCaptor.capture(), any()) }
        }

        assertNull(requestCaptor.firstValue.limit)
    }
}
