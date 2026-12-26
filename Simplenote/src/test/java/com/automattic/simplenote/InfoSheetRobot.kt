package com.automattic.simplenote

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.robolectric.Shadows.shadowOf

/** The only part of the Info sheet tests that knows how the sheet is built. Rows are addressed by their label. */
class InfoSheetRobot(private val sheet: InfoBottomSheetDialog) {
    val words: String? get() = value(R.string.words)
    val characters: String? get() = value(R.string.characters)
    val created: String? get() = value(R.string.created)
    val modified: String? get() = value(R.string.modified)

    /** Null when the sheet has no sync row. */
    val synced: String? get() = value(R.string.synced)

    /** The rows on the sheet from the top, each as its label and value. */
    fun rows(): List<Pair<String, String>> {
        idle()
        return VALUES.map { view(it) as TextView }
            .filter { (it.parent as View).visibility == View.VISIBLE }
            .map { ((it.parent as ViewGroup).getChildAt(0) as TextView).text.toString() to it.text.toString() }
    }

    fun hasReferences(): Boolean {
        idle()
        return view(R.id.references_layout).visibility == View.VISIBLE
    }

    /** The title and the line under it of each note that links to this one. */
    fun references(): List<Pair<String, String>> {
        if (!hasReferences()) {
            return emptyList()
        }
        return referenceViews().map {
            val title = it.findViewById<TextView>(R.id.reference_title).text.toString()
            title to it.findViewById<TextView>(R.id.reference_subtitle).text.toString()
        }
    }

    fun tapReference(title: String) {
        val row = referenceViews().single {
            it.findViewById<TextView>(R.id.reference_title).text.toString() == title
        }
        row.performClick()
        idle()
    }

    private fun value(label: Int): String? {
        val name = sheet.requireContext().getString(label)
        return rows().singleOrNull { it.first == name }?.second
    }

    private fun referenceViews(): List<View> {
        idle()
        val list = view(R.id.references) as RecyclerView
        if (list.isLayoutRequested) {
            list.measure(
                View.MeasureSpec.makeMeasureSpec(LIST_SIZE, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(LIST_SIZE, View.MeasureSpec.AT_MOST),
            )
            list.layout(0, 0, LIST_SIZE, LIST_SIZE)
        }
        return (0 until list.childCount).map(list::getChildAt)
    }

    private fun view(id: Int): View = sheet.requireView().findViewById(id)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val LIST_SIZE = 1000

        val VALUES = listOf(
            R.id.date_time_synced,
            R.id.date_time_modified,
            R.id.date_time_created,
            R.id.count_words,
            R.id.count_characters,
        )
    }
}
