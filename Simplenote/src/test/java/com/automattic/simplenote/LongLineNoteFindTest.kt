package com.automattic.simplenote

import android.content.pm.PackageInfo
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import androidx.viewpager.widget.ViewPager
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.LongLines
import org.json.JSONArray
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView

/** A note too long to edit can still be searched in Preview, which shows all of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongLineNoteFindTest {
    private val app = SyncedEditor()

    @Before
    fun installWebView() {
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun close() {
        app.close()
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun itIsSearchedInThePreviewTabAndNotInTheEditTab() {
        app.open(NOTE)
        turnMarkdownOn()
        showTab(PREVIEW)

        assertTrue(menu(isPreview = true).findItem(R.id.menu_find_in_note).isEnabled)
        app.pane().openInNoteFind()
        app.idle()
        assertEquals(View.VISIBLE, phoneFindBar().visibility)

        showTab(EDIT)

        assertEquals(View.GONE, phoneFindBar().visibility)
        assertFalse(app.editor().hasFocus())
        assertFalse(menu(isPreview = false).findItem(R.id.menu_find_in_note).isEnabled)
        app.pane().openInNoteFind()
        app.idle()
        assertEquals(View.GONE, phoneFindBar().visibility)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun itIsSearchedInThePreviewBesideTheListAndNotInTheEditor() {
        openInTwoPanes(NOTE)
        app.pane().showMarkdown()
        app.idle()

        assertTrue(menu(isPreview = false).findItem(R.id.menu_find_in_note).isEnabled)
        assertTrue(app.pane().openInNoteFind())
        assertEquals(View.VISIBLE, paneFindBar().visibility)

        app.pane().hideMarkdown()
        app.idle()

        assertEquals(View.GONE, paneFindBar().visibility)
        assertFalse(app.editor().hasFocus())
        assertFalse(menu(isPreview = false).findItem(R.id.menu_find_in_note).isEnabled)
        assertFalse(app.pane().openInNoteFind())
        assertEquals(View.GONE, paneFindBar().visibility)
    }

    @Test
    fun anOpenFindBarClosesWhenTheNoteBecomesTooLongToEdit() {
        app.open("Title\nshort")
        app.pane().openInNoteFind()
        app.idle()
        assertEquals(View.VISIBLE, phoneFindBar().visibility)

        app.changeElsewhere({ NOTE })
        app.waitUntilReceived()
        app.settle()

        assertEquals(View.GONE, phoneFindBar().visibility)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aSearchedNoteKeepsItsMatchesAfterALongLineNoteInPreview() {
        openInTwoPanes(NOTE, OTHER to OTHER_CONTENT)
        showPreview()
        val first = OTHER_CONTENT.indexOf("milk")
        val last = OTHER_CONTENT.lastIndexOf("milk")

        selectOther("1 0 $first 4 1 0 $last 4")

        assertEquals(View.VISIBLE, paneFindBar().visibility)
        assertEquals("1 of 2", matchCount())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aTypedQueryStaysForTheNoteAfterALongLineNoteInPreview() {
        openInTwoPanes(NOTE, OTHER to OTHER_CONTENT)
        showPreview()
        app.pane().openInNoteFind()
        paneFindBar().findViewById<EditText>(R.id.find_query_input).setText("milk")
        app.settle()

        selectOther(null)

        assertEquals(View.VISIBLE, paneFindBar().visibility)
        assertEquals("1 of 2", matchCount())
    }

    private fun showPreview() {
        (app.screen as NotesActivity).setMarkdownShowing(true)
        app.settle()
    }

    private fun selectOther(matchOffsets: String?) {
        (app.screen as NotesActivity).onNoteSelected(OTHER, matchOffsets, false, false)
        app.waitUntil("the pane shows the other note") { app.editor().text.toString() == OTHER_CONTENT }
        app.settle()
    }

    private fun matchCount(): String =
        paneFindBar().findViewById<TextView>(R.id.find_match_count).text.toString()

    private fun openInTwoPanes(content: String, vararg others: Pair<String, String>) {
        app.openList(content, *others)
        app.waitUntil("the pane holds the note") { app.editor().heldText == content }
        turnMarkdownOn()
    }

    private fun turnMarkdownOn() {
        app.changeNoteElsewhere({ it.put("systemTags", JSONArray(listOf(Note.MARKDOWN_TAG))) })
        app.waitUntilReceived()
        app.settle()
    }

    private fun showTab(position: Int) {
        app.screen.findViewById<ViewPager>(R.id.pager).currentItem = position
        app.settle()
    }

    private fun menu(isPreview: Boolean): Menu {
        val menu = PopupMenu(app.screen, app.pane().requireView()).apply { inflate(R.menu.note_editor) }.menu
        app.pane().prepareEditorMenu(menu, isPreview)
        return menu
    }

    private fun phoneFindBar(): View = app.screen.findViewById(R.id.search_match_bar)

    private fun paneFindBar(): View = app.pane().requireView().findViewById(R.id.search_match_bar)

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val EDIT = 0
        private const val OTHER = "other"
        private const val OTHER_CONTENT = "Shopping\nmilk, bread, more milk"
        private const val PREVIEW = 1
        private val NOTE = "Title\n" + "x".repeat(LongLines.MAX_RUN_LENGTH + 1) + "\nlast line"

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
