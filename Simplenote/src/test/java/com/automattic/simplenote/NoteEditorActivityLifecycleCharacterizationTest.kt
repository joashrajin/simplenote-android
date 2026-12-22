package com.automattic.simplenote

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.ImageButton
import android.widget.RelativeLayout
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.RobotoMediumTextView
import com.google.android.material.tabs.TabLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

/**
 * Pins NoteEditorActivity behaviour the other editor characterization tests leave open: the
 * arguments handed to both pager fragments, the initial tab, saved and restored state, back
 * handling as task root, the large-screen landscape result for NotesActivity, the search match
 * bar's long-press toasts, and the preview-tab toasts of the remaining shortcuts. Only create()
 * runs, so the pager never lays out its fragments.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivityLifecycleCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

    @Test
    fun launchExtrasBecomeArgumentsOfBothPagerFragments() {
        val activity = launch(
            intent()
                .putExtra(NoteEditorFragment.ARG_ITEM_ID, "note-key")
                .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
                .putExtra(NoteEditorFragment.ARG_NEW_NOTE, true)
                .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7")
        )
        val markdownArguments = markdownFragment(activity).requireArguments()

        assertEquals("note-key", markdownArguments.getString(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(markdownArguments.getBoolean(NoteEditorFragment.ARG_IS_FROM_WIDGET))
        assertTrue(markdownArguments.getBoolean(NoteEditorFragment.ARG_NEW_NOTE))
        assertEquals("1 3 3 7", markdownArguments.getString(NoteEditorFragment.ARG_MATCH_OFFSETS))
        val editorArguments = editorFragment(activity).requireArguments()
        assertTrue(editorArguments === markdownArguments)
    }

    @Test
    fun argumentsOmitMatchOffsetsWithoutTheExtra() {
        val activity = launch(intent())
        val arguments = markdownFragment(activity).requireArguments()

        assertFalse(arguments.containsKey(NoteEditorFragment.ARG_MATCH_OFFSETS))
        assertTrue(arguments.containsKey(NoteEditorFragment.ARG_ITEM_ID))
        assertNull(arguments.getString(NoteEditorFragment.ARG_ITEM_ID))
        assertFalse(arguments.getBoolean(NoteEditorFragment.ARG_IS_FROM_WIDGET, true))
        assertFalse(arguments.getBoolean(NoteEditorFragment.ARG_NEW_NOTE, true))
    }

    @Test
    fun pagerHasEditAndPreviewTabsAndHidesTabsWithoutMarkdown() {
        val activity = launch(intent())
        val tabs = activity.findViewById<TabLayout>(R.id.tabs)
        val pager = activity.findViewById<NoteEditorViewPager>(R.id.pager)

        assertEquals(2, tabs.tabCount)
        assertEquals(activity.getString(R.string.tab_edit), tabs.getTabAt(0)!!.text.toString())
        assertEquals(activity.getString(R.string.tab_preview), tabs.getTabAt(1)!!.text.toString())
        assertEquals(View.GONE, tabs.visibility)
        assertFalse(pager.isPagingEnabled)
        assertEquals(0, pager.currentItem)
    }

    @Test
    fun previewEnabledMarkdownNoteOpensOnPreviewTab() {
        val activity = launch(
            intent()
                .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        )

        assertEquals(1, activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem)
    }

    @Test
    fun previewEnabledWithoutMarkdownStaysOnEditTab() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))

        assertEquals(0, activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem)
    }

    @Test
    fun searchMatchKeepsPreviewEnabledNoteOnEditTab() {
        val activity = launch(
            intent()
                .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7")
        )

        assertEquals(0, activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem)
        assertEquals(View.VISIBLE, activity.findViewById<TabLayout>(R.id.tabs).visibility)
    }

    @Test
    fun saveInstanceStateWritesFlagsAndSearchMatches() {
        val controller = controller(
            intent()
                .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7 2 4 10 14")
        ).create()
        controller.get().findViewById<ImageButton>(R.id.button_next).performClick()
        val outState = Bundle()

        controller.saveInstanceState(outState)

        assertTrue(outState.getBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED))
        // A search match keeps the pager on Edit, so Edit is what is saved, not the launch's preview flag.
        assertFalse(outState.getBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
        assertEquals(1, outState.getInt("MATCHES_INDEX"))
        assertArrayEquals(intArrayOf(3, 10), outState.getIntArray("MATCHES_LOCATIONS"))
        assertFalse(outState.containsKey("TAB_EDIT"))
        assertFalse(outState.containsKey("TAB_PREVIEW"))
    }

    @Test
    fun saveInstanceStateWithoutMatchesStoresNullLocations() {
        val controller = controller(intent()).create()
        val outState = Bundle()

        controller.saveInstanceState(outState)

        assertTrue(outState.containsKey("MATCHES_LOCATIONS"))
        assertNull(outState.getIntArray("MATCHES_LOCATIONS"))
        assertEquals(0, outState.getInt("MATCHES_INDEX", -1))
        assertFalse(outState.getBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
    }

    @Test
    fun restoredStateKeepsSearchMatchPositionInsteadOfReparsingIntent() {
        val launchIntent = intent().putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7 2 4 10 14")
        val savedState = Bundle().apply {
            putInt("MATCHES_INDEX", 1)
            putIntArray("MATCHES_LOCATIONS", intArrayOf(5, 8, 13))
        }

        val restored = controller(launchIntent).create(savedState).get()

        assertEquals(8, restored.getCurrentSearchMatchIndexLocation())
        assertEquals("2", text(restored, R.id.text_position))
        assertEquals("3", text(restored, R.id.text_total))
        assertTrue(restored.findViewById<ImageButton>(R.id.button_previous).isEnabled)
        assertTrue(restored.findViewById<ImageButton>(R.id.button_next).isEnabled)
    }

    @Test
    fun restoredPreviewFlagReopensPreviewTabAndIgnoresIntentFlags() {
        val launchIntent = intent()
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)
        val savedState = Bundle().apply {
            putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        }

        val restored = controller(launchIntent).create(savedState).get()

        assertEquals(View.VISIBLE, restored.findViewById<TabLayout>(R.id.tabs).visibility)
        assertEquals(1, restored.findViewById<NoteEditorViewPager>(R.id.pager).currentItem)
    }

    @Test
    fun backAsTaskRootReturnsToNoteListAndFinishes() {
        val activity = launchStarted(isTaskRoot = true)

        activity.onBackPressedDispatcher.onBackPressed()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(IntentUtils.maybeAliasedIntent(activity).component, started.component)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, started.flags)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun backWhenNotTaskRootOnlyFinishes() {
        val activity = launchStarted(isTaskRoot = false)

        activity.onBackPressedDispatcher.onBackPressed()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun toolbarNavigationGoesThroughBackDispatcher() {
        val activity = launchStarted(isTaskRoot = true)

        val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
        val navigation = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.first { it is ImageButton }
        navigation.performClick()

        assertNotNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeConfigurationReturnsSelectedNoteToNotesActivity() {
        val activity = launch(
            intent()
                .putExtra(NoteEditorFragment.ARG_ITEM_ID, "note-key")
                .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
                .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        )

        activity.onConfigurationChanged(landscape(activity))

        val shadow = shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        val result = shadow.resultIntent
        assertEquals("note-key", result.getStringExtra(Simplenote.SELECTED_NOTE_ID))
        assertTrue(result.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        assertTrue(result.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertTrue(result.hasExtra(ShortcutDialogFragment.DIALOG_VISIBLE))
        assertFalse(result.getBooleanExtra(ShortcutDialogFragment.DIALOG_VISIBLE, true))
        assertTrue(activity.isFinishing)
    }

    // An editor opened by a link in another note, a link from outside the app or a widget has nobody waiting for it.
    // The editor the link was in can still be below it, so the whole task goes.
    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeWithNobodyWaitingForTheResultOpensTheNoteFromTheNoteList() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_ITEM_ID, "linked-note"))

        activity.onConfigurationChanged(landscape(activity))

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(IntentUtils.maybeAliasedIntent(activity).component, started.component)
        assertEquals("linked-note", started.getStringExtra(NotesActivity.KEY_OPEN_NOTE_ID))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK, started.flags)
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeWithTheNoteListBelowGoesBackToIt() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_ITEM_ID, "linked-note"))
        setTaskRoot(activity, NotesActivity::class.java)

        activity.onConfigurationChanged(landscape(activity))

        val started = shadowOf(activity).nextStartedActivity
        assertEquals("linked-note", started.getStringExtra(NotesActivity.KEY_OPEN_NOTE_ID))
        assertTrue(started.getBooleanExtra(NotesActivity.KEY_KEEP_NOTE_LIST, false))
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP, started.flags)
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeInATaskWithoutANoteListReplacesTheTask() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_ITEM_ID, "linked-note"))
        setTaskRoot(activity, NoteEditorActivity::class.java)

        activity.onConfigurationChanged(landscape(activity))

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK, started.flags)
    }

    private fun setTaskRoot(activity: Activity, root: Class<out Activity>) {
        val task = ShadowAppTask.newInstance()
        Shadow.extract<ShadowAppTask>(task).setTaskInfo(
            ActivityManager.RecentTaskInfo().apply {
                @Suppress("DEPRECATION")
                id = activity.taskId
                baseActivity = ComponentName(activity, root)
            }
        )
        shadowOf(activity.getSystemService(ActivityManager::class.java)).setAppTasks(listOf(task))
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeWithTheNoteListWaitingForTheResultStartsNothing() {
        val controller = controller(intent().putExtra(NoteEditorFragment.ARG_ITEM_ID, "note-key"))
        shadowOf(controller.get()).setCallingActivity(ComponentName(controller.get(), NotesActivity::class.java))
        val activity = controller.create().get()

        activity.onConfigurationChanged(landscape(activity))

        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals("note-key", shadowOf(activity).resultIntent.getStringExtra(Simplenote.SELECTED_NOTE_ID))
        assertTrue(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeConfigurationWithoutNoteIdKeepsEditorOpen() {
        val activity = launch(intent())

        activity.onConfigurationChanged(landscape(activity))

        assertFalse(activity.isFinishing)
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeAfterRestoreReturnsThePreviewTabTheUserSelected() {
        val restored = restoredMarkdownActivity(launchedOnPreview = false)
        restored.findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()

        restored.onConfigurationChanged(landscape(restored))

        assertTrue(shadowOf(restored).resultIntent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
    }

    @Test
    @Config(qualifiers = "xlarge-land")
    fun largeLandscapeAfterRestoreReturnsTheEditTabTheUserSelected() {
        val restored = restoredMarkdownActivity(launchedOnPreview = true)
        restored.findViewById<TabLayout>(R.id.tabs).getTabAt(0)!!.select()

        restored.onConfigurationChanged(landscape(restored))

        assertFalse(shadowOf(restored).resultIntent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
    }

    @Test
    fun smallScreenLandscapeConfigurationKeepsEditorOpen() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_ITEM_ID, "note-key"))

        activity.onConfigurationChanged(landscape(activity))

        assertFalse(activity.isFinishing)
    }

    @Test
    fun searchMatchButtonsShowTheirNameOnLongPress() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7 2 4 10 14"))

        assertTrue(activity.findViewById<ImageButton>(R.id.button_previous).performLongClick())
        assertEquals(activity.getString(R.string.previous), ShadowToast.getTextOfLatestToast())
        assertTrue(activity.findViewById<ImageButton>(R.id.button_next).performLongClick())
        assertEquals(activity.getString(R.string.next), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun searchMatchBarCanBeHiddenAgain() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7"))
        val bar = activity.findViewById<RelativeLayout>(R.id.search_match_bar)

        activity.setSearchMatchBarVisible(false)
        assertEquals(View.GONE, bar.visibility)
        activity.setSearchMatchBarVisible(true)
        assertEquals(View.VISIBLE, bar.visibility)
    }

    @Test
    fun setSearchMatchBarVisibleWithoutMatchesIsIgnored() {
        val activity = launch(intent())

        activity.setSearchMatchBarVisible(true)

        assertEquals(View.GONE, activity.findViewById<RelativeLayout>(R.id.search_match_bar).visibility)
    }

    @Test
    fun nextAtLastMatchDoesNothing() {
        val activity = launch(intent().putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7"))

        activity.findViewById<ImageButton>(R.id.button_next).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

        assertEquals(3, activity.getCurrentSearchMatchIndexLocation())
        assertEquals("1", text(activity, R.id.text_position))
    }

    @Test
    fun editorShortcutsInPreviewShowTheirErrorToasts() {
        val activity = previewingActivity()

        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_H, keyEvent(KeyEvent.KEYCODE_H, KeyEvent.META_CTRL_ON)))
        assertEquals(
            activity.getString(R.string.item_action_show_history_edit_error),
            ShadowToast.getTextOfLatestToast()
        )
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_I, keyEvent(KeyEvent.KEYCODE_I, KeyEvent.META_CTRL_ON)))
        assertEquals(
            activity.getString(R.string.item_action_show_information_edit_error),
            ShadowToast.getTextOfLatestToast()
        )
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_S, keyEvent(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)))
        assertEquals(
            activity.getString(R.string.item_action_show_share_edit_error),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun ctrlShiftPreviewTogglesBackToEditTabWhenNoteIsPreviewing() {
        val activity = launch(intent())
        setNote(activity, Note("note-key").apply {
            isMarkdownEnabled = true
            isPreviewEnabled = true
        })
        val pager = activity.findViewById<NoteEditorViewPager>(R.id.pager)
        pager.currentItem = 1

        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, ctrlShift)))

        assertEquals(0, pager.currentItem)
    }

    @Test
    fun shortcutsWithoutTheirModifiersFallThroughToSuper() {
        val activity = launch(intent())

        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_C, keyEvent(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)))
        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_P, keyEvent(KeyEvent.KEYCODE_P, KeyEvent.META_SHIFT_ON)))
        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_COMMA, keyEvent(KeyEvent.KEYCODE_COMMA, 0)))
        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_H, keyEvent(KeyEvent.KEYCODE_H, 0)))
        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_I, keyEvent(KeyEvent.KEYCODE_I, 0)))
        assertFalse(activity.onKeyUp(KeyEvent.KEYCODE_S, keyEvent(KeyEvent.KEYCODE_S, 0)))
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun previewTabIsNotSelectedWithoutAMarkdownNote() {
        val activity = launch(intent())
        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = 1

        assertFalse(activity.isPreviewTabSelected())
        setNote(activity, Note("note-key").apply { isMarkdownEnabled = false })
        assertFalse(activity.isPreviewTabSelected())
        setNote(activity, Note("note-key").apply { isMarkdownEnabled = true })
        assertTrue(activity.isPreviewTabSelected())
    }

    private fun previewingActivity(): NoteEditorActivity {
        val activity = launch(intent())
        setNote(activity, Note("note-key").apply { isMarkdownEnabled = true })
        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = 1
        return activity
    }

    // A Markdown note's editor, saved and created again from that state, as after a theme or locale change.
    private fun restoredMarkdownActivity(launchedOnPreview: Boolean): NoteEditorActivity {
        val launchIntent = intent()
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, "note-key")
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, launchedOnPreview)
        val savedState = Bundle()
        controller(launchIntent).create().saveInstanceState(savedState)

        return controller(launchIntent).create(savedState).get()
    }

    private fun intent(): Intent =
        Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)

    private fun controller(intent: Intent): ActivityController<NoteEditorActivity> =
        Robolectric.buildActivity(NoteEditorActivity::class.java, intent)

    private fun launch(intent: Intent): NoteEditorActivity = controller(intent).create().get()

    // The back callback is registered with the activity as lifecycle owner, so it only joins the
    // dispatcher once the activity is started.
    private fun launchStarted(isTaskRoot: Boolean): NoteEditorActivity {
        val controller = controller(intent())
        shadowOf(controller.get()).setIsTaskRoot(isTaskRoot)
        return controller.create().start().get()
    }

    private fun markdownFragment(activity: NoteEditorActivity): Fragment =
        (activity.findViewById<NoteEditorViewPager>(R.id.pager).adapter as FragmentPagerAdapter).getItem(1)

    private fun editorFragment(activity: NoteEditorActivity): NoteEditorFragment {
        val field = NoteEditorActivity::class.java.getDeclaredField("mNoteEditorFragment")
        field.isAccessible = true
        return field.get(activity) as NoteEditorFragment
    }

    private fun setNote(activity: NoteEditorActivity, note: Note) {
        val field = NoteEditorActivity::class.java.getDeclaredField("mNote")
        field.isAccessible = true
        field.set(activity, note)
    }

    private fun landscape(activity: Activity): Configuration =
        Configuration(activity.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }

    private fun keyEvent(code: Int, metaState: Int): KeyEvent =
        KeyEvent(0L, 0L, KeyEvent.ACTION_UP, code, 0, metaState)

    private fun text(activity: NoteEditorActivity, id: Int): String =
        activity.findViewById<RobotoMediumTextView>(id).text.toString()
}
