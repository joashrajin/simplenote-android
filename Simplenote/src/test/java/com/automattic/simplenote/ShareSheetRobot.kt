package com.automattic.simplenote

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.automattic.simplenote.compose.ShareSheetTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.math.roundToInt

/** What can be tapped on the share sheet. */
enum class ShareRow { COPY_LINK, OPEN_LINK, COLLABORATE, PUBLISH, UNPUBLISH, WORDPRESS, OTHER }

/** The only part of the share sheet tests that knows how the sheet is built. */
class ShareSheetRobot(private val sheet: ShareBottomSheetDialog) {
    /** Null when the sheet shows no published link. */
    val publishedUrl: String?
        get() = nodeOrNull(ShareSheetTags.URL)?.sheetTexts()?.single()

    fun isShown(row: ShareRow): Boolean = nodeOrNull(tag(row)) != null

    /** The rows on the sheet, in the order they are read. */
    fun rows(): List<ShareRow> = ShareRow.values().filter(::isShown)
        .sortedWith(compareBy({ node(it).positionInRoot.y }, { node(it).positionInRoot.x }))

    fun tap(row: ShareRow) {
        assertTrue("$row is not on the sheet", isShown(row))
        node(row).sheetClick()
    }

    fun top(row: ShareRow): Int = node(row).positionInWindow.y.roundToInt()

    fun isButton(row: ShareRow): Boolean = node(row).config.getOrNull(SemanticsProperties.Role) == Role.Button

    /** The headings TalkBack can jump between. */
    fun headings(): List<String> = nodes().filter { it.isSheetHeading() }.flatMap { it.sheetTexts() }

    /** What TalkBack calls a row that has no text on it. */
    fun description(row: ShareRow): String? =
        node(row).config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    /** Scrolls to the row and checks that all of it, with all of its label, is on screen. */
    fun assertReachable(row: ShareRow) {
        assertTrue("$row is not on the sheet", isShown(row))
        scrollTo(row)

        val node = node(row)
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { textLayout ->
            val layouts = mutableListOf<TextLayoutResult>()
            textLayout(layouts)
            layouts.forEach { layout ->
                val isEllipsized = (0 until layout.lineCount).any(layout::isLineEllipsized)
                assertFalse("$row has its label cut", layout.didOverflowHeight || isEllipsized)
            }
        }
        val visible = node.boundsInWindow
        assertEquals("$row is cut off", node.size.height, visible.height.roundToInt())
        assertTrue("$row ends below the window", visible.bottom <= sheet.requireDialog().window!!.decorView.height)
    }

    fun dragUp() = dragSheet(up = true)

    fun dragDown() = dragSheet(up = false)

    private fun scrollTo(row: ShareRow) {
        val scroller = nodes().single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        val below = node(row).positionInWindow.y + node(row).size.height - scroller.boundsInWindow.bottom
        val above = node(row).positionInWindow.y - scroller.boundsInWindow.top
        val distance = if (below > 0) below else minOf(above, 0f)
        scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, distance)
        // The scroll is animated
        repeat(10) { idleSheet() }
    }

    private fun tag(row: ShareRow): String = when (row) {
        ShareRow.COPY_LINK -> ShareSheetTags.COPY_LINK
        ShareRow.OPEN_LINK -> ShareSheetTags.OPEN_LINK
        ShareRow.COLLABORATE -> ShareSheetTags.COLLABORATE
        ShareRow.PUBLISH -> ShareSheetTags.PUBLISH
        ShareRow.UNPUBLISH -> ShareSheetTags.UNPUBLISH
        ShareRow.WORDPRESS -> ShareSheetTags.WORDPRESS
        ShareRow.OTHER -> ShareSheetTags.OTHER
    }

    private fun node(row: ShareRow): SemanticsNode = checkNotNull(nodeOrNull(tag(row))) { "No $row" }

    private fun nodeOrNull(tag: String): SemanticsNode? = nodes().singleOrNull { it.sheetTag() == tag }

    private fun nodes(): List<SemanticsNode> = semanticsNodes(sheet.requireDialog().window!!.decorView)
}
