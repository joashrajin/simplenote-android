package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SearchSnippetFormatter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteListRowAccessibilityTest {
    private lateinit var context: ContextThemeWrapper
    private lateinit var parent: FrameLayout
    private lateinit var adapter: NoteListAdapter

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        parent = FrameLayout(context)
        adapter = NoteListAdapter(
            context,
            object : NoteListAdapter.Listener {
                override fun onNoteClick(item: NoteListItem, position: Int) = Unit
                override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean = false
                override fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int) = Unit
            },
            SearchSnippetFormatter.SpanFactory { emptyArray() },
        )
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun statusIconsUseTheirOwnLabels() {
        val row = LayoutInflater.from(context).inflate(R.layout.note_list_row, null)
        val pinned = row.findViewById<ImageView>(R.id.note_pinned)
        val published = row.findViewById<ImageView>(R.id.note_published)
        val pendingSync = row.findViewById<ImageView>(R.id.note_pending_sync)

        assertEquals(context.getString(R.string.pinned), pinned.contentDescription)
        assertEquals(context.getString(R.string.published), published.contentDescription)
        assertEquals(context.getString(R.string.note_pending_sync), pendingSync.contentDescription)
    }

    @Test
    fun multiSelectRowExposesCheckableStateAndUpdatesViaPayloadActivated() {
        val item = NoteListItem(simperiumKey = "n1", title = "Groceries", contentPreview = "Milk")
        val unselected = NoteListRow(
            item = item,
            displayConfig = defaultConfig(),
            isActivated = false,
            isInMultiSelectMode = true,
            isSelected = false,
            isTwoPaneActive = false,
        )
        val selected = unselected.copy(isActivated = true, isSelected = true)

        assertEquals(
            NoteListAdapter.PAYLOAD_ACTIVATED,
            NoteListAdapter.DIFF_CALLBACK.getChangePayload(unselected, selected),
        )

        val holder = bindSingleRow(unselected)
        val unselectedNode = nodeInfoFor(holder.itemView)
        assertTrue(unselectedNode.isCheckable)
        assertFalse(unselectedNode.isChecked)
        assertNull(unselectedNode.stateDescription)

        adapter.submitList(listOf(selected))
        shadowOf(Looper.getMainLooper()).idle()
        adapter.onBindViewHolder(holder, 0, mutableListOf(NoteListAdapter.PAYLOAD_ACTIVATED))

        val selectedNode = nodeInfoFor(holder.itemView)
        assertTrue(holder.itemView.isActivated)
        assertTrue(selectedNode.isCheckable)
        assertTrue(selectedNode.isChecked)
        assertNull(selectedNode.stateDescription)
    }

    @Test
    fun twoPaneActiveRowExposesOpenStateDescriptionWithoutCheckableSemantics() {
        val item = NoteListItem(simperiumKey = "n1", title = "Meeting Notes", contentPreview = "Agenda")
        val inactive = NoteListRow(
            item = item,
            displayConfig = defaultConfig(),
            isActivated = false,
            isInMultiSelectMode = false,
            isSelected = false,
            isTwoPaneActive = false,
        )
        val active = inactive.copy(isActivated = true, isTwoPaneActive = true)

        assertEquals(
            NoteListAdapter.PAYLOAD_ACTIVATED,
            NoteListAdapter.DIFF_CALLBACK.getChangePayload(inactive, active),
        )

        val holder = bindSingleRow(inactive)
        val inactiveNode = nodeInfoFor(holder.itemView)
        assertFalse(inactiveNode.isCheckable)
        assertFalse(inactiveNode.isChecked)
        assertNull(inactiveNode.stateDescription)

        adapter.submitList(listOf(active))
        shadowOf(Looper.getMainLooper()).idle()
        adapter.onBindViewHolder(holder, 0, mutableListOf(NoteListAdapter.PAYLOAD_ACTIVATED))

        val activeNode = nodeInfoFor(holder.itemView)
        assertTrue(holder.itemView.isActivated)
        assertFalse(activeNode.isCheckable)
        assertFalse(activeNode.isChecked)
        assertEquals(context.getString(R.string.note_row_state_open), activeNode.stateDescription?.toString())
    }

    @Test
    fun rowContentDescriptionOrdersTitlePreviewAndVisibleStatusLabels() {
        val item = NoteListItem(
            simperiumKey = "n1",
            title = "Packing List",
            contentPreview = "- [x] Passport - [ ] Charger",
            isPinned = true,
            isPublished = true,
            hasCollaborators = true,
        )
        val row = NoteListRow(
            item = item,
            displayConfig = defaultConfig(isSearching = false),
            isActivated = false,
            isPendingSync = true,
        )

        val holder = bindSingleRow(row)
        val expected = listOf(
            "Packing List",
            "Checked Passport Unchecked Charger",
            context.getString(R.string.pinned),
            context.getString(R.string.published),
            context.getString(R.string.note_shared),
            context.getString(R.string.note_pending_sync),
        ).reduce { acc, part ->
            context.getString(R.string.note_row_accessibility_join, acc, part)
        }

        assertEquals(expected, holder.itemView.contentDescription?.toString())
    }

    @Test
    fun searchRowContentDescriptionOrdersTitleSnippetChecklistStatesAndDate() {
        val modifiedMillis = Calendar.getInstance().apply {
            set(2026, Calendar.APRIL, 15, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val expectedDate = DateTimeUtils.getDateTextNumeric(
            Calendar.getInstance().apply { timeInMillis = modifiedMillis },
        )
        val item = NoteListItem(
            simperiumKey = "s1",
            title = "- [x] Sprint",
            contentPreview = "- [ ] Demo",
            matchedTitle = "- [x] <match>Sprint</match>",
            matchedContent = "- [ ] <match>Demo</match>",
            hasMatchColumns = true,
            modificationDateMillis = modifiedMillis,
        )
        val row = NoteListRow(
            item = item,
            displayConfig = defaultConfig(
                isSearching = true,
                searchSnapshot = "Sprint",
                sortOrder = PrefUtils.DATE_MODIFIED_DESCENDING,
            ),
            isActivated = false,
        )

        val holder = bindSingleRow(row)
        val expected = listOf(
            "Checked Sprint",
            "Unchecked Demo",
            expectedDate,
        ).reduce { acc, part ->
            context.getString(R.string.note_row_accessibility_join, acc, part)
        }

        assertEquals(expected, holder.itemView.contentDescription?.toString())
    }

    @Test
    fun checklistToSpokenTextHandlesCheckableSpansRawMarkdownAndSearchSnippets() {
        val spanned = ChecklistUtils.addChecklistSpansForRegexAndColor(
            context,
            SpannableStringBuilder("- [x] Buy milk\n- [ ] Walk dog"),
            ChecklistUtils.CHECKLIST_REGEX,
            R.color.text_title_disabled,
            true,
        )
        assertEquals("Checked Buy milk\nUnchecked Walk dog", ChecklistUtils.toSpokenText(context, spanned))

        val raw = "- [X] Done\n- [ ] Todo"
        assertEquals("Checked Done\nUnchecked Todo", ChecklistUtils.toSpokenText(context, raw))

        val snippet = SearchSnippetFormatter.formatString(
            context,
            "- [x] <match>Alpha</match>\n- [ ] Beta",
            SearchSnippetFormatter.SpanFactory { emptyArray() },
            R.color.text_title_disabled,
        )
        assertEquals("Checked Alpha Unchecked Beta", ChecklistUtils.toSpokenText(context, snippet))
    }

    @Test
    fun selectionChangesOnABoundRowSendAStateChangeEvent() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val changeTypes = mutableListOf<Int>()
        parent = object : FrameLayout(context) {
            override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                    changeTypes.add(event.contentChangeTypes)
                }
                return false
            }
        }
        activity.setContentView(parent)
        val unselected = NoteListRow(
            item = NoteListItem(simperiumKey = "n1", title = "Groceries", contentPreview = "Milk"),
            displayConfig = defaultConfig(),
            isActivated = false,
            isInMultiSelectMode = true,
        )
        val selected = unselected.copy(isActivated = true, isSelected = true)
        val holder = bindSingleRow(unselected)
        parent.addView(holder.itemView)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        fun rebind(row: NoteListRow): List<Int> {
            adapter.submitList(listOf(row))
            shadowOf(Looper.getMainLooper()).idle()
            changeTypes.clear()
            adapter.onBindViewHolder(holder, 0, mutableListOf(NoteListAdapter.PAYLOAD_ACTIVATED))
            // Content change events are held back and sent together.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            return changeTypes.toList()
        }

        val stateChange = listOf(AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION)
        assertEquals(stateChange, rebind(selected))
        assertEquals(emptyList<Int>(), rebind(selected.copy()))
        assertEquals(stateChange, rebind(unselected))
        val otherNote = selected.copy(item = selected.item.copy(simperiumKey = "n2"))
        assertEquals(emptyList<Int>(), rebind(otherNote))
    }

    private fun bindSingleRow(row: NoteListRow): NoteListAdapter.NoteViewHolder {
        adapter.submitList(listOf(row))
        shadowOf(Looper.getMainLooper()).idle()
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        return holder
    }

    private fun nodeInfoFor(view: View): AccessibilityNodeInfoCompat {
        val info = AccessibilityNodeInfoCompat.obtain()
        ViewCompat.onInitializeAccessibilityNodeInfo(view, info)
        return info
    }

    private fun defaultConfig(
        isSearching: Boolean = false,
        searchSnapshot: String? = null,
        isCondensed: Boolean = false,
        titleFontSize: Int = 16,
        previewFontSize: Int = 14,
        sortOrder: Int = PrefUtils.DATE_MODIFIED_DESCENDING,
    ) = NoteListDisplayConfig(
        isSearching = isSearching,
        searchSnapshot = searchSnapshot,
        isCondensed = isCondensed,
        titleFontSize = titleFontSize,
        previewFontSize = previewFontSize,
        sortOrder = sortOrder,
    )
}
