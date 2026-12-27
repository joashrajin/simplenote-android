package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.StringRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeyboardShortcutDispatcherTest {

    private lateinit var context: Context
    private val invoked = mutableListOf<String>()

    private val ctrl = KeyEvent.META_CTRL_ON
    private val shift = KeyEvent.META_SHIFT_ON
    private val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        invoked.clear()
        ShadowToast.reset()
    }

    @Test
    fun dispatchesAllSixSharedEditorShortcuts() {
        val editor = editorActions(isMarkdownEnabled = true)

        assertTrue(dispatch(KeyEvent.KEYCODE_C, ctrlShift, editor))
        assertTrue(dispatch(KeyEvent.KEYCODE_COMMA, ctrl, editor))
        assertTrue(dispatch(KeyEvent.KEYCODE_H, ctrl, editor))
        assertTrue(dispatch(KeyEvent.KEYCODE_I, ctrl, editor))
        assertTrue(dispatch(KeyEvent.KEYCODE_P, ctrlShift, editor))
        assertTrue(dispatch(KeyEvent.KEYCODE_S, ctrl, editor))

        assertEquals(
            listOf(
                "insertChecklist",
                "showShortcuts",
                "showHistory",
                "showInfo",
                "togglePreview",
                "shareNote",
            ),
            invoked,
        )
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun dispatchesAllThreeListShortcuts() {
        val editor = editorActions(isMarkdownEnabled = true, canRunEditorActions = true)
        val list = listActions()

        assertTrue(dispatch(KeyEvent.KEYCODE_I, ctrlShift, editor, list))
        assertTrue(dispatch(KeyEvent.KEYCODE_L, ctrlShift, editor, list))
        assertTrue(dispatch(KeyEvent.KEYCODE_S, ctrlShift, editor, list))

        assertEquals(listOf("createNewNote", "toggleSidebar", "openSearch"), invoked)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun ctrlShiftTakesPrecedenceOverCtrlOnIAndSWhenListActionsEnabled() {
        val editor = editorActions(canRunEditorActions = false)
        val list = listActions()

        assertTrue(dispatch(KeyEvent.KEYCODE_I, ctrlShift, editor, list))
        assertTrue(dispatch(KeyEvent.KEYCODE_S, ctrlShift, editor, list))

        assertEquals(listOf("createNewNote", "openSearch"), invoked)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun ctrlShiftFallsBackToEditorActionsOnIAndSWhenListActionsNull() {
        val editor = editorActions()

        assertTrue(dispatch(KeyEvent.KEYCODE_I, ctrlShift, editor, list = null))
        assertTrue(dispatch(KeyEvent.KEYCODE_S, ctrlShift, editor, list = null))

        assertEquals(listOf("showInfo", "shareNote"), invoked)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun checklistShortcutInPreviewShowsEditErrorToast() {
        val editor = editorActions(isPreviewSelected = true)

        assertTrue(dispatch(KeyEvent.KEYCODE_C, ctrlShift, editor))

        assertTrue(invoked.isEmpty())
        assertShortToast(R.string.item_action_toggle_checklist_edit_error)
    }

    @Test
    fun previewShortcutWithoutMarkdownShowsEnableErrorToast() {
        val editor = editorActions(isMarkdownEnabled = false)

        assertTrue(dispatch(KeyEvent.KEYCODE_P, ctrlShift, editor))

        assertTrue(invoked.isEmpty())
        assertShortToast(R.string.item_action_toggle_preview_enable_error)
    }

    @Test
    fun unavailableEditorActionsShowExpectedShortToasts() {
        val editor = editorActions(isMarkdownEnabled = true, canRunEditorActions = false)
        val list = listActions()

        val cases = listOf(
            Triple(KeyEvent.KEYCODE_C, ctrlShift, R.string.item_action_toggle_checklist_error),
            Triple(KeyEvent.KEYCODE_H, ctrl, R.string.item_action_show_history_error),
            Triple(KeyEvent.KEYCODE_I, ctrl, R.string.item_action_show_information_error),
            Triple(KeyEvent.KEYCODE_L, ctrlShift, R.string.item_action_toggle_list_error),
            Triple(KeyEvent.KEYCODE_P, ctrlShift, R.string.item_action_toggle_preview_error),
            Triple(KeyEvent.KEYCODE_S, ctrl, R.string.item_action_show_share_error),
        )

        for ((keyCode, metaState, expectedToastRes) in cases) {
            ShadowToast.reset()
            assertTrue(dispatch(keyCode, metaState, editor, list))
            assertShortToast(expectedToastRes)
        }

        assertTrue(invoked.isEmpty())
    }

    @Test
    fun shortcutsDialogDoesNotRequireEditorAvailability() {
        val editor = editorActions(canRunEditorActions = false)

        assertTrue(dispatch(KeyEvent.KEYCODE_COMMA, ctrl, editor, listActions()))

        assertEquals(listOf("showShortcuts"), invoked)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun sidebarShortcutReturnsFalseWhenListActionsNull() {
        val editor = editorActions()

        assertFalse(dispatch(KeyEvent.KEYCODE_L, ctrlShift, editor, list = null))

        assertTrue(invoked.isEmpty())
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun unhandledKeysAndMissingModifiersReturnFalse() {
        val editor = editorActions(isMarkdownEnabled = true)
        val list = listActions()

        assertFalse(dispatch(KeyEvent.KEYCODE_A, ctrl, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_A, 0, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_C, ctrl, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_C, shift, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_COMMA, 0, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_H, 0, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_I, 0, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_L, ctrl, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_L, shift, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_P, ctrl, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_P, shift, editor, list))
        assertFalse(dispatch(KeyEvent.KEYCODE_S, 0, editor, list))

        assertTrue(invoked.isEmpty())
        assertNull(ShadowToast.getLatestToast())
    }

    private fun dispatch(
        keyCode: Int,
        metaState: Int,
        editor: KeyboardShortcutDispatcher.EditorActions,
        list: KeyboardShortcutDispatcher.ListActions? = null,
    ): Boolean = KeyboardShortcutDispatcher.dispatch(
        context = context,
        keyCode = keyCode,
        event = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, metaState),
        editorActions = editor,
        listActions = list,
    )

    private fun editorActions(
        isMarkdownEnabled: Boolean = false,
        isPreviewSelected: Boolean = false,
        canRunEditorActions: Boolean = true,
    ) = KeyboardShortcutDispatcher.EditorActions(
        isMarkdownEnabled = { isMarkdownEnabled },
        isPreviewSelected = { isPreviewSelected },
        canRunEditorActions = { canRunEditorActions },
        insertChecklist = { invoked += "insertChecklist" },
        showHistory = { invoked += "showHistory" },
        showInfo = { invoked += "showInfo" },
        shareNote = { invoked += "shareNote" },
        togglePreview = { invoked += "togglePreview" },
        showShortcuts = { invoked += "showShortcuts" },
    )

    private fun listActions() = KeyboardShortcutDispatcher.ListActions(
        createNewNote = { invoked += "createNewNote" },
        toggleSidebar = { invoked += "toggleSidebar" },
        openSearch = { invoked += "openSearch" },
    )

    private fun assertShortToast(@StringRes expectedRes: Int) {
        assertEquals(context.getString(expectedRes), ShadowToast.getTextOfLatestToast())
        assertEquals(Toast.LENGTH_SHORT, ShadowToast.getLatestToast().duration)
    }
}
