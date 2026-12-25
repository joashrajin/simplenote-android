package com.automattic.simplenote

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.database.MatrixCursor
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.google.android.material.button.MaterialButton
import com.simperium.Simperium
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.wheneverBlocking
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteWidgetConfigureActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val controllers = mutableListOf<ActivityController<out Activity>>()

    @After
    fun tearDown() {
        controllers.forEach { controller ->
            controller.pause().stop().destroy()
        }
        controllers.clear()
        shadowOf(Looper.getMainLooper()).idle()
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun darkConfigureShowsSignInDialogWhenSignedOut() {
        assertSignedOutShowsSignInDialog(NoteWidgetDarkConfigureActivity::class.java)
    }

    @Test
    fun lightConfigureShowsSignInDialogWhenSignedOut() {
        assertSignedOutShowsSignInDialog(NoteWidgetLightConfigureActivity::class.java)
    }

    @Test
    fun signedOutCancelFinishesWithoutLaunchingSignIn() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = launch(NoteWidgetLightConfigureActivity::class.java)
        val activity = controller.get()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertFalse(activity.isFinishing)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(context.getString(android.R.string.cancel), dialog.getButton(DialogInterface.BUTTON_NEGATIVE).text)
    }

    @Test
    fun signedInEmptyLibraryShowsEmptyStateAndCreateNoteButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        configureSignedInUser()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer {
            NoteQueryResult.Notes(fakeCursor(emptyList()), searchSnapshot = null)
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch(NoteWidgetLightConfigureActivity::class.java, isFromWidget = true).get()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        assertFalse(activity.isFinishing)
        assertEquals(View.GONE, dialog.findViewById<ListView>(R.id.list)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.empty_state)!!.visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.error_state)!!.visibility)

        val actionButton = dialog.findViewById<MaterialButton>(R.id.empty_action_button)!!
        assertEquals(context.getString(R.string.empty_notes_search_button_default), actionButton.text.toString())

        actionButton.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(NoteListFragment.ACTION_NEW_NOTE, startedIntent.action)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun signedInSearchFiltersLiveAndClearSearchRestoresList() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        configureSignedInUser()
        val allNotes = listOf(
            "To-Do List" to "Pick up groceries",
            "Meeting Notes" to "Review roadmap",
        )
        val seenQueries = mutableListOf<String?>()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer { invocation ->
            val request = invocation.getArgument<NoteSearchRequest>(0)
            seenQueries.add(request.rawSearch)
            val query = request.rawSearch.orEmpty().lowercase()
            val filtered = if (query.isEmpty()) {
                allNotes
            } else {
                allNotes.filter { (title, snippet) ->
                    title.lowercase().contains(query) || snippet.lowercase().contains(query)
                }
            }
            NoteQueryResult.Notes(fakeCursor(filtered), searchSnapshot = request.rawSearch)
        }
        ScreenshotDataOverrides.notesRepository = repository

        launch(NoteWidgetLightConfigureActivity::class.java)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val list = dialog.findViewById<ListView>(R.id.list)!!
        val searchInput = dialog.findViewById<EditText>(R.id.search_input)!!
        val emptyState = dialog.findViewById<View>(R.id.empty_state)!!
        val emptyMessage = dialog.findViewById<TextView>(R.id.empty_message)!!
        val emptyActionButton = dialog.findViewById<MaterialButton>(R.id.empty_action_button)!!

        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(2, list.adapter.count)

        searchInput.setText("groceries")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(1, list.adapter.count)

        searchInput.setText("nonexistent")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, list.visibility)
        assertEquals(View.VISIBLE, emptyState.visibility)
        assertEquals(context.getString(R.string.note_widget_empty_no_matches), emptyMessage.text.toString())
        assertEquals(context.getString(R.string.note_widget_clear_search), emptyActionButton.text.toString())

        emptyActionButton.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", searchInput.text.toString())
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(View.GONE, emptyState.visibility)
        assertEquals(2, list.adapter.count)
        assertEquals(listOf(null, "groceries", "nonexistent", null), seenQueries)
    }

    @Test
    fun signedInQueryErrorShowsInlineErrorAndRetryRecovers() {
        configureSignedInUser()
        var attempts = 0
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer {
            attempts++
            if (attempts == 1) {
                NoteQueryResult.InvalidQuery
            } else {
                NoteQueryResult.Notes(fakeCursor(listOf("Shopping List" to "Coffee beans")), searchSnapshot = null)
            }
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch(NoteWidgetDarkConfigureActivity::class.java).get()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val list = dialog.findViewById<ListView>(R.id.list)!!
        val emptyState = dialog.findViewById<View>(R.id.empty_state)!!
        val errorState = dialog.findViewById<View>(R.id.error_state)!!
        val retryButton = dialog.findViewById<MaterialButton>(R.id.retry_button)!!

        assertFalse(activity.isFinishing)
        assertEquals(View.GONE, list.visibility)
        assertEquals(View.GONE, emptyState.visibility)
        assertEquals(View.VISIBLE, errorState.visibility)

        retryButton.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, attempts)
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(View.GONE, errorState.visibility)
        assertEquals(1, list.adapter.count)
    }

    @Test
    fun signedInNewNoteButtonLaunchesCreateNewNote() {
        configureSignedInUser()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer {
            NoteQueryResult.Notes(fakeCursor(listOf("To-Do List" to "Milk")), searchSnapshot = null)
        }
        ScreenshotDataOverrides.notesRepository = repository

        val activity = launch(NoteWidgetLightConfigureActivity::class.java, isFromWidget = true).get()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(NoteListFragment.ACTION_NEW_NOTE, startedIntent.action)
        assertTrue(activity.isFinishing)
    }

    // Leaving to write a note cancels the placement, which would remove the widget being added.
    @Test
    fun placingAWidgetOffersNoNewNote() {
        configureSignedInUser()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer {
            NoteQueryResult.Notes(fakeCursor(emptyList()), searchSnapshot = null)
        }
        ScreenshotDataOverrides.notesRepository = repository

        launch(NoteWidgetLightConfigureActivity::class.java)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.empty_state)!!.visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.empty_action_button)!!.visibility)
        assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility)
    }

    @Test
    fun placingAWidgetStillOffersToClearASearchThatMatchesNothing() {
        configureSignedInUser()
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer { invocation ->
            val isSearch = invocation.getArgument<NoteSearchRequest>(0).rawSearch != null
            val rows = if (isSearch) emptyList() else listOf("To-Do List" to "Milk")
            NoteQueryResult.Notes(fakeCursor(rows), searchSnapshot = null)
        }
        ScreenshotDataOverrides.notesRepository = repository

        launch(NoteWidgetLightConfigureActivity::class.java)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.findViewById<EditText>(R.id.search_input)!!.setText("nothing")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.empty_action_button)!!.visibility)
    }

    private fun <A : Activity> assertSignedOutShowsSignInDialog(activityClass: Class<A>) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = launch(activityClass).get()

        assertFalse(activity.isFinishing)
        val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        assertEquals(
            context.getString(R.string.note_widget_sign_in_action),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString()
        )
        assertEquals(
            context.getString(android.R.string.cancel),
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString()
        )

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(IntentUtils.getMainActivityClassName(context), startedIntent.component?.className)
        assertEquals(
            AnalyticsTracker.Stat.NOTE_WIDGET_SIGN_IN_TAPPED,
            BundleCompat.getSerializable(
                startedIntent.extras!!,
                WidgetUtils.KEY_WIDGET_CLICK,
                AnalyticsTracker.Stat::class.java
            )
        )
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
    }

    private fun configureSignedInUser() {
        val signedInUser = mock<User> { on { status } doReturn User.Status.AUTHORIZED }
        ScreenshotDataOverrides.simperium = mock<Simperium> { on { user } doReturn signedInUser }
    }

    private fun <A : Activity> launch(
        activityClass: Class<A>,
        isFromWidget: Boolean = false
    ): ActivityController<A> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, activityClass).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, WIDGET_ID)
        if (isFromWidget) {
            intent.putExtra(WidgetUtils.KEY_WIDGET_CLICK, AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED)
        }
        val controller = Robolectric.buildActivity(activityClass, intent).create()
        controllers.add(controller)
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun fakeCursor(rows: List<Pair<String, String>>): ObjectCursor<Note> {
        val matrix = MatrixCursor(arrayOf("_id", Note.TITLE_INDEX_NAME, Note.CONTENT_PREVIEW_INDEX_NAME))
        rows.forEachIndexed { index, (title, snippet) ->
            matrix.addRow(arrayOf<Any>(index.toLong() + 1L, title, snippet))
        }
        return object : ObjectCursor<Note>, android.database.Cursor by matrix {
            override fun getSimperiumKey(): String = "note-${matrix.position}"

            override fun getObject(): Note = Note("note-${matrix.position}").apply {
                val (title, snippet) = rows[matrix.position]
                content = "$title\n$snippet"
            }
        }
    }

    private companion object {
        const val WIDGET_ID = 42
    }
}
