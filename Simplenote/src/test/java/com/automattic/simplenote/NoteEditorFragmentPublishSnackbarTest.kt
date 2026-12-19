package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.google.android.material.snackbar.Snackbar
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentPublishSnackbarTest {
    private lateinit var controller: ActivityController<HiltTestActivity>
    private lateinit var activity: HiltTestActivity
    private lateinit var fragment: NoteEditorFragment

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        controller = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        activity = controller.get()
        val toolbar = Toolbar(activity)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar)
                addView(container)
            }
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
    fun publishSuccessShowsCopyLinkActionThatCopiesPublishedUrl() {
        val publishedNote = Note("pub-note").apply {
            content = "Published note content"
            setProperty(Note.PUBLISH_URL_PROPERTY, "abc999")
            isPublished = true
        }
        val rootView = ReflectionHelpers.getField<View>(fragment, "mRootView")
        ReflectionHelpers.setField(fragment, "mNote", publishedNote)
        ReflectionHelpers.setField(fragment, "mPublishNoteKey", publishedNote.simperiumKey)
        ReflectionHelpers.setField(
            fragment,
            "mPublishingSnackbar",
            Snackbar.make(rootView, R.string.publishing, Snackbar.LENGTH_INDEFINITE).apply { show() }
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "updatePublishedState",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        idle()

        val snackbarText = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        val snackbarAction = activity.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
        assertNotNull(snackbarText)
        assertNotNull(snackbarAction)
        assertEquals(activity.getString(R.string.publish_successful), snackbarText.text.toString())
        assertEquals(activity.getString(R.string.copy_link), snackbarAction.text.toString())

        snackbarAction.performClick()
        idle()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(publishedNote.publishedUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        val copiedText = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        assertEquals(activity.getString(R.string.link_copied), copiedText.text.toString())
    }

    @Test
    fun unpublishSuccessContinuesToShowUndoAction() {
        val unpublishedNote = Note("unpub-note").apply {
            content = "Unpublished note content"
        }
        val rootView = ReflectionHelpers.getField<View>(fragment, "mRootView")
        ReflectionHelpers.setField(fragment, "mNote", unpublishedNote)
        ReflectionHelpers.setField(fragment, "mPublishNoteKey", unpublishedNote.simperiumKey)
        ReflectionHelpers.setField(
            fragment,
            "mPublishingSnackbar",
            Snackbar.make(rootView, R.string.unpublishing, Snackbar.LENGTH_INDEFINITE).apply { show() }
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "updatePublishedState",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        idle()

        val snackbarText = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        val snackbarAction = activity.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
        assertNotNull(snackbarText)
        assertNotNull(snackbarAction)
        assertEquals(activity.getString(R.string.unpublish_successful), snackbarText.text.toString())
        assertEquals(activity.getString(R.string.undo), snackbarAction.text.toString())
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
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
