package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteListPerformanceTest {
    private lateinit var themedContext: Context
    private lateinit var parent: FrameLayout

    private val noOpListener = object : NoteListAdapter.Listener {
        override fun onNoteClick(item: NoteListItem, position: Int) = Unit
        override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean = false
        override fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int) = Unit
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        themedContext = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Application>(),
            R.style.Theme_Simplestyle,
        )
        parent = FrameLayout(themedContext)
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun nonSearchBindSkipsDateFormattingAcross1000Notes() {
        val adapter = NoteListAdapter(themedContext, noOpListener)
        val config = defaultConfig(isSearching = false)
        val rows = (0 until 1_000).map { index ->
            NoteListRow(
                NoteListItem(
                    simperiumKey = "n$index",
                    title = "Note $index",
                    contentPreview = "Preview $index",
                    creationDateMillis = 1_700_000_000_000L + index,
                    modificationDateMillis = 1_700_000_000_000L + index,
                ),
                config,
                isActivated = false,
            )
        }
        adapter.submitList(rows)
        idle()
        val holder = adapter.onCreateViewHolder(parent, 0)
        // Seed stale text on recycled ViewHolder to prove bind clears it.
        holder.itemView.findViewById<TextView>(R.id.note_date).text = "01/01/2020"

        Mockito.mockStatic(DateTimeUtils::class.java).use { mockedDateUtils ->
            for (i in 0 until 1_000) {
                adapter.onBindViewHolder(holder, i)
            }
            mockedDateUtils.verifyNoInteractions()
        }

        val dateView = holder.itemView.findViewById<TextView>(R.id.note_date)
        assertEquals(View.GONE, dateView.visibility)
        assertEquals("", dateView.text.toString())
    }

    @Test
    fun searchSnippetBindSkipsTitleChecklistSpansAcross1000Notes() {
        val adapter = NoteListAdapter(themedContext, noOpListener)
        val config = defaultConfig(isSearching = true, searchSnapshot = "needle")
        val rows = (0 until 1_000).map { index ->
            NoteListRow(
                NoteListItem(
                    simperiumKey = "s$index",
                    title = "- [ ] Checklist title $index",
                    contentPreview = "Plain preview $index",
                    matchedTitle = "Find <match>needle</match> $index",
                    matchedContent = "Body with <match>needle</match> $index",
                    matchOffsets = "0 0 5 6",
                    hasMatchColumns = true,
                ),
                config,
                isActivated = false,
            )
        }
        adapter.submitList(rows)
        idle()
        val holder = adapter.onCreateViewHolder(parent, 0)

        val formattedTexts = mutableListOf<String>()
        Mockito.mockStatic(ChecklistUtils::class.java, Mockito.CALLS_REAL_METHODS).use { mockedChecklist ->
            mockedChecklist.`when`<SpannableStringBuilder> {
                ChecklistUtils.addChecklistSpansForRegexAndColor(any(), any(), any(), any(), any())
            }.thenAnswer { invocation ->
                formattedTexts.add(invocation.getArgument<SpannableStringBuilder>(1).toString())
                invocation.callRealMethod()
            }

            for (i in 0 until 1_000) {
                adapter.onBindViewHolder(holder, i)
            }
        }
        assertTrue(
            "ChecklistUtils must not be called on raw item.title in search snippet mode",
            formattedTexts.none { it.startsWith("- [ ] Checklist title") },
        )
        assertEquals(2_000, formattedTexts.size)

        val titleSpanned = holder.itemView.findViewById<TextView>(R.id.note_title).text as Spanned
        val contentSpanned = holder.itemView.findViewById<TextView>(R.id.note_content).text as Spanned
        assertEquals("Find needle 999", titleSpanned.toString())
        assertEquals("Body with needle 999", contentSpanned.toString())
        assertEquals(1, titleSpanned.getSpans(0, titleSpanned.length, ForegroundColorSpan::class.java).size)
        assertEquals(1, titleSpanned.getSpans(0, titleSpanned.length, BackgroundColorSpan::class.java).size)
        assertEquals(1, contentSpanned.getSpans(0, contentSpanned.length, ForegroundColorSpan::class.java).size)
        assertEquals(1, contentSpanned.getSpans(0, contentSpanned.length, BackgroundColorSpan::class.java).size)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun defaultConfig(isSearching: Boolean, searchSnapshot: String? = null) = NoteListDisplayConfig(
        isSearching = isSearching,
        searchSnapshot = searchSnapshot,
        isCondensed = false,
        titleFontSize = 16,
        previewFontSize = 14,
        sortOrder = PrefUtils.DATE_MODIFIED_DESCENDING,
    )
}
