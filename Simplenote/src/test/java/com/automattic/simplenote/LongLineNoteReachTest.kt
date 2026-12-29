package com.automattic.simplenote

import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.widget.NestedScrollView
import com.automattic.simplenote.compose.LongLineNoteTags
import com.automattic.simplenote.utils.LongLines
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is shown of a note that can't be edited can be scrolled to its end, with its buttons, in a small window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongLineNoteReachTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    @Config(qualifiers = "w320dp-h480dp-xhdpi")
    fun allOfItIsReachedOnASmallScreenWithLargeText() = assertAllIsReached()

    @Test
    @Config(qualifiers = "w640dp-h280dp-land-xhdpi")
    fun allOfItIsReachedInLandscapeWithLargeText() = assertAllIsReached()

    private fun assertAllIsReached() {
        RuntimeEnvironment.setFontScale(2f)
        app.open("Title\n" + "x".repeat(LongLines.MAX_RUN_LENGTH + 1))
        compose.waitForIdle()
        app.idle()

        val root = app.pane().requireView()
        val page: NestedScrollView = root.findViewById(R.id.note_editor)
        val notice: View = root.findViewById(R.id.long_line_note)
        val start = compose.onNodeWithTag(LongLineNoteTags.START)

        // Neither the view nor the text in it is cut short.
        val layouts = mutableListOf<TextLayoutResult>()
        start.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertEquals(LongLines.startOf(app.editor().heldText!!).length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue("the text is not taller than the window", layout.size.height > page.height)
        assertTrue("the notice ends before its text", bottom(start) <= top(notice) + notice.height)

        for (label in listOf(R.string.copy, R.string.share)) {
            assertCanBeScrolledTo(page, compose.onNodeWithText(app.application.getString(label)))
        }

        page.scrollTo(0, Int.MAX_VALUE)
        app.idle()
        compose.waitForIdle()
        assertTrue("the end of the text can't be reached", bottom(start) <= top(page) + page.height)
    }

    private fun assertCanBeScrolledTo(page: NestedScrollView, node: SemanticsNodeInteraction) {
        page.scrollTo(0, 0)
        page.scrollTo(0, (bottom(node) - top(page) - page.height).coerceAtLeast(0))
        app.idle()
        compose.waitForIdle()

        val position = node.fetchSemanticsNode().positionInWindow
        assertTrue("above the window", position.y >= top(page))
        assertTrue("below the window", bottom(node) <= top(page) + page.height)
    }

    private fun bottom(node: SemanticsNodeInteraction): Int = node.fetchSemanticsNode().let {
        it.positionInWindow.y.toInt() + it.size.height
    }

    private fun top(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]

    companion object {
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
