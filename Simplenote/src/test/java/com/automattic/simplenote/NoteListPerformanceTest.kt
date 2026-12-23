package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotSyncStatusRepository
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListPerformanceTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var themedContext: Context
    private lateinit var parent: FrameLayout
    private lateinit var syncTimes: SyncTimes<Note>
    private lateinit var syncRepository: ScreenshotSyncStatusRepository
    private val bucket = mock<Bucket<Note>>()
    private val activityControllers = mutableListOf<ActivityController<TestHostActivity>>()

    private val noOpListener = object : NoteListAdapter.Listener {
        override fun onNoteClick(item: NoteListItem, position: Int) = Unit
        override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean = false
        override fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int) = Unit
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        syncTimes = SyncTimes(emptyMap())
        syncRepository = ScreenshotSyncStatusRepository(syncTimes, initialOnline = true)
        ScreenshotDataOverrides.noteSyncTimes = syncTimes
        ScreenshotDataOverrides.syncStatusRepository = syncRepository
        hiltRule.inject()
        themedContext = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Application>(),
            R.style.Theme_Simplestyle,
        )
        parent = FrameLayout(themedContext)
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        ScreenshotDataOverrides.noteSyncTimes = null
        ScreenshotDataOverrides.syncStatusRepository = null
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun nonSearchBindSkipsDateFormattingAcross1000Notes() {
        val adapter = NoteListAdapter(themedContext, noOpListener)
        val config = defaultConfig(isSearching = false, sortOrder = PrefUtils.DATE_MODIFIED_DESCENDING)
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
            )
        }
        adapter.submitList(rows)
        idle()
        val holder = adapter.onCreateViewHolder(parent, 0)

        val formattedTexts = mutableListOf<String>()
        Mockito.mockStatic(ChecklistUtils::class.java, Mockito.CALLS_REAL_METHODS).use { mockedChecklist ->
            mockedChecklist.`when`<android.text.SpannableStringBuilder> {
                ChecklistUtils.addChecklistSpansForRegexAndColor(
                    org.mockito.kotlin.any(),
                    org.mockito.kotlin.any(),
                    org.mockito.kotlin.any(),
                    org.mockito.kotlin.any(),
                    org.mockito.kotlin.any(),
                )
            }.thenAnswer { invocation ->
                val builder = invocation.getArgument<android.text.SpannableStringBuilder>(1)
                formattedTexts.add(builder.toString())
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

    @Test
    fun pendingSyncPayloadUpdatesOnlySyncAndStatusViewsWithoutRebindingText() {
        val adapter = NoteListAdapter(themedContext, noOpListener)
        val item = NoteListItem(simperiumKey = "p1", title = "Original Title", contentPreview = "Original Preview")
        val row = NoteListRow(item, defaultConfig(isSearching = false))
        adapter.submitList(listOf(row))
        idle()

        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        val titleView = holder.itemView.findViewById<TextView>(R.id.note_title)
        val contentView = holder.itemView.findViewById<TextView>(R.id.note_content)
        val dateView = holder.itemView.findViewById<TextView>(R.id.note_date)
        val pendingSyncView = holder.itemView.findViewById<ImageView>(R.id.note_pending_sync)
        val statusView = holder.itemView.findViewById<View>(R.id.note_status)

        titleView.text = "sentinel-title"
        contentView.text = "sentinel-content"
        dateView.text = "sentinel-date"

        adapter.setPendingSyncKeys(setOf("p1"))
        adapter.onBindViewHolder(holder, 0, mutableListOf(NoteListAdapter.PAYLOAD_PENDING_SYNC))

        assertEquals(View.VISIBLE, pendingSyncView.visibility)
        assertEquals(View.VISIBLE, statusView.visibility)
        assertEquals("sentinel-title", titleView.text.toString())
        assertEquals("sentinel-content", contentView.text.toString())
        assertEquals("sentinel-date", dateView.text.toString())

        adapter.setActivatedKeys(setOf("p1"))
        adapter.setPendingSyncKeys(emptySet())
        adapter.onBindViewHolder(
            holder,
            0,
            mutableListOf(NoteListAdapter.PAYLOAD_ACTIVATED, NoteListAdapter.PAYLOAD_PENDING_SYNC),
        )

        assertTrue(holder.itemView.isActivated)
        assertEquals(View.GONE, pendingSyncView.visibility)
        assertEquals(View.GONE, statusView.visibility)
        assertEquals("sentinel-title", titleView.text.toString())
    }

    @Test
    fun transientUpdatesDuringInFlightSubmitListReconcileAfterCommit() {
        val pendingTasks = ArrayDeque<Runnable>()
        NoteListAdapter.setDiffExecutorForTesting(Executor { task -> pendingTasks.addLast(task) })
        val adapter = NoteListAdapter(themedContext, noOpListener)
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)

        val rows = listOf(
            NoteListRow(NoteListItem(simperiumKey = "a", title = "A", contentPreview = ""), defaultConfig()),
            NoteListRow(NoteListItem(simperiumKey = "b", title = "B", contentPreview = ""), defaultConfig()),
        )
        adapter.submitList(rows)
        // Diff is still in flight; keyToPosition is empty.
        adapter.setActivatedKeys(setOf("b"))
        adapter.setPendingSyncKeys(setOf("a"))

        while (pendingTasks.isNotEmpty()) {
            pendingTasks.removeFirst().run()
        }
        idle()

        val holderA = adapter.onCreateViewHolder(parent, 0)
        val holderB = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holderA, 0)
        adapter.onBindViewHolder(holderB, 1)

        assertFalse(holderA.itemView.isActivated)
        assertEquals(View.VISIBLE, holderA.itemView.findViewById<ImageView>(R.id.note_pending_sync).visibility)
        assertTrue(holderB.itemView.isActivated)
        assertEquals(View.GONE, holderB.itemView.findViewById<ImageView>(R.id.note_pending_sync).visibility)
        assertTrue(observer.changes.contains(ChangeEvent(1, 1, NoteListAdapter.PAYLOAD_ACTIVATED)))
        assertTrue(observer.changes.contains(ChangeEvent(0, 1, NoteListAdapter.PAYLOAD_PENDING_SYNC)))
    }

    @Test
    fun clickSelectionAndSyncUpdatesDispatchPayloadOnlyWithoutSubmitListOn1000Notes() {
        val (_, fragment) = launchFragment()
        val items = (0 until 1_000).map { index ->
            NoteListItem(simperiumKey = "n$index", title = "Note $index", contentPreview = "Body $index")
        }
        fragment.setActivateOnItemClick(true)
        deliverNotes(fragment, items)

        val adapter = fragment.mNotesAdapter
        val listBefore = adapter.currentList
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)

        // Two-pane single-item click updates only the clicked row.
        fragment.onNoteClick(items[500], 500)
        idle()
        assertSame("Single click must not call submitList", listBefore, adapter.currentList)
        assertEquals(listOf(ChangeEvent(500, 1, NoteListAdapter.PAYLOAD_ACTIVATED)), observer.changes)
        assertEquals(0, observer.structuralChanges)
        observer.clear()

        // Switching active note notifies only the old and new positions.
        fragment.onNoteClick(items[750], 750)
        idle()
        assertSame("Switching active note must not call submitList", listBefore, adapter.currentList)
        assertEquals(
            setOf(
                ChangeEvent(500, 1, NoteListAdapter.PAYLOAD_ACTIVATED),
                ChangeEvent(750, 1, NoteListAdapter.PAYLOAD_ACTIVATED),
            ),
            observer.changes.toSet(),
        )
        assertEquals(0, observer.structuralChanges)
        observer.clear()

        // Multi-select long click and toggle notify only the affected positions.
        assertTrue(fragment.onNoteLongClick(items[10], 10))
        idle()
        assertSame("Long click must not call submitList", listBefore, adapter.currentList)
        assertEquals(
            setOf(
                ChangeEvent(750, 1, NoteListAdapter.PAYLOAD_ACTIVATED),
                ChangeEvent(10, 1, NoteListAdapter.PAYLOAD_ACTIVATED),
            ),
            observer.changes.toSet(),
        )
        observer.clear()

        fragment.onNoteClick(items[999], 999)
        idle()
        assertSame("Multi-select toggle must not call submitList", listBefore, adapter.currentList)
        assertEquals(listOf(ChangeEvent(999, 1, NoteListAdapter.PAYLOAD_ACTIVATED)), observer.changes)
        observer.clear()

        // Sync badge update notifies only changed keys with PAYLOAD_PENDING_SYNC.
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n42", "n88"))
        idle()
        assertSame("Sync badge update must not call submitList", listBefore, adapter.currentList)
        assertEquals(
            setOf(
                ChangeEvent(42, 1, NoteListAdapter.PAYLOAD_PENDING_SYNC),
                ChangeEvent(88, 1, NoteListAdapter.PAYLOAD_PENDING_SYNC),
            ),
            observer.changes.toSet(),
        )
        assertEquals(0, observer.structuralChanges)
        observer.clear()

        shadowOf(Looper.getMainLooper()).idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n88"))
        idle()
        assertSame("Sync badge clear must not call submitList", listBefore, adapter.currentList)
        assertEquals(listOf(ChangeEvent(42, 1, NoteListAdapter.PAYLOAD_PENDING_SYNC)), observer.changes)
        assertEquals(0, observer.structuralChanges)
    }

    @Test
    fun configureBulkEditMenuDoesNotScanCurrentItemsOn1000Notes() {
        val (activity, fragment) = launchFragment()
        val items = (0 until 1_000).map { index ->
            NoteListItem(
                simperiumKey = "n$index",
                title = "Note $index",
                contentPreview = "",
                isDeleted = index % 2 == 0,
            )
        }
        deliverNotes(fragment, items)

        var listAccessCount = 0
        val guardedItems = object : AbstractList<NoteListItem>() {
            override val size: Int
                get() = items.size

            override fun get(index: Int): NoteListItem {
                listAccessCount++
                return items[index]
            }
        }
        ReflectionHelpers.setField(fragment, "currentItems", guardedItems)

        assertTrue(fragment.onNoteLongClick(items[0], 0))
        idle()
        val menu = requireNotNull(activity.activeActionMode).menu
        assertTrue(menu.findItem(R.id.menu_delete).isVisible)
        assertFalse(menu.findItem(R.id.menu_pin).isVisible)
        assertFalse(menu.findItem(R.id.menu_link).isVisible)
        assertEquals(activity.getString(R.string.restore), menu.findItem(R.id.menu_trash).title)

        // Add a non-trashed note -> mixed selection.
        fragment.onNoteClick(items[1], 1)
        idle()
        assertFalse(menu.findItem(R.id.menu_delete).isVisible)
        assertFalse(menu.findItem(R.id.menu_pin).isVisible)
        assertFalse(menu.findItem(R.id.menu_link).isVisible)
        assertEquals(activity.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)

        // Deselect the trashed note -> only non-trashed selected.
        fragment.onNoteClick(items[0], 0)
        idle()
        assertFalse(menu.findItem(R.id.menu_delete).isVisible)
        assertTrue(menu.findItem(R.id.menu_pin).isVisible)
        assertTrue(menu.findItem(R.id.menu_link).isVisible)
        assertEquals(activity.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)

        assertEquals("configureBulkEditMenu must not scan currentItems", 0, listAccessCount)
    }

    private fun launchFragment(): Pair<TestHostActivity, NoteListFragment> {
        val controller = Robolectric.buildActivity(TestHostActivity::class.java).setup()
        activityControllers += controller
        val activity = controller.get()
        val fragment = NoteListFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return activity to fragment
    }

    @Suppress("UNCHECKED_CAST")
    private fun deliverNotes(fragment: NoteListFragment, items: List<NoteListItem>) {
        val vmField = NoteListFragment::class.java.getDeclaredField("mViewModel").apply { isAccessible = true }
        val viewModel = vmField.get(fragment) as NoteListViewModel
        val liveDataField = NoteListViewModel::class.java.getDeclaredField("_noteList").apply { isAccessible = true }
        val liveData = liveDataField.get(viewModel) as MutableLiveData<NoteListUpdate>
        liveData.value = NoteListUpdate(items, null, false)
        idle()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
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

    data class ChangeEvent(val positionStart: Int, val itemCount: Int, val payload: Any?)

    private class RecordingObserver : RecyclerView.AdapterDataObserver() {
        val changes = mutableListOf<ChangeEvent>()
        var structuralChanges = 0

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            changes.add(ChangeEvent(positionStart, itemCount, payload))
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            changes.add(ChangeEvent(positionStart, itemCount, null))
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            structuralChanges++
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            structuralChanges++
        }

        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
            structuralChanges++
        }

        fun clear() {
            changes.clear()
            structuralChanges = 0
        }
    }

    class TestHostActivity :
        AppCompatActivity(),
        GeneratedComponentManagerHolder,
        NoteListFragment.Callbacks {

        private val componentManager by lazy { ActivityComponentManager(this) }
        var activeActionMode: FakeActionMode? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()

        override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
            if (callback == null) return null
            val menu = PopupMenu(this, window.decorView).menu
            val mode = FakeActionMode(menuInflater, menu, callback) {
                activeActionMode = null
            }
            if (!callback.onCreateActionMode(mode, menu)) {
                return null
            }
            callback.onPrepareActionMode(mode, menu)
            activeActionMode = mode
            return mode
        }

        override fun onActionModeCreated() = Unit

        override fun onActionModeDestroyed() = Unit

        override fun onNoteSelected(
            noteID: String,
            matchOffsets: String?,
            isMarkdownEnabled: Boolean,
            isPreviewEnabled: Boolean,
        ) = Unit
    }

    class FakeActionMode(
        private val inflater: MenuInflater,
        private val menu: Menu,
        private val callback: ActionMode.Callback,
        private val onFinished: () -> Unit,
    ) : ActionMode() {
        private var currentTitle: CharSequence = ""
        private var currentSubtitle: CharSequence = ""
        private var customView: View? = null
        private var finished = false

        override fun setTitle(title: CharSequence?) {
            currentTitle = title ?: ""
        }

        override fun setTitle(resId: Int) {
            currentTitle = resId.toString()
        }

        override fun setSubtitle(subtitle: CharSequence?) {
            currentSubtitle = subtitle ?: ""
        }

        override fun setSubtitle(resId: Int) {
            currentSubtitle = resId.toString()
        }

        override fun setCustomView(view: View?) {
            customView = view
        }

        override fun invalidate() {
            callback.onPrepareActionMode(this, menu)
        }

        override fun finish() {
            if (!finished) {
                finished = true
                onFinished()
                callback.onDestroyActionMode(this)
            }
        }

        override fun getMenu(): Menu = menu

        override fun getTitle(): CharSequence = currentTitle

        override fun getSubtitle(): CharSequence = currentSubtitle

        override fun getCustomView(): View? = customView

        override fun getMenuInflater(): MenuInflater = inflater
    }
}
