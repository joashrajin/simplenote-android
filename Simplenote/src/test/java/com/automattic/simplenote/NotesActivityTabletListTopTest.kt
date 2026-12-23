package com.automattic.simplenote

import android.os.Looper
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import java.time.Duration
import java.util.Calendar
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The list beside the editor, on a large screen in landscape. The production application runs, as in
 * [NotesActivityTabletResumeSelectionTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletListTopTest {
    private lateinit var controller: ActivityController<NotesActivity>

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aNoteEditedBesideTheListShowsAtItsNewPlaceAtTheTop() {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        repeat(NOTES) { index ->
            val note: Note = application.mBuckets.notes.newObject("top-note$index")
            note.content = "Note $index"
            note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -index - 1) }
            note.modificationDate = note.creationDate
            note.save()
        }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the list shows the notes") { keys().size == NOTES }

        list().onNoteClick(list().mNotesAdapter.currentList[2].item, 2)
        waitUntil("the note is in the pane") { editor()?.text?.toString() == "Note 2" }
        // The screen is full, with notes left below it.
        assertTrue(layoutManager().findLastVisibleItemPosition() < NOTES - 1)

        editor()!!.append(" edited")
        waitUntil("the edited note moves to the top") { keys().first() == "top-note2" }
        repeat(10) { idle() }

        assertEquals(0, layoutManager().findFirstCompletelyVisibleItemPosition())
    }

    private fun list(): NoteListFragment = controller.get().getNoteListFragment()

    private fun keys() = list().mNotesAdapter.currentList.map { it.item.simperiumKey }

    // List rows use the same id as the editor's text.
    private fun editor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>().firstOrNull()?.view?.findViewById(R.id.note_content)

    private fun layoutManager(): LinearLayoutManager =
        list().requireView().findViewById<RecyclerView>(android.R.id.list).layoutManager as LinearLayoutManager

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            idle()
            Thread.sleep(20)
        }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val NOTES = 30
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
