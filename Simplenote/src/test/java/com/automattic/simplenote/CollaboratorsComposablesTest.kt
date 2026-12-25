package com.automattic.simplenote

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.compose.AddCollaboratorDialog
import com.automattic.simplenote.compose.CollaboratorsScreen
import com.automattic.simplenote.compose.RemoveCollaboratorDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.repositories.CollaboratorsActionResult
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel
import com.automattic.simplenote.viewmodels.CollaboratorsViewModel.Event
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Drives the collaborators composables directly: the add and remove dialogs through their callbacks, and
 * CollaboratorsScreen through a real CollaboratorsViewModel over a fake repository, which can answer deleted and
 * filtered results that the shared screenshot fake cannot. CollaboratorsActivityFlowsTest covers the activity wiring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CollaboratorsComposablesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val repository = FakeCollaboratorsRepository()

    // AddCollaboratorDialog

    @Test
    fun addDialogShowsTheEmailFieldFocusedAndReportsTypingAndAccept() {
        var collaborator by mutableStateOf("")
        var textChanges = 0
        var added: String? = null
        composeRule.setContent {
            SimplenoteTheme {
                AddCollaboratorDialog(
                    collaborator = collaborator,
                    errorRes = null,
                    onTextChanged = {
                        collaborator = it
                        textChanges++
                    },
                    onAddCollaborator = { added = it },
                    onDismiss = {},
                )
            }
        }

        node(R.string.add_collaborator).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.onNode(hasSetTextAction()).performTextInput("ada@example.com")
        node(R.string.accept).performClick()

        assertEquals(1, textChanges)
        assertEquals("ada@example.com", added)
    }

    @Test
    fun addDialogAddsTypedTextAtTheEndOfARestoredDraft() {
        var collaborator by mutableStateOf("ada@example.co")
        composeRule.setContent {
            SimplenoteTheme {
                AddCollaboratorDialog(
                    collaborator = collaborator,
                    errorRes = null,
                    onTextChanged = { collaborator = it },
                    onAddCollaborator = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("m")
        composeRule.waitForIdle()

        assertEquals("ada@example.com", collaborator)
    }

    @Test
    fun addDialogImeDoneSubmitsCurrentInput() {
        var collaborator by mutableStateOf("")
        var added: String? = null
        composeRule.setContent {
            SimplenoteTheme {
                AddCollaboratorDialog(
                    collaborator = collaborator,
                    errorRes = null,
                    onTextChanged = { collaborator = it },
                    onAddCollaborator = { added = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("  alex@example.com  ")
        composeRule.onNode(hasSetTextAction()).performImeAction()

        assertEquals("  alex@example.com  ", added)
    }

    @Test
    fun addDialogShowsTheErrorAndCancelDismisses() {
        var dismissed = false
        composeRule.setContent {
            SimplenoteTheme {
                AddCollaboratorDialog(
                    collaborator = "ada@example.com",
                    errorRes = R.string.invalid_collaborator,
                    onTextChanged = {},
                    onAddCollaborator = {},
                    onDismiss = { dismissed = true },
                )
            }
        }

        node(R.string.invalid_collaborator).assertIsDisplayed()
        node(R.string.cancel).performClick()

        assertEquals(true, dismissed)
    }

    // RemoveCollaboratorDialog

    @Test
    fun removeDialogShowsCollaboratorEmailAndConfirmsOrDismisses() {
        var confirmed = 0
        var dismissed = 0
        val email = "ada@example.com"
        composeRule.setContent {
            SimplenoteTheme {
                RemoveCollaboratorDialog(
                    collaborator = email,
                    onConfirm = { confirmed++ },
                    onDismiss = { dismissed++ },
                )
            }
        }

        node(R.string.remove_collaborator).assertIsDisplayed()
        composeRule.onNodeWithText(
            context.getString(R.string.remove_collaborator_message_with_email, email)
        ).assertIsDisplayed()
        node(R.string.remove).performClick()
        node(R.string.cancel).performClick()

        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    // CollaboratorsScreen

    @Test
    fun searchFiltersTheListAndClearingRestoresIt() {
        val viewModel = screen(NOTE_WITH_COLLABORATORS)

        searchIcon().performClick()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.onNode(hasSetTextAction()).performTextInput("gra")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("grace@example.com").assertIsDisplayed()
        composeRule.onNodeWithText("ada@example.com").assertDoesNotExist()
        assertEquals("gra", repository.lastQuery)

        composeRule.onNodeWithContentDescription(
            context.getString(androidx.appcompat.R.string.abc_searchview_description_clear)
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("ada@example.com").assertIsDisplayed()
        assertEquals("", repository.lastQuery)
        assertNull(viewModel.event.value)
    }

    @Test
    fun upWhileSearchingCollapsesTheSearchAndResetsTheQuery() {
        val viewModel = screen(NOTE_WITH_COLLABORATORS)
        searchIcon().performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("gra")

        upButton().performClick()
        composeRule.waitForIdle()

        node(R.string.collaborators).assertIsDisplayed()
        searchIcon().assertIsDisplayed()
        composeRule.onNodeWithText("ada@example.com").assertIsDisplayed()
        assertNull(repository.lastQuery)
        assertNull("Collapsing the search must not close the screen", viewModel.event.value)
    }

    @Test
    fun backWhileSearchingCollapsesTheSearch() {
        screen(NOTE_WITH_COLLABORATORS)
        searchIcon().performClick()
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
        composeRule.waitForIdle()

        composeRule.runOnUiThread { backDispatcher().onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        searchIcon().assertIsDisplayed()
    }

    @Test
    fun upWithoutASearchClosesTheScreen() {
        val viewModel = screen(NOTE_WITH_COLLABORATORS)

        upButton().performClick()

        assertEquals(Event.CloseCollaboratorsEvent, viewModel.event.value)
    }

    @Test
    fun aSearchWithNoMatchesKeepsTheSearchAvailable() {
        screen(NOTE_WITH_COLLABORATORS)
        searchIcon().performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("nobody")
        upButton().performClick()
        composeRule.waitForIdle()

        searchIcon().assertIsDisplayed()
    }

    @Test
    fun aNoteWithoutCollaboratorsHidesSearchAndShowsTheInvite() {
        screen(NOTE_EMPTY)

        node(R.string.add_email_collaborator_message).assertIsDisplayed()
        searchIcon().assertDoesNotExist()
    }

    @Test
    fun removingTheLastCollaboratorWhileSearchingFoldsTheSearchAway() {
        val viewModel = screen(NOTE_SINGLE)
        searchIcon().performClick()
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()

        composeRule.runOnUiThread { viewModel.removeCollaborator("solo@example.com") }
        composeRule.waitForIdle()

        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        node(R.string.add_email_collaborator_message).assertIsDisplayed()
    }

    @Test
    fun aDeletedNoteRendersNeitherTheListNorTheInvite() {
        screen(NOTE_DELETED)

        node(R.string.collaborators).assertIsDisplayed()
        node(R.string.shared_with).assertDoesNotExist()
        node(R.string.add_email_collaborator_message).assertDoesNotExist()
    }

    @Test
    fun fabAndRowsSendTheirEvents() {
        val viewModel = screen(NOTE_WITH_COLLABORATORS)

        composeRule.onNodeWithContentDescription(context.getString(R.string.add_collaborator)).performClick()
        assertEquals(Event.AddCollaboratorEvent(NOTE_WITH_COLLABORATORS), viewModel.event.value)

        composeRule.onNodeWithContentDescription(context.getString(R.string.add_collaborator))
            .performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(Event.LongAddCollaboratorEvent, viewModel.event.value)

        removeButtons()[0].performClick()
        assertEquals(Event.RemoveCollaboratorEvent("ada@example.com"), viewModel.event.value)

        removeButtons()[0].performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(Event.LongRemoveCollaboratorEvent, viewModel.event.value)
    }

    private fun screen(noteId: String): CollaboratorsViewModel {
        val viewModel = CollaboratorsViewModel(repository)
        composeRule.setContent {
            SimplenoteTheme {
                CollaboratorsScreen(viewModel)
            }
        }
        composeRule.runOnUiThread { viewModel.loadCollaborators(noteId) }
        composeRule.waitForIdle()
        return viewModel
    }

    private fun node(@StringRes text: Int) = composeRule.onNodeWithText(context.getString(text))

    private fun searchIcon() =
        composeRule.onNodeWithContentDescription(context.getString(R.string.search_collaborators))

    private fun upButton() = composeRule.onNodeWithContentDescription(
        context.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
    )

    private fun removeButtons() =
        composeRule.onAllNodesWithContentDescription(context.getString(R.string.remove_collaborator))

    private fun backDispatcher() = composeRule.activity.onBackPressedDispatcher

    private class FakeCollaboratorsRepository : CollaboratorsRepository {
        var lastQuery: String? = null
        private val collaborators = mutableMapOf(
            NOTE_WITH_COLLABORATORS to mutableListOf("ada@example.com", "grace@example.com"),
            NOTE_EMPTY to mutableListOf(),
            NOTE_SINGLE to mutableListOf("solo@example.com"),
        )

        override fun isValidCollaborator(collaborator: String): Boolean = true

        override suspend fun getCollaborators(noteId: String, query: String?): CollaboratorsActionResult {
            lastQuery = query
            val list = collaborators[noteId] ?: return CollaboratorsActionResult.NoteDeleted
            return CollaboratorsActionResult.CollaboratorsList(list.filter { it.contains(query.orEmpty()) })
        }

        override suspend fun addCollaborator(noteId: String, collaborator: String): CollaboratorsActionResult =
            error("unused")

        override suspend fun removeCollaborator(noteId: String, collaborator: String): CollaboratorsActionResult {
            val list = collaborators[noteId] ?: return CollaboratorsActionResult.NoteDeleted
            list.remove(collaborator)
            return CollaboratorsActionResult.CollaboratorsList(list.toList())
        }

        override suspend fun collaboratorsChanged(noteId: String): Flow<Boolean> = emptyFlow()
    }

    private companion object {
        const val NOTE_WITH_COLLABORATORS = "note-with-collaborators"
        const val NOTE_EMPTY = "note-empty"
        const val NOTE_SINGLE = "note-single"
        const val NOTE_DELETED = "note-deleted"
    }
}
