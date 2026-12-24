package com.automattic.simplenote

import android.os.Looper
import android.view.Menu
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList

/** With two panes, a list picked in the drawer opens its first note, also when something refreshes it first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletPickedListTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>

    @Volatile private var gate: CompletableDeferred<Unit>? = null
    private val reads = CopyOnWriteArrayList<NoteSearchRequest>()

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        save("which-first", 1)
        save("which-second", 2)
        save("which-trash-one", 3, isDeleted = true)
        save("which-trash-two", 4, isDeleted = true)
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the list and pane show") { listKeys() == LIVE && paneKey() == "which-first" && activatedKey() == "which-first" }
        settle()
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(list(), "mViewModel")
        val repository: NotesRepository = ReflectionHelpers.getField(viewModel, "notesRepository")
        ReflectionHelpers.setField(viewModel, "notesRepository", object : NotesRepository by repository {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                reads += request
                // As a slow query, which can't be interrupted.
                withContext(NonCancellable) { gate?.await() }
                return repository.search(request)
            }
        })
    }

    @After
    fun closeNotes() {
        gate?.complete(Unit)
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aPickOpensTheFirstNoteThoughTheOpenNoteIsSavedWhileTheListIsRead() {
        val editor = pane().requireView().findViewById<EditText>(R.id.note_content)
        editor.append(" typed")
        val reading = CompletableDeferred<Unit>().also { gate = it }
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        val before = refreshSequence()
        waitUntil("the autosave refreshes the list") { refreshSequence() > before }
        gate = null
        reading.complete(Unit)
        assertTrashIsOpen()
    }

    private fun assertTrashIsOpen() {
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()
        assertEquals("which-trash-one" to "which-trash-one", activatedKey() to paneKey())
    }

    private fun pickTrash() {
        ReflectionHelpers.getField<Menu>(controller.get(), "mNavigationMenu")
            .performIdentifierAction(TagsAdapter.TRASH_ID, 0)
    }

    private fun save(key: String, minutesAgo: Int, isDeleted: Boolean = false) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = "Text of $key"
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.isDeleted = isDeleted
        note.save()
    }

    private fun list(): NoteListFragment = controller.get().getNoteListFragment()

    private fun listKeys(): List<String> = list().mNotesAdapter.currentList.map { it.item.simperiumKey }

    private fun activatedKey(): String? =
        list().mNotesAdapter.currentList.singleOrNull { it.isActivated }?.item?.simperiumKey

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    private fun refreshSequence(): Long = ReflectionHelpers.getField(
        ReflectionHelpers.getField<NoteListViewModel>(list(), "mViewModel"), "refreshSequence",
    )

    private fun settle() = repeat(40) { idle(); Thread.sleep(20) }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            idle()
            Thread.sleep(20)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    companion object {
        private val LIVE = listOf("which-first", "which-second")
        private val TRASHED = listOf("which-trash-one", "which-trash-two")
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
