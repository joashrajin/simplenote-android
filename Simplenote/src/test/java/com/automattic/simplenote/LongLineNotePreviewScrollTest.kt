package com.automattic.simplenote

import android.content.Context
import android.content.pm.PackageInfo
import android.view.View
import android.webkit.WebView
import androidx.core.widget.NestedScrollView
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.LongLines
import org.json.JSONArray
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowWebView

/** Beside the list, a change from elsewhere leaves the Preview of a note too long to edit where it was read to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongLineNotePreviewScrollTest {
    private val app = SyncedEditor()

    @After
    fun close() {
        app.close()
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun aChangeThatLeavesTheTextDoesNotScrollThePreviewToTheTop() {
        openWithMarkdown()
        val scroll = showPreview()
        scroll.scrollTo(0, SCROLLED)

        addTag()

        assertEquals(View.VISIBLE, app.pane().requireView().findViewById<View>(R.id.markdown).visibility)
        assertEquals(SCROLLED, scroll.scrollY)
    }

    // The note was shown in the editor first, which keeps no place for it.
    @Test
    fun thePlaceReadToInThePreviewIsSaved() {
        openWithMarkdown()
        val scroll = showPreview()

        scroll.scrollTo(0, SCROLLED)
        app.idle()

        assertEquals(SCROLLED, savedPosition())
        (app.screen as NotesActivity).setMarkdownShowing(false)
        app.settle()
        addTag()
        assertEquals("after the editor was back", SCROLLED, savedPosition())
    }

    private fun openWithMarkdown() {
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        app.openList(NOTE)
        app.waitUntil("the pane holds the note") { app.editor().heldText == NOTE }
        app.changeNoteElsewhere({ it.put("systemTags", JSONArray(listOf(Note.MARKDOWN_TAG))) })
        app.waitUntilReceived()
        app.settle()
    }

    private fun showPreview(): NestedScrollView {
        (app.screen as NotesActivity).setMarkdownShowing(true)
        app.settle()
        val preview = app.pane().requireView().findViewById<WebView>(R.id.markdown)
        shadowOf(preview).webViewClient.onPageFinished(preview, "about:blank")
        app.settle()
        val scroll = app.pane().requireView().findViewById<NestedScrollView>(R.id.note_editor)
        app.waitUntil("the page can scroll") {
            app.idle()
            scroll.getChildAt(0).height > scroll.height + SCROLLED
        }
        return scroll
    }

    private fun addTag() {
        app.changeNoteElsewhere({ it.put("tags", JSONArray(listOf("work"))) })
        app.waitUntilReceived()
        app.settle()
        assertEquals(listOf("work"), app.notes.get(SyncedEditor.KEY).tags)
    }

    private fun savedPosition(): Int = app.application
        .getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)
        .getInt(SyncedEditor.KEY, 0)

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val SCROLLED = 100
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
