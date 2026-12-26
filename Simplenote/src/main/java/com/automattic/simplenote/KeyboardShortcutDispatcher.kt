package com.automattic.simplenote

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.StringRes

object KeyboardShortcutDispatcher {
    class EditorActions(
        val isMarkdownEnabled: () -> Boolean,
        val isPreviewSelected: () -> Boolean = { false },
        val canRunEditorActions: () -> Boolean = { true },
        val insertChecklist: () -> Unit,
        val showHistory: () -> Unit,
        val showInfo: () -> Unit,
        val shareNote: () -> Unit,
        val togglePreview: () -> Unit,
        val showShortcuts: () -> Unit,
    )

    class ListActions(
        val createNewNote: () -> Unit,
        val toggleSidebar: () -> Unit,
        val openSearch: () -> Unit,
    )

    fun dispatch(
        context: Context,
        keyCode: Int,
        event: KeyEvent,
        editorActions: EditorActions,
        listActions: ListActions? = null,
    ): Boolean {
        val isCtrl = event.isCtrlPressed
        val isCtrlShift = event.isShiftPressed && isCtrl

        return when (keyCode) {
            KeyEvent.KEYCODE_C -> if (isCtrlShift) {
                runIfEditorAvailable(context, editorActions, R.string.item_action_toggle_checklist_error) {
                    if (!editorActions.isPreviewSelected()) {
                        editorActions.insertChecklist()
                    } else {
                        showShortToast(context, R.string.item_action_toggle_checklist_edit_error)
                    }
                }
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_COMMA -> if (isCtrl) {
                editorActions.showShortcuts()
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_H -> if (isCtrl) {
                runIfEditorAvailable(context, editorActions, R.string.item_action_show_history_error) {
                    editorActions.showHistory()
                }
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_I -> when {
                isCtrlShift && listActions != null -> {
                    listActions.createNewNote()
                    true
                }
                isCtrl -> {
                    runIfEditorAvailable(context, editorActions, R.string.item_action_show_information_error) {
                        editorActions.showInfo()
                    }
                    true
                }
                else -> false
            }

            KeyEvent.KEYCODE_L -> if (isCtrlShift && listActions != null) {
                runIfEditorAvailable(context, editorActions, R.string.item_action_toggle_list_error) {
                    listActions.toggleSidebar()
                }
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_P -> if (isCtrlShift) {
                runIfEditorAvailable(context, editorActions, R.string.item_action_toggle_preview_error) {
                    if (editorActions.isMarkdownEnabled()) {
                        editorActions.togglePreview()
                    } else {
                        showShortToast(context, R.string.item_action_toggle_preview_enable_error)
                    }
                }
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_S -> when {
                isCtrlShift && listActions != null -> {
                    listActions.openSearch()
                    true
                }
                isCtrl -> {
                    runIfEditorAvailable(context, editorActions, R.string.item_action_show_share_error) {
                        editorActions.shareNote()
                    }
                    true
                }
                else -> false
            }

            else -> false
        }
    }

    private inline fun runIfEditorAvailable(
        context: Context,
        editorActions: EditorActions,
        @StringRes unavailableMessageRes: Int,
        action: () -> Unit,
    ) {
        if (editorActions.canRunEditorActions()) {
            action()
        } else {
            showShortToast(context, unavailableMessageRes)
        }
    }

    private fun showShortToast(context: Context, @StringRes messageRes: Int) {
        Toast.makeText(context, messageRes, Toast.LENGTH_SHORT).show()
    }
}
