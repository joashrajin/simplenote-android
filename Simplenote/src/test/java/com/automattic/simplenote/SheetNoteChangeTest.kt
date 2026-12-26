package com.automattic.simplenote

import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import com.automattic.simplenote.utils.DateTimeUtils
import com.google.android.material.tabs.TabLayout
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Calendar

/**
 * The Info sheet belongs to the note it was opened for: it follows changes of that note, and closes when the editor
 * leaves it, as the History and Share sheets do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SheetNoteChangeTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun aChangeElsewhereKeepsTheSheetOpenAndUpToDate() {
        app.open(TEXT)
        openInfo()

        changeElsewhereAndWait()

        assertInfoShows(words = "3")
    }

    @Test
    fun aChangeHeardOfOnReturnKeepsTheSheetOpenAndUpToDate() {
        app.open(TEXT)
        openInfo()
        app.controller.pause().stop()

        changeElsewhereAndWait()
        app.controller.restart().start().resume()
        app.settle()

        assertInfoShows(words = "3")
    }

    @Test
    fun aSaveMadeHereByAnotherScreenKeepsTheSheetOpenAndUpToDate() {
        app.open(TEXT)
        openInfo()
        app.controller.pause()

        val note = app.notes.get(SyncedEditor.KEY)
        note.content = CHANGED
        note.modificationDate = Calendar.getInstance()
        note.save()
        app.controller.resume()
        app.settle()

        assertInfoShows(words = "3")
    }

    @Test
    fun aRebuiltSheetStaysAndFollowsTheNote() {
        app.open(TEXT)
        openInfo()
        val before = app.screen

        RuntimeEnvironment.setQualifiers("+night")
        app.controller.configurationChange(Configuration(app.application.resources.configuration))
        assertNotSame(before, app.screen)
        app.settle()
        assertInfoShows(words = "2")
        changeElsewhereAndWait()

        assertInfoShows(words = "3")
    }

    // Behind the Preview tab the editor is paused, and on return only the activity reads the note.
    @Test
    fun aChangeHeardOfOnReturnToThePreviewKeepsTheSheetUpToDate() {
        app.open(TEXT)
        app.changeNoteElsewhere({ it.getJSONArray("systemTags").put("markdown") })
        app.waitUntilReceived()
        app.settle()
        app.activity.findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        app.idleFor(Duration.ofSeconds(2))
        openInfo()
        app.controller.pause().stop()

        changeElsewhereAndWait()
        app.controller.restart().start().resume()
        app.settle()

        assertInfoShows(words = "3")
    }

    @Test
    fun aRotationKeepsTheSheet() {
        app.open(TEXT)
        openInfo()

        RuntimeEnvironment.setQualifiers("+land")
        app.controller.configurationChange(Configuration(app.application.resources.configuration))
        app.settle()

        assertInfoShows(words = "2")
    }

    // The editor closes, which would take the sheet's window along either way.
    @Test
    fun aDeleteElsewhereClosesTheEditorAndItsSheet() {
        app.open(TEXT)
        openInfo()

        app.deleteElsewhere()
        app.waitUntilReceived()
        app.settle()

        assertTrue(app.activity.isFinishing)
        assertNull(info())
    }

    // Like History and Share: the editor stays on the note, now in the trash.
    @Test
    fun aTrashElsewhereInOnePaneKeepsTheSheetWithItsNote() {
        app.open(TEXT)
        openInfo()

        app.changeNoteElsewhere({ it.put("deleted", true) })
        app.waitUntilReceived()
        app.settle()

        assertInfoShows(words = "2")
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesAChangeElsewhereKeepsTheSheetOpenAndUpToDate() {
        openInTwoPanes()

        changeElsewhereAndWait()

        assertInfoShows(words = "3")
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesARebuiltSheetStaysAndFollowsTheNote() {
        openInTwoPanes()
        val before = app.screen

        RuntimeEnvironment.setQualifiers("+night")
        app.controller.configurationChange(Configuration(app.application.resources.configuration))
        assertNotSame(before, app.screen)
        app.settle()
        changeElsewhereAndWait()

        assertInfoShows(words = "3")
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesADeleteElsewhereClosesTheSheet() {
        openInTwoPanes()

        app.deleteElsewhere()
        app.waitUntilReceived()
        app.settle()

        app.waitUntil("the pane shows the other note") { app.text() == OTHER }
        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesATrashElsewhereClosesTheSheet() {
        openInTwoPanes()

        app.changeNoteElsewhere({ it.put("deleted", true) })
        app.waitUntilReceived()
        app.settle()

        app.waitUntil("the pane shows the other note") { app.text() == OTHER }
        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesATrashHereClosesTheSheet() {
        openInTwoPanes()

        (app.screen as NotesActivity).trashNote(SyncedEditor.KEY, true)
        app.settle()

        app.waitUntil("the pane shows the other note") { app.text() == OTHER }
        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesAnotherNoteClosesTheSheet() {
        openInTwoPanes()

        app.pane().setNote(OTHER_KEY)
        app.waitUntil("the pane shows the other note") { app.text() == OTHER }
        app.idle()

        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesTheEmptiedPaneClosesTheSheet() {
        openInTwoPanes()

        (app.screen as NotesActivity).showDetailPlaceholder()
        app.idle()

        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun inTwoPanesALogoutClosesTheSheet() {
        openInTwoPanes()

        (app.screen as NotesActivity).startLoginActivity()
        app.idleFor(Duration.ofSeconds(3))
        // The login screen covers the sheet. Back from it, the note list empties the pane.
        app.controller.pause().stop()
        app.controller.restart().start().resume()
        app.waitUntil("the pane is emptied") { app.pane().isPlaceholderVisible() }

        assertNull(info())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aRemovedEditorTakesItsSheetAlong() {
        openInTwoPanes()

        app.screen.supportFragmentManager.beginTransaction().remove(app.pane()).commitNow()
        app.idle()

        assertNull(info())
    }

    private fun openInTwoPanes() {
        app.openList(TEXT, OTHER_KEY to OTHER)
        app.waitUntil("the pane shows the note") {
            app.screen.supportFragmentManager.fragments.any { it is NoteEditorFragment } && app.text() == TEXT
        }
        app.settle()
        openInfo()
    }

    private fun openInfo() {
        app.pane().showInfo()
        app.idle()
        assertNotNull(info())
    }

    private fun info() = app.screen.supportFragmentManager
        .findFragmentByTag(InfoBottomSheetDialog.TAG) as InfoBottomSheetDialog?

    private fun changeElsewhereAndWait() {
        app.changeNoteElsewhere({
            it.put("content", CHANGED)
            it.put("modificationDate", LATER)
        })
        app.waitUntilReceived()
        app.settle()
    }

    private fun assertInfoShows(words: String) {
        val view: View = checkNotNull(info()).requireView()
        assertEquals(words, view.findViewById<TextView>(R.id.count_words).text.toString())
        val note = app.notes.get(SyncedEditor.KEY)
        assertEquals(
            note.content.length.toString(),
            view.findViewById<TextView>(R.id.count_characters).text.toString()
        )
        assertEquals(
            DateTimeUtils.getDateTextString(app.screen, note.modificationDate),
            view.findViewById<TextView>(R.id.date_time_modified).text.toString()
        )
    }

    companion object {
        private const val TEXT = "Some text"
        private const val CHANGED = "Some longer text"
        private const val OTHER = "Another note"
        private const val OTHER_KEY = "other-note"
        private const val LATER = 4_000_000_000L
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
