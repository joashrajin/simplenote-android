package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowWebView
import java.time.Duration

/** The phone's preview keeps its place when the phone is turned and turned back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteMarkdownPositionTest {
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun installWebView() {
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun aWindowThatClampedThePreviewGoesBackToTheSavedPosition() {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Position"
        note.isMarkdownEnabled = true
        note.isPreviewEnabled = true
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        val preferences = application.getSharedPreferences(
            Simplenote.SCROLL_POSITION_PREFERENCES,
            Context.MODE_PRIVATE
        )
        waitUntil("the preview is not there") { preview()?.view is NestedScrollView }
        val viewport = preview()!!.requireView() as NestedScrollView
        val content = viewport.getChildAt(0)
        setHeight(content, TALL)
        waitUntil("the preview saves no position") {
            viewport.scrollTo(0, 0)
            viewport.scrollTo(0, POSITION)
            preferences.getInt(NOTE_KEY, 0) == POSITION
        }

        // The Edit tab writes the same preference.
        preferences.edit().putInt(NOTE_KEY, 0).commit()

        setHeight(content, SHORT)
        preview()!!.onConfigurationChanged(Configuration(application.resources.configuration))
        idle()
        assertTrue(viewport.scrollY < POSITION)
        setHeight(content, TALL)

        assertEquals(POSITION, viewport.scrollY)
    }

    private fun preview() = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteMarkdownFragment>()
        .firstOrNull()

    private fun setHeight(content: View, height: Int) {
        content.minimumHeight = height
        content.requestLayout()
        idle()
        content.viewTreeObserver.dispatchOnPreDraw()
        idle()
    }

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue(message, System.currentTimeMillis() < deadline)
            idle()
            Thread.sleep(20)
        }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val NOTE_KEY = "preview-position-test-note"
        private const val POSITION = 5000
        private const val TALL = 9000
        private const val SHORT = 3000
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private var previousBksSetting: String? = null

        @BeforeClass
        @JvmStatic
        fun allowBksV1() {
            previousBksSetting = System.getProperty(BKS_V1_PROPERTY)
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @AfterClass
        @JvmStatic
        fun restoreBksV1() {
            previousBksSetting?.let { System.setProperty(BKS_V1_PROPERTY, it) }
                ?: System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
