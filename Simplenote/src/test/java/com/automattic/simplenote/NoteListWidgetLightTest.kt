package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.database.sqlite.SQLiteBlobTooBigException
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.RestoredNotes
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.Query
import com.simperium.client.User
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = NoteListWidgetLightTest.WidgetTestApplication::class, sdk = [35])
class NoteListWidgetLightTest {
    private lateinit var app: WidgetTestApplication
    private lateinit var appWidgetManager: AppWidgetManager
    private val provider = NoteListWidgetLight()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.reset()
        appWidgetManager = mock {
            on { getAppWidgetOptions(any()) } doReturn Bundle()
        }
    }

    @Test
    fun testKeyListWidgetIdsLightConstant() {
        assertEquals("key_list_widget_ids_light", NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT)
    }

    @Test
    fun onUpdateAuthorizedSkipsRepositorySearchConfiguresEmptyViewAndNotifiesDataChanged() = runTest {
        app.userStatus = User.Status.AUTHORIZED

        provider.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))

        verify(app.notesRepository, never()).search(any())
        verify(appWidgetManager).notifyAppWidgetViewDataChanged(WIDGET_ID, R.id.widget_list)

        val viewsCaptor = argumentCaptor<RemoteViews>()
        verify(appWidgetManager).updateAppWidget(eq(WIDGET_ID), viewsCaptor.capture())
        val inflated = viewsCaptor.firstValue.apply(app, FrameLayout(app))
        val listView = inflated.findViewById<ListView>(R.id.widget_list)
        val emptyText = inflated.findViewById<TextView>(R.id.widget_text)
        assertSame(emptyText, listView.emptyView)
        assertEquals(app.getString(R.string.empty_notes_widget), emptyText.text.toString())
    }

    // Signed out, the list still reloads, so the previous account's rows can't stay in the widget's
    // collection and show again after signing in to another account.
    @Test
    fun onUpdateUnauthorizedSkipsRepositorySearchAndStillNotifiesDataChanged() = runTest {
        app.userStatus = User.Status.NOT_AUTHORIZED

        provider.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))

        verify(app.notesRepository, never()).search(any())
        verify(appWidgetManager).notifyAppWidgetViewDataChanged(WIDGET_ID, R.id.widget_list)

        val viewsCaptor = argumentCaptor<RemoteViews>()
        verify(appWidgetManager).updateAppWidget(eq(WIDGET_ID), viewsCaptor.capture())
        val inflated = viewsCaptor.firstValue.apply(app, FrameLayout(app))
        val listView = inflated.findViewById<ListView>(R.id.widget_list)
        val emptyText = inflated.findViewById<TextView>(R.id.widget_text)
        assertEquals(View.GONE, listView.visibility)
        assertEquals(View.VISIBLE, emptyText.visibility)
        assertEquals(app.getString(R.string.log_in_use_widget), emptyText.text.toString())
    }

    // Restored notes that wait for their account give the widget no rows, however long it waits.
    @Test
    fun notesWaitingForTheirAccountAreNotShownAsLoading() {
        app.noteCount = 1
        RestoredNotes.keep(app, "owner@example.com")

        val root = signedInViews().apply(app, FrameLayout(app))

        assertEquals(app.getString(R.string.empty_notes_widget), message(root).text.toString())
        RestoredNotes.forget(app)
    }

    // The empty view decides between the list and the "no notes" message once the list's adapter reports its count,
    // so the signed-in update must leave both visibilities to it.
    @Test
    fun signedInWithNoNotesShowsTheEmptyMessage() {
        val root = signedInViews().apply(app, FrameLayout(app))

        assertShowsTheEmptyMessage(root)

        list(root).adapter = adapterWith()
        assertShowsTheEmptyMessage(root)
    }

    // Reading the rows can take a while, and a blank widget or "no notes" meanwhile would look like they were gone.
    @Test
    fun signedInWithNotesShowsTheLoadingTextUntilTheRowsAreRead() {
        app.noteCount = 1

        val root = signedInViews().apply(app, FrameLayout(app))
        assertShowsTheLoadingText(root)

        list(root).adapter = adapterWith()
        assertShowsTheLoadingText(root)

        list(root).adapter = adapterWith("Note 1")
        assertShowsTheRows(root)
    }

    @Test
    fun aNoteTooBigToReadCountsAsANote() {
        app.isNoteTooBig = true

        val root = signedInViews().apply(app, FrameLayout(app))

        assertShowsTheLoadingText(root)
    }

    // Every saved note updates the widget.
    @Test
    fun anUpdateOfAListWithRowsKeepsShowingThem() {
        app.noteCount = 1
        val root = signedInViews().apply(app, FrameLayout(app))
        list(root).adapter = adapterWith("Note 1")

        signedInViews().reapply(app, root)

        assertShowsTheRows(root)
    }

    @Test
    fun theLastNoteGoingShowsTheEmptyMessage() {
        app.noteCount = 1
        val root = signedInViews().apply(app, FrameLayout(app))
        val adapter = ArrayAdapter(app, android.R.layout.simple_list_item_1, mutableListOf("Note 1"))
        list(root).adapter = adapter

        app.noteCount = 0
        signedInViews().reapply(app, root)
        assertShowsTheRows(root)
        adapter.clear()
        shadowOf(Looper.getMainLooper()).idle()

        assertShowsTheEmptyMessage(root)
    }

    @Test
    fun signingInWithNotesShowsTheLoadingTextUntilTheRowsAreRead() {
        app.userStatus = User.Status.NOT_AUTHORIZED
        val root = updatedViews().apply(app, FrameLayout(app))
        app.noteCount = 1

        signedInViews().reapply(app, root)

        assertShowsTheLoadingText(root)
    }

    // The rows can reach the list with the update itself, and nothing then looks again at whether it is empty.
    @Test
    fun anEmptyListUpdatedAgainKeepsItsMessage() {
        val root = signedInViews().apply(app, FrameLayout(app))
        list(root).adapter = adapterWith()

        signedInViews().reapply(app, root)

        assertShowsTheEmptyMessage(root)
    }

    @Test
    fun signedInWithNotesShowsTheList() {
        val root = signedInViews().apply(app, FrameLayout(app))

        list(root).adapter = adapterWith("Note 1", "Note 2")

        assertEquals(View.VISIBLE, list(root).visibility)
        assertEquals(View.GONE, message(root).visibility)
    }

    // The host reapplies an update to the views it already shows, so the signed-out visibilities are still there.
    @Test
    fun signingInFromTheSignedOutStateHandsVisibilityToTheEmptyView() {
        app.userStatus = User.Status.NOT_AUTHORIZED
        val root = updatedViews().apply(app, FrameLayout(app))
        assertEquals(app.getString(R.string.log_in_use_widget), message(root).text.toString())

        signedInViews().reapply(app, root)

        assertShowsTheEmptyMessage(root)
        list(root).adapter = adapterWith("Note 1")
        assertEquals(View.VISIBLE, list(root).visibility)
        assertEquals(View.GONE, message(root).visibility)
    }

    private fun signedInViews(): RemoteViews {
        app.userStatus = User.Status.AUTHORIZED
        return updatedViews()
    }

    private fun updatedViews(): RemoteViews {
        appWidgetManager = mock {
            on { getAppWidgetOptions(any()) } doReturn Bundle()
        }
        provider.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))
        val viewsCaptor = argumentCaptor<RemoteViews>()
        verify(appWidgetManager).updateAppWidget(eq(WIDGET_ID), viewsCaptor.capture())
        return viewsCaptor.firstValue
    }

    private fun assertShowsTheLoadingText(root: View) {
        assertEquals(View.VISIBLE, message(root).visibility)
        assertEquals(View.GONE, list(root).visibility)
        assertEquals(app.getString(R.string.loading_notes), message(root).text.toString())
    }

    private fun assertShowsTheRows(root: View) {
        assertEquals(View.VISIBLE, list(root).visibility)
        assertEquals(View.GONE, message(root).visibility)
    }

    private fun assertShowsTheEmptyMessage(root: View) {
        assertEquals(View.VISIBLE, message(root).visibility)
        assertEquals(View.GONE, list(root).visibility)
        assertEquals(app.getString(R.string.empty_notes_widget), message(root).text.toString())
    }

    private fun list(root: View): ListView = root.findViewById(R.id.widget_list)

    private fun message(root: View): TextView = root.findViewById(R.id.widget_text)

    private fun adapterWith(vararg titles: String) =
        ArrayAdapter(app, android.R.layout.simple_list_item_1, titles.toList())

    class WidgetTestApplication : Application(), GeneratedComponentManager<Any> {
        var userStatus: User.Status = User.Status.AUTHORIZED
        lateinit var notesRepository: NotesRepository

        // The notes the bucket has, for the provider's check that there are any.
        var noteCount = 0
        var isNoteTooBig = false
        private val notesBucketMock = mock<Bucket<Note>>().also { bucket ->
            val cursor = mock<Bucket.ObjectCursor<Note>> { on { count } doAnswer {
                if (isNoteTooBig) throw SQLiteBlobTooBigException("Row too big") else noteCount
            } }
            doAnswer { Query<Note>(bucket) }.whenever(bucket).query()
            doReturn(cursor).whenever(bucket).searchObjects(any())
        }

        private val userMock = mock<User> { on { status } doAnswer { userStatus } }
        private val simperiumMock = mock<Simperium> { on { user } doReturn userMock }

        fun reset() {
            userStatus = User.Status.AUTHORIZED
            notesRepository = mock()
            noteCount = 0
            isNoteTooBig = false
        }

        private val component = object : GeneratedComponent, AppEntryPoint, NotesRepositoryEntryPoint {
            override fun simperium(): Simperium = simperiumMock
            override fun notesBucket(): Bucket<Note> = notesBucketMock
            override fun tagsBucket(): Bucket<Tag> = mock()
            override fun preferencesBucket(): Bucket<Preferences> = mock()
            override fun accountBucket(): Bucket<Account> = mock()
            override fun notesRepository(): NotesRepository = notesRepository
        }

        override fun generatedComponent(): Any = component
    }

    private companion object {
        const val WIDGET_ID = 20
    }
}
