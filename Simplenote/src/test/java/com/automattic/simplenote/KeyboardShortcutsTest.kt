package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.appcompat.view.ContextThemeWrapper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeyboardShortcutsTest {

    private val phoneContext: Context
        get() = contextWithConfig(Configuration.SCREENLAYOUT_SIZE_NORMAL, Configuration.ORIENTATION_PORTRAIT)

    private val tabletLandscapeContext: Context
        get() = contextWithConfig(Configuration.SCREENLAYOUT_SIZE_LARGE, Configuration.ORIENTATION_LANDSCAPE)

    @Test
    fun listModeProvidesNewNoteAndSearchShortcuts() {
        val group = ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, false, false)

        assertEquals(phoneContext.getString(R.string.app_name), group.label)
        assertEquals(
            listOf(
                Triple(
                    phoneContext.getString(R.string.item_action_note_new),
                    KeyEvent.KEYCODE_I,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_open_search),
                    KeyEvent.KEYCODE_S,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
            ),
            group.toTriples(),
        )
    }

    @Test
    fun editorEditModeProvidesEightEditorShortcuts() {
        val group = ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, false)

        assertEquals(
            listOf(
                Triple(
                    phoneContext.getString(R.string.item_action_undo),
                    KeyEvent.KEYCODE_Z,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_redo),
                    KeyEvent.KEYCODE_Z,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_toggle_checklist),
                    KeyEvent.KEYCODE_C,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_toggle_preview),
                    KeyEvent.KEYCODE_P,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_find_in_note),
                    KeyEvent.KEYCODE_F,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_information),
                    KeyEvent.KEYCODE_I,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_history),
                    KeyEvent.KEYCODE_H,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_share),
                    KeyEvent.KEYCODE_S,
                    KeyEvent.META_CTRL_ON
                ),
            ),
            group.toTriples(),
        )
    }

    @Test
    fun editorPreviewModeProvidesPreviewAndNoteActionShortcuts() {
        val group = ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, true)

        assertEquals(
            listOf(
                Triple(
                    phoneContext.getString(R.string.item_action_toggle_preview),
                    KeyEvent.KEYCODE_P,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_find_in_note),
                    KeyEvent.KEYCODE_F,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_information),
                    KeyEvent.KEYCODE_I,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_history),
                    KeyEvent.KEYCODE_H,
                    KeyEvent.META_CTRL_ON
                ),
                Triple(
                    phoneContext.getString(R.string.item_action_show_share),
                    KeyEvent.KEYCODE_S,
                    KeyEvent.META_CTRL_ON
                ),
            ),
            group.toTriples(),
        )
    }

    @Test
    fun theFullScreenEditorOfALargeScreenHasOnlyEditorShortcuts() {
        val group = ShortcutDialogFragment.buildKeyboardShortcutGroup(tabletLandscapeContext, true, false)

        assertEquals(
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, false).items.map { it.keycode },
            group.items.map { it.keycode },
        )
    }

    @Test
    fun largeScreenLandscapeProvidesAllElevenShortcuts() {
        val group = ShortcutDialogFragment.buildKeyboardShortcutGroup(tabletLandscapeContext, false, false)

        assertEquals(11, group.items.size)
        assertEquals(
            listOf(
                R.string.item_action_note_new,
                R.string.item_action_open_search,
                R.string.item_action_undo,
                R.string.item_action_redo,
                R.string.item_action_toggle_checklist,
                R.string.item_action_toggle_preview,
                R.string.item_action_toggle_list,
                R.string.item_action_find_in_note,
                R.string.item_action_show_information,
                R.string.item_action_show_history,
                R.string.item_action_show_share,
            ).map { tabletLandscapeContext.getString(it) },
            group.items.map { it.label.toString() },
        )
    }

    @Test
    fun shortcutGroupsMatchDialogLayoutsOneToOne() {
        assertDialogLayoutMatchesGroup(
            phoneContext,
            R.layout.dialog_shortcuts_list,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, false, false),
        )
        assertDialogLayoutMatchesGroup(
            phoneContext,
            R.layout.dialog_shortcuts_editor_edit,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, false),
        )
        assertDialogLayoutMatchesGroup(
            phoneContext,
            R.layout.dialog_shortcuts_editor_preview,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(phoneContext, true, true),
        )
        assertDialogLayoutMatchesGroup(
            tabletLandscapeContext,
            R.layout.dialog_shortcuts_all,
            ShortcutDialogFragment.buildKeyboardShortcutGroup(tabletLandscapeContext, false, false),
        )
    }

    private fun assertDialogLayoutMatchesGroup(
        context: Context,
        @LayoutRes layoutRes: Int,
        group: KeyboardShortcutGroup,
    ) {
        val themedContext = ContextThemeWrapper(context, R.style.Style_Default)
        val root = LayoutInflater.from(themedContext).inflate(layoutRes, null) as ViewGroup
        val container = root.getChildAt(0) as ViewGroup
        val dialogLabels = mutableListOf<String>()
        for (i in 0 until container.childCount) {
            val row = container.getChildAt(i) as? RelativeLayout ?: continue
            // Each shortcut row's last child TextView holds the action description label.
            val labelView = row.getChildAt(row.childCount - 1) as TextView
            dialogLabels.add(labelView.text.toString())
        }
        assertEquals(dialogLabels, group.items.map { it.label.toString() })
    }

    private fun KeyboardShortcutGroup.toTriples(): List<Triple<String, Int, Int>> =
        items.map { Triple(it.label.toString(), it.keycode, it.modifiers) }

    private fun contextWithConfig(screenLayoutSize: Int, orientation: Int): Context {
        val base = RuntimeEnvironment.getApplication()
        val config = Configuration(base.resources.configuration).apply {
            this.screenLayout = (this.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or screenLayoutSize
            this.orientation = orientation
        }
        return base.createConfigurationContext(config)
    }
}
