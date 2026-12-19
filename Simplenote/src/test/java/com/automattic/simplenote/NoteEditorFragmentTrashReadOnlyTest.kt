package com.automattic.simplenote

import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentTrashReadOnlyTest {
    private lateinit var controller: ActivityController<HiltTestActivity>
    private lateinit var fragment: NoteEditorFragment

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        controller = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        val activity = controller.get()
        val toolbar = Toolbar(activity)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar)
                addView(container)
            },
        )
        activity.setSupportActionBar(toolbar)

        fragment = NoteEditorFragment()
        activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
        idle()
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun trashedNoteShowsBannerIsReadOnlyAndDisablesRestrictedMenuItems() {
        val note = Note("trashed-key").apply {
            content = "Trashed title\nBody text"
            setTagString("planning q4")
            isDeleted = true
        }

        loadNoteIntoFragment(note)

        val root = fragment.requireView()
        val banner = root.findViewById<View>(R.id.trash_banner)
        val editText = root.findViewById<SimplenoteEditText>(R.id.note_content)
        val tagInput = root.findViewById<View>(R.id.tag_input)
        val tagChips = root.findViewById<ChipGroup>(R.id.tag_chips)

        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue(editText.isReadOnly)
        assertNull(editText.keyListener)
        assertFalse(editText.showSoftInputOnFocus)
        assertTrue(editText.isTextSelectable)
        assertEquals(View.GONE, tagInput.visibility)
        assertFalse(tagInput.isEnabled)

        assertEquals(2, tagChips.childCount)
        val firstChip = tagChips.getChildAt(0) as Chip
        assertFalse(firstChip.isCheckable)
        assertFalse(firstChip.isClickable)

        // Checkbox click is blocked in read-only mode.
        val span = CheckableSpan()
        assertFalse(span.isChecked)
        span.onClick(editText)
        assertFalse(span.isChecked)

        // Options menu disables collaborators and copy internal link for trashed notes.
        val menu = MenuBuilder(controller.get())
        controller.get().menuInflater.inflate(R.menu.note_editor, menu)
        fragment.onPrepareOptionsMenu(menu)
        assertFalse(menu.findItem(R.id.menu_collaborators).isEnabled)
        assertFalse(menu.findItem(R.id.menu_copy_internal).isEnabled)
        assertTrue(menu.findItem(R.id.menu_delete).isVisible)
        assertEquals(controller.get().getString(R.string.restore), menu.findItem(R.id.menu_trash).title)
    }

    @Test
    fun emptyTrashedNoteDoesNotRequestFocus() {
        val note = Note("empty-trashed").apply {
            content = ""
            isDeleted = true
        }

        loadNoteIntoFragment(note)

        val editText = fragment.requireView().findViewById<SimplenoteEditText>(R.id.note_content)
        assertFalse(editText.hasFocus())
        assertTrue(editText.isReadOnly)
    }

    @Test
    fun bannerDeletePermanentlyOpensConfirmationDialog() {
        val note = Note("trashed-delete").apply {
            content = "Delete me"
            isDeleted = true
        }
        loadNoteIntoFragment(note)

        fragment.requireView().findViewById<View>(R.id.trash_banner_delete).performClick()
        idle()

        val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        assertEquals(
            controller.get().getString(R.string.delete_dialog_message),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString(),
        )
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
    }

    @Test
    fun bannerRestoreFinishesSinglePaneHostActivity() {
        val note = Note("trashed-restore").apply {
            content = "Restore me"
            isDeleted = true
        }
        loadNoteIntoFragment(note)

        fragment.requireView().findViewById<View>(R.id.trash_banner_restore).performClick()
        idle()

        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun remoteRestoreReEnablesEditingAndHidesBanner() {
        val note = Note("remote-restore").apply {
            content = "Restored remotely"
            setTagString("work")
            isDeleted = true
        }
        loadNoteIntoFragment(note)

        val root = fragment.requireView()
        val banner = root.findViewById<View>(R.id.trash_banner)
        val editText = root.findViewById<SimplenoteEditText>(R.id.note_content)
        val tagInput = root.findViewById<View>(R.id.tag_input)
        val tagChips = root.findViewById<ChipGroup>(R.id.tag_chips)
        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue(editText.isReadOnly)

        val restored = Note("remote-restore").apply {
            content = "Restored remotely"
            setTagString("work")
            isDeleted = false
        }
        ReflectionHelpers.setField(fragment, "mNote", restored)
        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "refreshContent",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, false),
        )
        idle()

        assertEquals(View.GONE, banner.visibility)
        assertFalse(editText.isReadOnly)
        assertNotNull(editText.keyListener)
        assertTrue(editText.showSoftInputOnFocus)
        assertEquals(View.VISIBLE, tagInput.visibility)
        assertTrue(tagInput.isEnabled)
        val firstChip = tagChips.getChildAt(0) as Chip
        assertTrue(firstChip.isCheckable)
        assertTrue(firstChip.isClickable)
    }

    private fun loadNoteIntoFragment(note: Note) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "onNoteLoaded",
            ReflectionHelpers.ClassParameter.from(Note::class.java, note),
        )
        idle()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
