package com.automattic.simplenote

import android.view.View
import android.widget.EditText
import com.automattic.simplenote.utils.LongLines
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The editor of a note with a line too long to lay out is out of sight, and must not take the focus: what is typed
 * in it would be lost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongLineNoteFocusTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun aRunPastedOverTheLimitLeavesNoFocusOnceTheEditorIsRebuilt() {
        app.open("Title\nshort")
        app.type("\n$LONG_RUN")
        assertTrue(app.editor().hasFocus())

        app.controller.recreate()
        val expected = "Title\nshort\n$LONG_RUN"
        app.waitUntil("the rebuilt editor holds the note") { app.editor().heldText == expected }
        app.settle()

        assertTakesNoFocus()
        assertEquals(expected, app.serverContent())
    }

    @Test
    fun aCallForTheEditorsFocusGetsNone() {
        app.open(NOTE)

        // As closing the find bar does.
        app.pane().focusEditorContent()
        app.idle()

        assertTakesNoFocus()
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aCallForTheEditorsFocusInTwoPanesGetsNone() {
        app.openList(NOTE)
        app.waitUntil("the pane holds the note") { app.editor().heldText == NOTE }
        app.settle()

        app.pane().focusEditorContent()
        app.idle()

        assertTakesNoFocus()
    }

    @Test
    fun tabFromTheTagFieldDoesNotReachTheEditor() {
        app.open(NOTE)
        val tagInput = app.pane().requireView().findViewById<EditText>(R.id.tag_input)
        assertTrue(tagInput.requestFocus())

        // As the Tab key does.
        val next = tagInput.focusSearch(View.FOCUS_FORWARD)
        next?.requestFocus(View.FOCUS_FORWARD)

        assertNotSame(app.editor(), next)
        assertFalse(app.editor().hasFocus())
    }

    @Test
    fun anOrdinaryNoteAfterwardsTakesFocusAndTyping() {
        app.open(NOTE)

        app.changeElsewhere({ "Title\nshort" })
        app.waitUntilReceived()
        app.settle()

        assertTrue(app.editor().requestFocus())
        app.type(" more")
        app.settle()

        assertEquals("Title\nshort more", app.serverContent())
    }

    private fun assertTakesNoFocus() {
        assertFalse("the hidden editor has the focus", app.editor().hasFocus())
        assertFalse("the hidden editor takes the focus", app.editor().requestFocus())
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private val LONG_RUN = "x".repeat(LongLines.MAX_RUN_LENGTH + 1)
        private val NOTE = "Title\n$LONG_RUN\nlast line"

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
