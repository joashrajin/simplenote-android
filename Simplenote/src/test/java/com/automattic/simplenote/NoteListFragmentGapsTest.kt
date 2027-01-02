package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.ActionMode
import android.view.InputDevice
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.automattic.simplenote.viewmodels.SuggestionsUpdate
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Covers NoteListFragment paths the characterization and selection tests leave open: the action-mode copy, pin and
 * trash items, the per-row popup menu, the search suggestion rows, and the FAB long press. The fragment runs in a
 * plain host rather than NotesActivity, so paths that only act through NotesActivity (new notes, submitting a
 * suggestion, trashing from the popup, the edit-note activity result) are left to tests that host the real activity.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFragmentGapsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val controllers = mutableListOf<ActivityController<GapsHostActivity>>()
    private lateinit var analytics: MockedStatic<AnalyticsTracker>

    private val first = NoteListItem(simperiumKey = "k1", title = "First Note", contentPreview = "")
    private val second = NoteListItem(simperiumKey = "k2", title = "Second Note", contentPreview = "", isPinned = true)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        analytics = mockStatic(AnalyticsTracker::class.java)
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        analytics.close()
        NoteListAdapter.setDiffExecutorForTesting(null)
        controllers.asReversed().forEach { it.pause().stop().destroy() }
    }

    // Action mode

    @Test
    fun actionItemsAreIgnoredWithoutASelection() {
        val (activity, fragment) = launch()
        val menu = bulkEditMenu(activity)
        val mode = GapsActionMode(activity.menuInflater, menu, fragment) {}

        assertFalse(fragment.onActionItemClicked(mode, menu.findItem(R.id.menu_link)))
        assertFalse(fragment.onActionItemClicked(mode, menu.findItem(R.id.menu_pin)))
        assertFalse(fragment.onActionItemClicked(mode, menu.findItem(R.id.menu_trash)))
        assertNull(clipboardText(activity))
    }

    @Test
    fun copyLinkPutsEverySelectedNoteLinkOnTheClipboardInListOrder() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))
        assertTrue(fragment.onNoteLongClick(second, 1))
        fragment.onNoteClick(first, 0)
        idle()

        val mode = activity.activeActionMode!!
        assertTrue(fragment.onActionItemClicked(mode, mode.menu.findItem(R.id.menu_link)))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)

        val expected = SimplenoteLinkify.getNoteLinkWithTitle("First Note", "k1") + "\n" +
            SimplenoteLinkify.getNoteLinkWithTitle("Second Note", "k2") + "\n"
        assertEquals(expected, clipboardText(activity))
        assertEquals(
            activity.getString(R.string.link_copied),
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString(),
        )
        analytics.verify {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                AnalyticsTracker.CATEGORY_LINK,
                "internote_link_copied_list",
            )
        }
    }

    @Test
    fun copyLinkShowsFailureSnackbarWhenClipboardCopyFailsInActionMode() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first))
        assertTrue(fragment.onNoteLongClick(first, 0))
        idle()

        val mode = activity.activeActionMode!!
        mockStatic(BrowserUtils::class.java).use { browserUtils ->
            browserUtils.`when`<Boolean> { BrowserUtils.copyToClipboard(any(), any()) }.thenReturn(false)

            assertTrue(fragment.onActionItemClicked(mode, mode.menu.findItem(R.id.menu_link)))
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        }

        assertEquals(
            activity.getString(R.string.link_copied_failure),
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString(),
        )
    }

    @Test
    fun pinningTheSelectionFinishesTheActionMode() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))
        fragment.onNoteLongClick(first, 0)
        idle()
        val mode = activity.activeActionMode!!

        assertTrue(fragment.onActionItemClicked(mode, mode.menu.findItem(R.id.menu_pin)))
        idle()

        assertFalse(fragment.isInActionMode)
        assertTrue(fragment.selectedNoteKeys.isEmpty())
    }

    @Test
    fun trashingTheSelectionFinishesTheActionModeAndDropsTheTrashedKeys() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))
        fragment.onNoteLongClick(first, 0)
        fragment.onNoteClick(second, 1)
        idle()
        val mode = activity.activeActionMode!!

        assertTrue(fragment.onActionItemClicked(mode, mode.menu.findItem(R.id.menu_trash)))
        idle()

        assertFalse(fragment.isInActionMode)
        assertTrue(fragment.selectedNoteKeys.isEmpty())
        assertEquals(1, activity.actionModeDestroyedCount)
    }

    // Row popup menu

    @Test
    fun popupOffersPinOrUnpinByTheNotesState() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))

        fragment.onNoteSecondaryClick(rowView(fragment, 0), first, 0)
        assertEquals(activity.getString(R.string.pin_to_top), popupItem(R.id.menu_pin)!!.title)

        fragment.onNoteSecondaryClick(rowView(fragment, 1), second, 1)
        assertEquals(activity.getString(R.string.unpin_from_top), popupItem(R.id.menu_pin)!!.title)
    }

    @Test
    fun popupInTheTrashOffersRestoreAndNoPin() {
        val (activity, fragment) = launch()
        val trashed = first.copy(isDeleted = true)
        deliver(fragment, listOf(trashed))

        fragment.onNoteSecondaryClick(rowView(fragment, 0), trashed, 0)

        assertNull(popupItem(R.id.menu_pin))
        assertEquals(activity.getString(R.string.restore), popupItem(R.id.menu_trash)!!.title)
    }

    @Test
    fun popupCopyLinkCopiesThatNotesLink() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))
        fragment.onNoteSecondaryClick(rowView(fragment, 1), second, 1)

        assertTrue(clickPopupItem(R.id.menu_link))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)

        assertEquals(SimplenoteLinkify.getNoteLinkWithTitle("Second Note", "k2"), clipboardText(activity))
        assertEquals(
            activity.getString(R.string.link_copied),
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString(),
        )
    }

    @Test
    fun popupCopyLinkShowsFailureSnackbarWhenClipboardCopyFails() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first, second))
        fragment.onNoteSecondaryClick(rowView(fragment, 1), second, 1)

        mockStatic(BrowserUtils::class.java).use { browserUtils ->
            browserUtils.`when`<Boolean> { BrowserUtils.copyToClipboard(any(), any()) }.thenReturn(false)

            assertTrue(clickPopupItem(R.id.menu_link))
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        }

        assertEquals(
            activity.getString(R.string.link_copied_failure),
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString(),
        )
    }

    @Test
    fun popupPinAndTrashAreHandledOutsideNotesActivity() {
        val (activity, fragment) = launch()
        deliver(fragment, listOf(first))
        fragment.onNoteSecondaryClick(rowView(fragment, 0), first, 0)

        assertTrue(clickPopupItem(R.id.menu_pin))
        idle()
        assertFalse("Choosing an item dismisses the popup", shadowOf(activity.application).latestPopupWindow.isShowing)

        fragment.onNoteSecondaryClick(rowView(fragment, 0), first, 0)
        assertTrue(clickPopupItem(R.id.menu_trash))
        idle()

        assertNull(clipboardText(activity))
    }

    // Inline search filter chips

    @Test
    fun typingShowsMatchingTagChipsWhileKeepingNoteListVisible() {
        val (_, fragment) = launch()

        fragment.searchNotes("re", isSubmit = false)
        waitForSearch(fragment)
        deliver(fragment, listOf(first))

        assertEquals(View.VISIBLE, searchChipStrip(fragment).visibility)
        assertEquals(View.VISIBLE, fragment.requireView().findViewById<View>(android.R.id.list).visibility)
        val chips = searchChips(fragment)
        assertEquals(SearchQueryBuilder.TAG_PREFIX + "Recipes", chips.first().text.toString())
        assertTrue(chips.all { !it.isCloseIconVisible })
    }

    @Test
    fun clearingTheSearchHidesTheFilterChipStrip() {
        val (_, fragment) = launch()
        fragment.searchNotes("re", isSubmit = false)
        waitForSearch(fragment)
        assertEquals(View.VISIBLE, searchChipStrip(fragment).visibility)

        fragment.clearSearch()
        idle()
        assertEquals(View.GONE, searchChipStrip(fragment).visibility)
    }

    @Test
    fun recentSearchChipsCanBeDeletedWithAnUndoableSnackbar() {
        val (activity, fragment) = launch()
        fragment.searchNotes("", isSubmit = false)
        postSuggestions(fragment, SuggestionsUpdate(listOf(Suggestion("groceries", Suggestion.Type.HISTORY)), true))
        idle()

        val chip = searchChips(fragment).single()
        assertEquals("groceries", chip.text.toString())
        assertTrue(chip.isCloseIconVisible)
        assertEquals(activity.getString(R.string.description_delete_item), chip.closeIconContentDescription?.toString())

        chip.performCloseIconClick()
        idle()

        val snackbarText = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        assertNotNull(snackbarText)
        assertEquals(activity.getString(R.string.snackbar_deleted_recent_search), snackbarText.text.toString())
    }

    @Test
    fun aRecentSearchChipAndItsRemoveIconBothHaveRoomForAFingerAndAName() {
        val (activity, fragment) = launch()
        fragment.searchNotes("", isSubmit = false)
        postSuggestions(fragment, SuggestionsUpdate(listOf(Suggestion("a", Suggestion.Type.HISTORY)), true))
        idle()
        val chip = drawn(searchChips(fragment).single())
        val target = fragment.resources.getDimensionPixelSize(R.dimen.minimum_target)
        var searches = 0
        chip.setOnClickListener { searches++ }

        assertTrue(chip.height >= target)
        // The middle of the chip and its label are outside the square.
        assertTrue(chip.width - target > chip.width / 2)
        assertTrue(chip.compoundPaddingRight >= target)
        assertEquals("a", chip.text.toString())
        assertEquals(
            activity.getString(R.string.description_delete_item),
            chip.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.contentDescription.toString(),
        )

        // A tap in the middle searches.
        tap(chip, chip.width / 2f, chip.height / 2f)
        assertEquals(1, searches)
        searches = 0

        // Just outside the square the chip is still the search.
        tap(chip, chip.width - target - 2f, 1f)
        assertEquals(1, searches)
        assertNull(activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text))

        // The square's far corner is well off the icon as drawn.
        tap(chip, chip.width - target + 1f, 1f)
        assertEquals(1, searches)
        assertNotNull(activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text))
    }

    @Test
    // Text has its real width only when it is drawn natively.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theRemoveSquareOfALongerRecentSearchChipIsClearOfItsLabel() {
        val (_, fragment) = launch()
        fragment.searchNotes("", isSubmit = false)
        postSuggestions(fragment, SuggestionsUpdate(listOf(Suggestion("meeting notes", Suggestion.Type.HISTORY)), true))
        idle()
        val chip = drawn(searchChips(fragment).single())
        val target = fragment.resources.getDimensionPixelSize(R.dimen.minimum_target)

        assertTrue(chip.compoundPaddingLeft + chip.layout.getLineRight(0) <= chip.width - target)
    }

    @Test
    fun exploringByTouchFindsTheRemoveIconAcrossItsSquare() {
        val (activity, fragment) = launch()
        fragment.searchNotes("", isSubmit = false)
        postSuggestions(fragment, SuggestionsUpdate(listOf(Suggestion("groceries", Suggestion.Type.HISTORY)), true))
        idle()
        val chip = drawn(searchChips(fragment).single())
        val target = fragment.resources.getDimensionPixelSize(R.dimen.minimum_target)
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).apply {
            setEnabled(true)
            setTouchExplorationEnabled(true)
        }
        val spoken = mutableListOf<String>()
        (chip.parent as ViewGroup).accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(
                host: ViewGroup,
                child: View,
                event: AccessibilityEvent,
            ): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) {
                    spoken += event.contentDescription?.toString() ?: event.text.joinToString()
                }
                return false
            }
        }

        val now = SystemClock.uptimeMillis()
        val hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_ENTER, chip.width - target + 1f, 1f, 0)
        hover.source = InputDevice.SOURCE_TOUCHSCREEN
        chip.dispatchGenericMotionEvent(hover)
        hover.recycle()

        assertEquals(listOf(activity.getString(R.string.description_delete_item)), spoken)
    }

    @Test
    fun tappingARecentSearchChipIsTrackedButATagChipIsNot() {
        val (_, fragment) = launch()
        fragment.searchNotes("", isSubmit = false)
        postSuggestions(
            fragment,
            SuggestionsUpdate(
                listOf(Suggestion("groceries", Suggestion.Type.HISTORY), Suggestion("Recipes", Suggestion.Type.TAG)),
                isRecentSearches = false,
            ),
        )
        idle()

        searchChips(fragment)[1].performClick()
        analytics.verify(
            { AnalyticsTracker.track(eq(AnalyticsTracker.Stat.RECENT_SEARCH_TAPPED), any(), any()) },
            never(),
        )

        searchChips(fragment)[0].performClick()
        analytics.verify {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.RECENT_SEARCH_TAPPED,
                AnalyticsTracker.CATEGORY_SEARCH,
                "recent_search_tapped",
            )
        }
    }

    // Floating action button

    @Test
    fun fabLongPressExplainsItAndCanBeHidden() {
        val (activity, fragment) = launch()
        val fab = fragment.requireView().findViewById<FloatingActionButton>(R.id.fab_button)

        assertTrue(fab.performLongClick())
        assertEquals(activity.getString(R.string.new_note), ShadowToast.getTextOfLatestToast())

        fragment.setFloatingActionButtonVisible(false)
        idle()
        assertTrue(fab.isOrWillBeHidden)

        fragment.setFloatingActionButtonVisible(true)
        idle()
        assertTrue(fab.isOrWillBeShown)
    }

    private data class SuggestionRow(val view: View, val text: String, val deleteVisibility: Int)

    private fun launch(): Pair<GapsHostActivity, NoteListFragment> {
        val controller = Robolectric.buildActivity(GapsHostActivity::class.java).setup()
        controllers.add(controller)
        val activity = controller.get()
        val fragment = NoteListFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return activity to fragment
    }

    private fun deliver(fragment: NoteListFragment, items: List<NoteListItem>) {
        @Suppress("UNCHECKED_CAST")
        val liveData = liveDataField(viewModel(fragment), "_noteList") as MutableLiveData<NoteListUpdate>
        liveData.value = NoteListUpdate(items, null, false)
        idle()
    }

    private fun postSuggestions(fragment: NoteListFragment, update: SuggestionsUpdate) {
        @Suppress("UNCHECKED_CAST")
        val liveData = liveDataField(viewModel(fragment), "_suggestions") as MutableLiveData<SuggestionsUpdate>
        liveData.value = update
    }

    private fun viewModel(fragment: NoteListFragment): NoteListViewModel =
        NoteListFragment::class.java.getDeclaredField("mViewModel").apply { isAccessible = true }
            .get(fragment) as NoteListViewModel

    private fun liveDataField(viewModel: NoteListViewModel, name: String): Any =
        NoteListViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(viewModel)!!

    private fun rowView(fragment: NoteListFragment, position: Int): View {
        val list = fragment.requireView().findViewById<RecyclerView>(android.R.id.list)
        layOut(list)
        return list.findViewHolderForAdapterPosition(position)!!.itemView
    }

    // A chip knows where its icon is once it has been drawn, as it has been before anyone can touch it.
    private fun drawn(chip: Chip): Chip {
        chip.draw(Canvas(Bitmap.createBitmap(chip.width, chip.height, Bitmap.Config.ARGB_8888)))
        return chip
    }

    private fun tap(view: View, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        idle()
    }

    private fun searchChipStrip(fragment: NoteListFragment): View =
        fragment.requireView().findViewById(R.id.search_chip_strip)

    private fun searchChips(fragment: NoteListFragment): List<Chip> {
        val group = fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group)
        return (0 until group.childCount).map { group.getChildAt(it) as Chip }
    }

    private fun layOut(list: RecyclerView) {
        list.measure(
            View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2_000, View.MeasureSpec.EXACTLY),
        )
        list.layout(0, 0, 1_000, 2_000)
    }

    // The row popup is AppCompat's PopupMenu, which shows its items in a list popup window.
    private fun popupList(): ListView {
        val window = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow
        assertTrue(window.isShowing)
        return window.contentView as? ListView ?: (window.contentView as ViewGroup).getChildAt(0) as ListView
    }

    private fun popupItem(id: Int): MenuItem? {
        val list = popupList()
        return (0 until list.adapter.count).map { list.adapter.getItem(it) as MenuItem }.firstOrNull { it.itemId == id }
    }

    private fun clickPopupItem(id: Int): Boolean {
        val list = popupList()
        val position = (0 until list.adapter.count).first { (list.adapter.getItem(it) as MenuItem).itemId == id }
        return list.performItemClick(null, position, list.adapter.getItemId(position))
    }

    private fun bulkEditMenu(activity: AppCompatActivity): Menu {
        val menu = PopupMenu(activity, activity.window.decorView).menu
        activity.menuInflater.inflate(R.menu.bulk_edit, menu)
        return menu
    }

    private fun clipboardText(context: Context): String? {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return clipboard.primaryClip?.getItemAt(0)?.text?.toString()
    }

    // The suggestions and the results are read on other threads once the delay after typing is over. Results that came
    // later would replace the notes a test delivers.
    private fun waitForSearch(fragment: NoteListFragment) {
        shadowOf(Looper.getMainLooper()).idleFor(NoteListViewModel.SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            idle()
            val results = viewModel(fragment).noteList.value
            val hasResults = results?.request?.rawSearch == "re" && !results.isPartial
            if (hasResults && searchChipStrip(fragment).visibility == View.VISIBLE) return
            Thread.sleep(5)
        }
        fail("The search did not answer")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    class GapsHostActivity :
        AppCompatActivity(),
        GeneratedComponentManagerHolder,
        NoteListFragment.Callbacks {

        private val componentManager by lazy { ActivityComponentManager(this) }
        var actionModeDestroyedCount = 0
        var activeActionMode: GapsActionMode? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()

        override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
            if (callback == null) return null
            val menu = PopupMenu(this, window.decorView).menu
            val mode = GapsActionMode(menuInflater, menu, callback) { activeActionMode = null }
            if (!callback.onCreateActionMode(mode, menu)) return null
            callback.onPrepareActionMode(mode, menu)
            activeActionMode = mode
            return mode
        }

        override fun onActionModeCreated() = Unit

        override fun onActionModeDestroyed() {
            actionModeDestroyedCount++
        }

        override fun onNoteSelected(
            noteID: String,
            matchOffsets: String?,
            isMarkdownEnabled: Boolean,
            isPreviewEnabled: Boolean,
        ) = Unit
    }

    class GapsActionMode(
        private val inflater: MenuInflater,
        private val menu: Menu,
        private val callback: ActionMode.Callback,
        private val onFinished: () -> Unit,
    ) : ActionMode() {
        private var finished = false
        private var currentTitle: CharSequence = ""

        override fun setTitle(title: CharSequence?) {
            currentTitle = title ?: ""
        }

        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit

        override fun invalidate() {
            callback.onPrepareActionMode(this, menu)
        }

        override fun finish() {
            if (!finished) {
                finished = true
                callback.onDestroyActionMode(this)
                onFinished()
            }
        }

        override fun getMenu(): Menu = menu
        override fun getTitle(): CharSequence = currentTitle
        override fun getSubtitle(): CharSequence = ""
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater = inflater
    }
}
