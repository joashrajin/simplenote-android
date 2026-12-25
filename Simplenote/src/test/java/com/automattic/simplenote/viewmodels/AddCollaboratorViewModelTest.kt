package com.automattic.simplenote.viewmodels

import android.content.Context
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.SavedStateHandle
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.SimperiumAccountRepository
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class AddCollaboratorViewModelTest {
    @get:Rule
    val rule = InstantTaskExecutorRule()
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val notesBucket = Mockito.mock(Bucket::class.java) as Bucket<Note>
    private val collaboratorsRepository = SimperiumCollaboratorsRepository(
        notesBucket,
        coroutinesTestRule.testDispatcher
    )
    private val simperium = Mockito.mock(Simperium::class.java)
    private val accountRepository = SimperiumAccountRepository(
        simperium,
        mock(),
        mock(),
        mock(),
        mock(),
        BackgroundWrites(),
        coroutinesTestRule.testDispatcher,
        coroutinesTestRule.testDispatcher,
        Mockito.mock(Context::class.java)
    )
    private val viewModel = AddCollaboratorViewModel(collaboratorsRepository, accountRepository)
    private val tracker = mock<AnalyticsTracker.Tracker>()
    private lateinit var originalAnalyticsEnabled: () -> Boolean

    private val noteId = "key1"
    private val note = Note(noteId).apply {
        content = "Hello World"
        tags = listOf("tag1", "tag2", "name@example.co.jp", "name@test", "あいうえお@example.com")
        bucket = notesBucket
    }

    @Before
    fun setup() {
        whenever(notesBucket.get(any())).thenReturn(note)
        val user = User().apply {
            email = "test@test.com"
            accessToken = "124556"
        }
        whenever(simperium.user).thenReturn(user)
        originalAnalyticsEnabled = AnalyticsTracker.isAnalyticsEnabled
        AnalyticsTracker.isAnalyticsEnabled = { true }
        AnalyticsTracker.registerTracker(tracker)
    }

    @After
    fun tearDown() {
        AnalyticsTracker.unregisterTracker(tracker)
        AnalyticsTracker.isAnalyticsEnabled = originalAnalyticsEnabled
    }

    @Test
    fun addValidCollaboratorShouldTriggerAddedEvent() = runTest {
        viewModel.addCollaborator(noteId, "test@email.com")

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorAdded("test@email.com"), viewModel.event.value)
    }

    @Test
    fun addValidCollaboratorWithSpacesShouldTrimAndTriggerAddedEvent() = runTest {
        viewModel.openDialog(noteId)
        viewModel.onEmailChanged("  alex@example.com  ")
        viewModel.submit()

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorAdded("alex@example.com"), viewModel.event.value)
        assertTrue(note.tags.contains("alex@example.com"))
        assertNull(viewModel.dialogState.value)
        verify(tracker).track(
            AnalyticsTracker.Stat.COLLABORATOR_ADDED,
            AnalyticsTracker.CATEGORY_NOTE,
            "collaborator_added_to_note",
            mapOf("source" to "collaborators")
        )
    }

    @Test
    fun addDuplicateCollaboratorShouldShowInlineErrorAndSkipAnalytics() = runTest {
        viewModel.openDialog(noteId)
        viewModel.onEmailChanged("  NAME@EXAMPLE.CO.JP  ")
        viewModel.submit()

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorAlreadyExists, viewModel.event.value)
        assertEquals(
            AddCollaboratorViewModel.DialogState(
                noteId = noteId,
                email = "  NAME@EXAMPLE.CO.JP  ",
                errorRes = R.string.collaborator_already_exists,
                submitting = false,
            ),
            viewModel.dialogState.value,
        )
        verify(tracker, never()).track(any(), any(), any(), any())
    }

    @Test
    fun addInvalidCollaboratorShouldTriggerInvalidEvent() = runTest {
        viewModel.addCollaborator(noteId, "test@emil")

        assertEquals(AddCollaboratorViewModel.Event.InvalidCollaborator, viewModel.event.value)
    }

    @Test
    fun addValidCollaboratorToNoteInTrashShouldTriggerNoteInTrash() = runTest {
        note.isDeleted = true

        viewModel.addCollaborator(noteId, "test@email.com")

        assertEquals(AddCollaboratorViewModel.Event.NoteInTrash, viewModel.event.value)
    }

    @Test
    fun addValidCollaboratorToNoteDeletedShouldTriggerNoteDeleted() = runTest {
        whenever(notesBucket.get(any())).thenThrow(BucketObjectMissingException())

        viewModel.addCollaborator(noteId, "test@email.com")

        assertEquals(AddCollaboratorViewModel.Event.NoteDeleted, viewModel.event.value)
    }

    @Test
    fun addSameAccountShouldTriggerCollaboratorCurrentUser() = runTest {
        viewModel.addCollaborator(noteId, "test@test.com")

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorCurrentUser, viewModel.event.value)
    }

    @Test
    fun addSameAccountDifferentCaseShouldTriggerCollaboratorCurrentUser() = runTest {
        viewModel.addCollaborator(noteId, "TEST@Test.com")

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorCurrentUser, viewModel.event.value)
    }

    @Test
    fun addSameAccountWithSpacesShouldTriggerCollaboratorCurrentUser() = runTest {
        viewModel.addCollaborator(noteId, "  test@test.com  ")

        assertEquals(AddCollaboratorViewModel.Event.CollaboratorCurrentUser, viewModel.event.value)
    }

    @Test
    fun dialogStateSurvivesSavedStateHandleRestoration() = runTest {
        val savedStateHandle = SavedStateHandle()
        val firstViewModel = AddCollaboratorViewModel(collaboratorsRepository, accountRepository, savedStateHandle)

        firstViewModel.openDialog(noteId)
        firstViewModel.onEmailChanged("name@example.co.jp")
        firstViewModel.submit()

        val restoredViewModel = AddCollaboratorViewModel(collaboratorsRepository, accountRepository, savedStateHandle)
        assertEquals(
            AddCollaboratorViewModel.DialogState(
                noteId = noteId,
                email = "name@example.co.jp",
                errorRes = R.string.collaborator_already_exists,
                submitting = false,
            ),
            restoredViewModel.dialogState.value,
        )
    }

    @Test
    fun closeShouldTriggerEventClose() {
        viewModel.close()

        assertEquals(AddCollaboratorViewModel.Event.Close, viewModel.event.value)
    }
}
