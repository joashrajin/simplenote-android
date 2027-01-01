package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.InNoteFindBarView
import com.google.android.material.tabs.TabLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

/**
 * Characterizes NoteEditorActivity's search match bar, tab visibility, preview toggle, and
 * keyboard-shortcut handling. Only create() runs, so the pager never lays out its fragments
 * (NoteEditorFragment needs the production Simplenote application). The note used by the preview
 * and shortcut tests is injected reflectively because the test NotesRepository never loads one.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivityCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

    @Test
    fun searchMatchBarStaysHiddenWithoutMatchOffsets() {
        val activity = launch()

        assertEquals(View.GONE, activity.findViewById<InNoteFindBarView>(R.id.search_match_bar).visibility)
    }

    @Test
    fun searchMatchBarShowsParsedMatchesFromLaunchIntent() {
        val activity = launch(matchOffsets = "1 3 3 7 2 4 10 14")

        assertEquals(View.VISIBLE, activity.findViewById<InNoteFindBarView>(R.id.search_match_bar).visibility)
        assertEquals(3, activity.getCurrentSearchMatchIndexLocation())
        assertEquals("1 of 2", matchCountText(activity))
        assertTrue(activity.findViewById<ImageButton>(R.id.button_previous).isEnabled)
        assertTrue(activity.findViewById<ImageButton>(R.id.button_next).isEnabled)
    }

    @Test
    fun duplicateMatchOffsetsCollapseToASingleMatch() {
        val activity = launch(matchOffsets = "1 3 3 7 1 3 3 7")

        assertEquals("1 of 1", matchCountText(activity))
        assertFalse(activity.findViewById<ImageButton>(R.id.button_previous).isEnabled)
        assertFalse(activity.findViewById<ImageButton>(R.id.button_next).isEnabled)
    }

    @Test
    fun nextAndPreviousButtonsNavigateWithWrapAround() {
        val activity = launch(matchOffsets = "1 3 3 7 2 4 10 14")
        val previous = activity.findViewById<ImageButton>(R.id.button_previous)
        val next = activity.findViewById<ImageButton>(R.id.button_next)

        next.performClick()
        runDelayedSearchBarUpdates()
        assertEquals("2 of 2", matchCountText(activity))
        assertTrue(previous.isEnabled)
        assertTrue(next.isEnabled)
        assertEquals(10, activity.getCurrentSearchMatchIndexLocation())

        next.performClick()
        runDelayedSearchBarUpdates()
        assertEquals("1 of 2", matchCountText(activity))
        assertEquals(3, activity.getCurrentSearchMatchIndexLocation())

        previous.performClick()
        runDelayedSearchBarUpdates()
        assertEquals("2 of 2", matchCountText(activity))
        assertEquals(10, activity.getCurrentSearchMatchIndexLocation())
    }

    @Test
    fun searchMatchButtonsLaidOutPreviousBeforeNext() {
        val activity = launch(matchOffsets = "1 3 3 7 2 4 10 14")
        val bar = activity.findViewById<InNoteFindBarView>(R.id.search_match_bar)
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        bar.layout(0, 0, 1080, bar.measuredHeight)
        val previous = activity.findViewById<ImageButton>(R.id.button_previous)
        val next = activity.findViewById<ImageButton>(R.id.button_next)

        assertTrue(previous.left < next.left)
        assertTrue(previous.right <= next.left)
        assertTrue(next.right <= bar.right)
    }

    @Test
    fun hideTabsAndShowTabsToggleTabLayoutAndPaging() {
        val activity = launch(markdownEnabled = true)
        val tabs = activity.findViewById<TabLayout>(R.id.tabs)
        val pager = activity.findViewById<ViewPager2>(R.id.pager)
        assertEquals(View.VISIBLE, tabs.visibility)
        assertTrue(pager.isUserInputEnabled)

        activity.hideTabs()
        assertEquals(View.GONE, tabs.visibility)
        assertFalse(pager.isUserInputEnabled)

        activity.showTabs()
        assertEquals(View.VISIBLE, tabs.visibility)
        assertTrue(pager.isUserInputEnabled)
    }

    @Test
    fun hideTabsEndsADragUnderWay() {
        val activity = launch(markdownEnabled = true)
        val pager = activity.findViewById<ViewPager2>(R.id.pager)
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val page = View(parent.context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                return object : RecyclerView.ViewHolder(page) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

            override fun getItemCount(): Int = 2
        }
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        )
        pager.layout(0, 0, 1000, 1000)

        var scrollState = ViewPager2.SCROLL_STATE_IDLE
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrollStateChanged(state: Int) {
                scrollState = state
            }
        })

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 750f, 300f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 250f, 300f, 0)
        pager.dispatchTouchEvent(down)
        pager.dispatchTouchEvent(move)
        assertEquals(ViewPager2.SCROLL_STATE_DRAGGING, scrollState)

        activity.hideTabs()
        down.recycle()
        move.recycle()

        assertFalse(pager.isUserInputEnabled)
        assertEquals(ViewPager2.SCROLL_STATE_SETTLING, scrollState)
    }

    @Test
    fun ctrlShiftPreviewWithoutNoteShowsToastAndStaysOnEdit() {
        val activity = launch()
        val pager = activity.findViewById<ViewPager2>(R.id.pager)

        val handled = activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, ctrlShift))

        assertTrue(handled)
        assertEquals(0, pager.currentItem)
        assertEquals(
            activity.getString(R.string.item_action_toggle_preview_enable_error),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun ctrlShiftPreviewTogglesMarkdownNoteToPreviewPage() {
        val activity = launch()
        setNote(activity, markdownNote())
        val pager = activity.findViewById<ViewPager2>(R.id.pager)

        val handled = activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, ctrlShift))

        assertTrue(handled)
        assertEquals(1, pager.currentItem)
    }

    @Test
    fun ctrlCommaShowsShortcutDialog() {
        val activity = launch()

        val handled = activity.onKeyUp(KeyEvent.KEYCODE_COMMA, keyEvent(KeyEvent.KEYCODE_COMMA, KeyEvent.META_CTRL_ON))

        assertTrue(handled)
        shadowOf(Looper.getMainLooper()).idle()
        activity.supportFragmentManager.executePendingTransactions()
        assertNotNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
    }

    @Test
    fun checklistShortcutInPreviewShowsToast() {
        val activity = launch()
        setNote(activity, markdownNote())
        activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, ctrlShift))
        assertEquals(1, activity.findViewById<ViewPager2>(R.id.pager).currentItem)

        val handled = activity.onKeyUp(KeyEvent.KEYCODE_C, keyEvent(KeyEvent.KEYCODE_C, ctrlShift))

        assertTrue(handled)
        assertEquals(
            activity.getString(R.string.item_action_toggle_checklist_edit_error),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun unhandledKeyUpPassesThroughToSuper() {
        val activity = launch()

        val handled = activity.onKeyUp(KeyEvent.KEYCODE_A, keyEvent(KeyEvent.KEYCODE_A, 0))

        assertFalse(handled)
    }

    @Test
    fun onProvideKeyboardShortcutsAddsEditorGroupWhenNotPreviewing() {
        val activity = launch()
        val data = mutableListOf<KeyboardShortcutGroup>()

        activity.onProvideKeyboardShortcuts(data, null, 0)

        assertEquals(1, data.size)
        assertEquals(activity.getString(R.string.app_name), data[0].label.toString())
        assertEquals(8, data[0].items.size)
    }

    @Test
    fun onProvideKeyboardShortcutsAddsPreviewGroupWhenPreviewing() {
        val activity = launch()
        setNote(activity, markdownNote())
        activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, ctrlShift))
        val data = mutableListOf<KeyboardShortcutGroup>()

        activity.onProvideKeyboardShortcuts(data, null, 0)

        assertEquals(1, data.size)
        assertEquals(5, data[0].items.size)
    }

    private fun launch(
        matchOffsets: String? = null,
        markdownEnabled: Boolean = false,
    ): NoteEditorActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
        matchOffsets?.let { intent.putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, it) }
        if (markdownEnabled) {
            intent.putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
        }
        return Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().get()
    }

    private fun keyEvent(code: Int, metaState: Int): KeyEvent =
        KeyEvent(0L, 0L, KeyEvent.ACTION_UP, code, 0, metaState)

    private fun markdownNote(): Note =
        Note("note-key").apply { isMarkdownEnabled = true }

    private fun setNote(activity: NoteEditorActivity, note: Note) {
        val field = NoteEditorActivity::class.java.getDeclaredField("mNote")
        field.isAccessible = true
        field.set(activity, note)
    }

    private fun matchCountText(activity: NoteEditorActivity): String =
        activity.findViewById<TextView>(R.id.find_match_count).text.toString()

    private fun runDelayedSearchBarUpdates() {
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
    }
}
