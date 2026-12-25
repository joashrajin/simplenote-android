package com.automattic.simplenote

import android.os.Looper
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
import org.robolectric.fakes.RoboMenuItem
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

    // Whether reads find nothing, as one made before a new note is stored does in an empty list.
    @Volatile private var readsNothing = false

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        // Pinned, so that a new note is not the first of the list.
        save("which-first", 1, isPinned = true)
        save("which-second", 2)
        save("which-trash-one", 3, isDeleted = true)
        save("which-trash-two", 4, isDeleted = true)
        application.mBuckets.tags.newObject(TagUtils.hashTag(EMPTY_TAG)).apply { name = EMPTY_TAG }.save()
        // As under a finger, where a view that lets go of the focus hands it to a text field, not to a button.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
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
                return if (readsNothing) NoteQueryResult.InvalidQuery else repository.search(request)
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

    @Test
    fun aNoteStartedWhileTheListIsReadKeepsWhatIsTypedAfterTheListComes() {
        openTrash()
        val reading = holdReads()
        pick(TagsAdapter.ALL_NOTES_ID)
        waitUntil("the read starts") { reads.size == 1 }
        val added = tapNewNote()
        type("zzz")
        release(reading)
        waitUntil("the live notes show") { "which-first" in listKeys() }
        settle()
        type(" more")

        assertStored(added to "zzz more", "which-first" to "Text of which-first")
        assertEquals(added, paneKey())
    }

    @Test
    fun aNoteStartedWhileAnEmptyListIsReadIsNotCoveredWhenItComes() {
        readsNothing = true
        val reading = holdReads()
        pickEmptyTag()
        waitUntil("the read starts") { reads.size == 1 }
        val added = tapNewNote()
        type("zzz")
        release(reading)
        waitUntil("the empty list shows") { listKeys().isEmpty() }
        settle()
        type(" more")

        assertStored(added to "zzz more")
        assertEquals(added, paneKey())
    }

    @Test
    fun anEmptyListThatComesAfterTheNoteWasTouchedLeavesItInThePane() {
        val reading = holdReads()
        pickEmptyTag()
        waitUntil("the read starts") { reads.size == 1 }
        touch(content())
        release(reading)
        waitUntil("the empty list shows") { listKeys().isEmpty() }
        settle()

        assertEquals("which-first", paneKey())
    }

    @Test
    fun typingOnInTheOpenNoteWhileTheListIsReadKeepsItInThePane() {
        val reading = holdReads()
        type(" before")
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        type(" during")
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()
        type(" after")

        assertStored(
            "which-first" to "Text of which-first before during after",
            "which-trash-one" to "Text of which-trash-one",
        )
        assertEquals("which-first", paneKey())
    }

    @Test
    fun aTouchOnTheOpenNoteWhileTheListIsReadKeepsItInThePane() {
        val reading = holdReads()
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        touch(content())
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()

        assertEquals("which-first", paneKey())
    }

    @Test
    fun aRowTappedWhileTheListIsReadStaysInThePane() {
        val reading = holdReads()
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        rows().findViewHolderForAdapterPosition(1)!!.itemView.performClick()
        waitUntil("the tapped note opens") { paneKey() == "which-second" }
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()

        assertEquals("which-second", paneKey())
    }

    @Test
    fun theNotesInformationOpenedWhileTheListIsReadStaysWithItsNote() {
        val reading = holdReads()
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        pane().handleEditorMenuItemSelected(RoboMenuItem(R.id.menu_info))
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()

        assertEquals("which-first", paneKey())
    }

    @Test
    fun aPickStillOpensItsFirstNoteAfterTypingBeforeItAndATouchOnTheList() {
        val reading = holdReads()
        type(" before")
        pickTrash()
        waitUntil("the read starts") { reads.size == 1 }
        touch(rows())
        release(reading)

        assertTrashIsOpen()
    }

    // Android 8.1 and older give a hidden view's focus to the first field, here the note beside the list.
    @Test
    @Config(sdk = [27])
    fun theNoteTappedWhileTheListLoadsKeepsTheKeyboard() {
        val reading = loadTrashWithTheListFocused()
        tapNote()
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()

        assertTrue(content().isFocused)
    }

    @Test
    @Config(sdk = [27])
    fun whatIsTypedInTheNoteWhileTheListLoadsAndAfterStaysInIt() {
        val reading = loadTrashWithTheListFocused()
        tapNote()
        keys(" during")
        release(reading)
        waitUntil("the trash shows") { listKeys() == TRASHED }
        settle()
        keys(" after")

        assertStored("which-first" to "Text of which-first during after")
    }

    @Test
    @Config(sdk = [27])
    fun aNewNoteStartedWhileTheListLoadsKeepsTheKeyboard() {
        openTrash()
        rows().requestFocus()
        val reading = holdReads()
        pick(TagsAdapter.ALL_NOTES_ID)
        waitUntil("the loading text shows") { loading().isShown }
        val added = tapNewNote()
        keys("zzz")
        release(reading)
        waitUntil("the live notes show") { "which-first" in listKeys() }
        settle()
        keys(" more")

        assertStored(added to "zzz more")
    }

    @Test
    @Config(sdk = [27])
    fun anUntouchedListHasTheFocusAgainAndTheNoteNeverHadIt() {
        var noteHadFocus = false
        val reading = loadTrashWithTheListFocused {
            content().viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
                noteHadFocus = noteHadFocus || focused === content()
            }
        }
        assertTrue(loading().isFocused)
        release(reading)
        assertTrashIsOpen()

        assertTrue(rows().hasFocus())
        assertFalse(noteHadFocus)
        assertEquals(View.GONE, loading().visibility)
    }

    @Test
    @Config(sdk = [27])
    fun theSearchBoxFocusedWhileTheListLoadsKeepsTheFocus() {
        val reading = loadTrashWithTheListFocused()
        ReflectionHelpers.getField<MenuItem>(controller.get(), "mSearchMenuItem").expandActionView()
        val box = ReflectionHelpers.getField<SearchView>(controller.get(), "mSearchView")
        box.requestFocus()
        waitUntil("the search box has the focus") { box.hasFocus() }
        release(reading)
        settle()

        assertTrue(box.hasFocus())
    }

    private fun loadTrashWithTheListFocused(watch: () -> Unit = {}): CompletableDeferred<Unit> {
        assertTrue(rows().requestFocus())
        watch()
        val reading = holdReads()
        pickTrash()
        waitUntil("the loading text shows") { loading().isShown }
        return reading
    }

    // A tap gives the field the focus only if it doesn't have it already.
    private fun tapNote() {
        touch(content())
        content().requestFocus()
    }

    // As the keyboard does: into whatever has the focus, which no tap or request moves first.
    private fun keys(text: String) {
        // Not Activity.getCurrentFocus, which Robolectric does not fill.
        val focused = content().rootView.findFocus()
        assertSame("the keyboard's field", content(), focused)
        content().text.append(text)
    }

    private fun loading(): View = list().requireView().findViewById(R.id.list_loading)

    private fun openTrash() {
        pickTrash()
        assertTrashIsOpen()
        reads.clear()
    }

    private fun holdReads() = CompletableDeferred<Unit>().also { gate = it }

    private fun release(reading: CompletableDeferred<Unit>) {
        gate = null
        reading.complete(Unit)
    }

    private fun pick(id: Int) {
        ReflectionHelpers.getField<Menu>(controller.get(), "mNavigationMenu").performIdentifierAction(id, 0)
    }

    private fun pickEmptyTag() {
        val menu = ReflectionHelpers.getField<Menu>(controller.get(), "mNavigationMenu")
        fun item() = (0 until menu.size()).map(menu::getItem).firstOrNull { it.title.toString() == EMPTY_TAG }
        waitUntil("the drawer shows the tag") { item() != null }
        menu.performIdentifierAction(item()!!.itemId, 0)
    }

    // Returns the key of the note it starts, once the pane shows it.
    private fun tapNewNote(): String {
        val before = paneKey()
        list().requireView().findViewById<View>(R.id.fab_button).performClick()
        waitUntil("the pane shows a new note") { paneKey() != before && paneKey() != null && content().hasFocus() }
        return paneKey()!!
    }

    private fun content(): EditText = pane().requireView().findViewById(R.id.note_content)

    private fun rows(): RecyclerView = ReflectionHelpers.getField(list(), "list")

    // As the keyboard does: into whatever note the field shows by now.
    private fun type(text: String) {
        content().requestFocus()
        content().text.append(text)
    }

    private fun touch(view: View) {
        val at = IntArray(2).also(view::getLocationInWindow)
        val time = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL).forEach { action ->
            val event = MotionEvent.obtain(time, time, action, at[0] + view.width / 2f, at[1] + view.height / 2f, 0)
            controller.get().dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun assertStored(vararg expected: Pair<String, String>) {
        fun stored() = expected.map { (key, _) -> key to application.mBuckets.notes.get(key).content }
        val deadline = System.currentTimeMillis() + 5_000
        while (stored() != expected.toList() && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(20)
        }
        assertEquals(expected.toList(), stored())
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

    private fun save(key: String, minutesAgo: Int, isDeleted: Boolean = false, isPinned: Boolean = false) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = "Text of $key"
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.isDeleted = isDeleted
        note.isPinned = isPinned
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

    private fun settle() = RobolectricTestSync.settle(Duration.ofSeconds(4))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            idle()
            Thread.sleep(2)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    companion object {
        private val LIVE = listOf("which-first", "which-second")
        private val TRASHED = listOf("which-trash-one", "which-trash-two")
        private const val EMPTY_TAG = "nothing"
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
