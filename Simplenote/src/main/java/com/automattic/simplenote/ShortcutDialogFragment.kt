package com.automattic.simplenote

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.compose.ShortcutDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.DisplayUtils

class ShortcutDialogFragment : AppCompatDialogFragment() {
    internal enum class Mode {
        ALL,
        LIST,
        EDITOR_EDIT,
        EDITOR_PREVIEW,
    }

    internal class ShortcutEntry(
        @StringRes val labelRes: Int,
        val keyCode: Int,
        val modifiers: Int,
    )

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val currentContext = context
        val currentActivity = activity
        return if (currentContext != null && currentActivity != null) {
            val isPreview = arguments?.getBoolean(ARG_IS_PREVIEW, false) ?: false
            val mode = resolveMode(currentContext, currentActivity is NoteEditorActivity, isPreview)
            ComponentDialog(currentContext).apply {
                window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setCanceledOnTouchOutside(true)
                setContentView(
                    ComposeView(currentContext).apply {
                        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                        setContent {
                            SimplenoteTheme {
                                ShortcutDialog(
                                    mode = mode,
                                    onDismiss = { this@ShortcutDialogFragment.dismiss() },
                                )
                            }
                        }
                    },
                )
            }
        } else {
            super.onCreateDialog(savedInstanceState)
        }
    }

    companion object {
        const val DIALOG_TAG = "shortcut_tag"
        const val DIALOG_VISIBLE = "shortcut_visible"

        private const val ARG_IS_PREVIEW = "ARG_IS_PREVIEW"
        private const val META_CTRL_SHIFT = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

        private val SHORTCUT_NOTE_NEW =
            ShortcutEntry(R.string.item_action_note_new, KeyEvent.KEYCODE_I, META_CTRL_SHIFT)
        private val SHORTCUT_OPEN_SEARCH =
            ShortcutEntry(R.string.item_action_open_search, KeyEvent.KEYCODE_S, META_CTRL_SHIFT)
        private val SHORTCUT_UNDO =
            ShortcutEntry(R.string.item_action_undo, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
        private val SHORTCUT_REDO =
            ShortcutEntry(R.string.item_action_redo, KeyEvent.KEYCODE_Z, META_CTRL_SHIFT)
        private val SHORTCUT_TOGGLE_CHECKLIST =
            ShortcutEntry(R.string.item_action_toggle_checklist, KeyEvent.KEYCODE_C, META_CTRL_SHIFT)
        private val SHORTCUT_TOGGLE_PREVIEW =
            ShortcutEntry(R.string.item_action_toggle_preview, KeyEvent.KEYCODE_P, META_CTRL_SHIFT)
        private val SHORTCUT_TOGGLE_LIST =
            ShortcutEntry(R.string.item_action_toggle_list, KeyEvent.KEYCODE_L, META_CTRL_SHIFT)
        private val SHORTCUT_FIND_IN_NOTE =
            ShortcutEntry(R.string.item_action_find_in_note, KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON)
        private val SHORTCUT_SHOW_INFORMATION =
            ShortcutEntry(R.string.item_action_show_information, KeyEvent.KEYCODE_I, KeyEvent.META_CTRL_ON)
        private val SHORTCUT_SHOW_HISTORY =
            ShortcutEntry(R.string.item_action_show_history, KeyEvent.KEYCODE_H, KeyEvent.META_CTRL_ON)
        private val SHORTCUT_SHOW_SHARE =
            ShortcutEntry(R.string.item_action_show_share, KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)

        private val SHORTCUTS_ALL = listOf(
            SHORTCUT_NOTE_NEW,
            SHORTCUT_OPEN_SEARCH,
            SHORTCUT_UNDO,
            SHORTCUT_REDO,
            SHORTCUT_TOGGLE_CHECKLIST,
            SHORTCUT_TOGGLE_PREVIEW,
            SHORTCUT_TOGGLE_LIST,
            SHORTCUT_FIND_IN_NOTE,
            SHORTCUT_SHOW_INFORMATION,
            SHORTCUT_SHOW_HISTORY,
            SHORTCUT_SHOW_SHARE,
        )

        private val SHORTCUTS_LIST = listOf(
            SHORTCUT_NOTE_NEW,
            SHORTCUT_OPEN_SEARCH,
        )

        private val SHORTCUTS_EDITOR_EDIT = listOf(
            SHORTCUT_UNDO,
            SHORTCUT_REDO,
            SHORTCUT_TOGGLE_CHECKLIST,
            SHORTCUT_TOGGLE_PREVIEW,
            SHORTCUT_FIND_IN_NOTE,
            SHORTCUT_SHOW_INFORMATION,
            SHORTCUT_SHOW_HISTORY,
            SHORTCUT_SHOW_SHARE,
        )

        private val SHORTCUTS_EDITOR_PREVIEW = listOf(
            SHORTCUT_TOGGLE_PREVIEW,
            SHORTCUT_FIND_IN_NOTE,
            SHORTCUT_SHOW_INFORMATION,
            SHORTCUT_SHOW_HISTORY,
            SHORTCUT_SHOW_SHARE,
        )

        @JvmStatic
        fun newInstance(isPreview: Boolean): ShortcutDialogFragment =
            ShortcutDialogFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_IS_PREVIEW, isPreview)
                }
            }

        @JvmStatic
        internal fun resolveMode(context: Context, isEditor: Boolean, isPreview: Boolean): Mode =
            when {
                // The full-screen editor has only its own shortcuts, also in a window with room for two panes.
                !isEditor -> if (DisplayUtils.isTwoPane(context)) Mode.ALL else Mode.LIST
                isPreview -> Mode.EDITOR_PREVIEW
                else -> Mode.EDITOR_EDIT
            }

        @JvmStatic
        internal fun getShortcuts(mode: Mode): List<ShortcutEntry> =
            when (mode) {
                Mode.ALL -> SHORTCUTS_ALL
                Mode.LIST -> SHORTCUTS_LIST
                Mode.EDITOR_PREVIEW -> SHORTCUTS_EDITOR_PREVIEW
                Mode.EDITOR_EDIT -> SHORTCUTS_EDITOR_EDIT
            }

        @JvmStatic
        @RequiresApi(Build.VERSION_CODES.N)
        fun buildKeyboardShortcutGroup(
            context: Context,
            isEditor: Boolean,
            isPreview: Boolean,
        ): KeyboardShortcutGroup {
            val entries = getShortcuts(resolveMode(context, isEditor, isPreview))
            val items = entries.map { entry ->
                KeyboardShortcutInfo(
                    context.getString(entry.labelRes),
                    entry.keyCode,
                    entry.modifiers,
                )
            }
            return KeyboardShortcutGroup(context.getString(R.string.app_name), items)
        }

        @JvmStatic
        fun showShortcuts(activity: FragmentActivity, isPreview: Boolean) {
            val fragmentManager = activity.supportFragmentManager
            if (activity.isFinishing || activity.isDestroyed || fragmentManager.isStateSaved) {
                return
            }

            val transaction = fragmentManager.beginTransaction()
            val fragment = fragmentManager.findFragmentByTag(DIALOG_TAG)
            if (fragment != null) {
                transaction.remove(fragment)
            }

            val dialog = newInstance(isPreview)
            dialog.show(transaction, DIALOG_TAG)
        }
    }
}
