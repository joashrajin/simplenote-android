package com.automattic.simplenote

import android.content.pm.PackageInfo
import android.view.Menu
import android.view.View
import android.widget.PopupMenu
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

    private fun openInTwoPanes(content: String) {
        app.openList(content)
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
