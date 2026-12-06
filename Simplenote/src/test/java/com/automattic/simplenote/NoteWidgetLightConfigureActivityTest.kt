package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteWidgetLightConfigureActivityTest {
    @Test
    fun testCreateNoteClickPendingIntent() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val intent = Intent(context, NoteEditorActivity::class.java)
        val pendingIntent = NoteWidgetLightConfigureActivity.createNoteClickPendingIntent(context, 1, intent)
        assertNotNull(pendingIntent)
    }
}
