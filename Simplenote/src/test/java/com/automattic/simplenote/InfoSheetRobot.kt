package com.automattic.simplenote

import androidx.compose.ui.semantics.SemanticsNode
import com.automattic.simplenote.compose.InfoSheetTags

/** The only part of the Info sheet tests that knows how the sheet is built. Rows are addressed by their label. */
class InfoSheetRobot(private val sheet: InfoBottomSheetDialog) {
    val words: String? get() = value(R.string.words)
    val characters: String? get() = value(R.string.characters)
    val created: String? get() = value(R.string.created)
    val modified: String? get() = value(R.string.modified)

    /** Null when the sheet has no sync row. */
    val synced: String? get() = value(R.string.synced)

    /** The rows on the sheet from the top, each as its label and value. */
    fun rows(): List<Pair<String, String>> = tagged(InfoSheetTags.ROW).map { it.sheetTexts()[0] to it.sheetTexts()[1] }

    fun hasReferences(): Boolean {
        val heading = sheet.requireContext().getString(R.string.references)
        return nodes().any { it.isSheetHeading() && it.sheetTexts() == listOf(heading) }
    }

    /** The title and the line under it of each note that links to this one. */
    fun references(): List<Pair<String, String>> =
        tagged(InfoSheetTags.REFERENCE).map { it.sheetTexts()[0] to it.sheetTexts()[1] }

    fun tapReference(title: String) {
        tagged(InfoSheetTags.REFERENCE).single { it.sheetTexts().first() == title }.sheetClick()
    }

    /** What TalkBack reads at each of its stops, from the top. */
    fun stops(): List<List<String>> = nodes().filter { it.sheetTexts().isNotEmpty() }
        .sortedBy { it.positionInRoot.y }
        .map { it.sheetTexts() }

    fun dragUp() = dragSheet(up = true)

    fun dragDown() = dragSheet(up = false)

    /** Whether all of the row with this label is inside the window. */
    fun isOnScreen(label: Int): Boolean {
        val name = sheet.requireContext().getString(label)
        val row = tagged(InfoSheetTags.ROW).single { it.sheetTexts().first() == name }
        val bounds = row.boundsInWindow
        val window = sheet.requireDialog().window!!.decorView
        return bounds.height.toInt() == row.size.height && bounds.bottom <= window.height
    }

    private fun value(label: Int): String? {
        val name = sheet.requireContext().getString(label)
        return rows().singleOrNull { it.first == name }?.second
    }

    private fun tagged(tag: String): List<SemanticsNode> =
        nodes().filter { it.sheetTag() == tag }.sortedBy { it.positionInRoot.y }

    private fun nodes(): List<SemanticsNode> = semanticsNodes(sheet.requireView())
}
