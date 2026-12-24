package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteMarkdownWarmUpTest {

    private var controller: ActivityController<NoteEditorActivity>? = null
    private lateinit var activity: NoteEditorActivity

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        ReflectionHelpers.setStaticField(NoteMarkdownFragment::class.java, "sIsPreviewWarm", false)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun theFirstMarkdownNoteOfALaunchLoadsAnEmptyPage() {
        open("first", "# Heading")

        advance(499)
        assertNull(loaded())
        advance(1)

        assertTrue("Nothing of the note", loaded()!!.endsWith("</head><body></body></html>"))
    }

    @Test
    fun theEmptyPageHasTheThemesBackground() {
        open("themed", "# Heading")
        advance(500)

        val css = activity.assets.open(ThemeUtils.getCssFromStyle(activity)).bufferedReader().readText()
        assertTrue(loaded()!!.contains(css.trim()))
    }

    @Test
    fun theEmptyPageFinishingRestoresNoScrollPlace() {
        open("place", "# Heading")
        val preferences = activity.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)
        preferences.edit().putInt("place", 120).apply()
        advance(5_000)
        val webView = activity.findViewById<WebView>(R.id.markdown)
        val mainLooper = shadowOf(Looper.getMainLooper())

        // A WebView reports the empty page as about:blank, like a real one.
        shadowOf(webView).webViewClient.onPageFinished(webView, "about:blank")

        assertEquals("Nothing is scheduled", Duration.ZERO, mainLooper.nextScheduledTaskTime)
        assertEquals(120, preferences.getInt("place", 0))
    }

    @Test
    fun theRealPageAfterTheEmptyOneStillRestoresItsScrollPlace() {
        open("restored", "# Heading")
        advance(5_000)
        val webView = activity.findViewById<WebView>(R.id.markdown)
        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = 1
        waitUntil("Preview shows the note") { loaded()?.contains("<h1>Heading</h1>") == true }
        advance(5_000)
        val mainLooper = shadowOf(Looper.getMainLooper())

        // The empty page's own report never came; the real one's still counts.
        shadowOf(webView).webViewClient.onPageFinished(webView, "about:blank")

        assertTrue("The restore is scheduled", mainLooper.nextScheduledTaskTime > Duration.ZERO)
    }

    @Test
    fun leavingBeforeTheDelayIsOverLoadsNothing() {
        open("left", "# Heading")
        val webView = activity.findViewById<WebView>(R.id.markdown)
        advance(250)

        controller!!.pause().stop().destroy()
        controller = null
        advance(5_000)

        assertNull(shadowOf(webView).lastLoadDataWithBaseURL)
    }

    @Test
    fun markdownSwitchedOffAndOnAgainWithinTheDelayStillShowsTheNote() {
        open("switched", "# Heading")

        chooseMarkdown()
        advance(250)
        chooseMarkdown()
        advance(5_000)
        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = 1

        waitUntil("Preview shows the note") { loaded()?.contains("<h1>Heading</h1>") == true }
    }

    @Test
    fun aTapBeforeTheDelayIsOverIsNotFollowedByAnEmptyPage() {
        open("tapped", "# Heading")

        activity.findViewById<NoteEditorViewPager>(R.id.pager).currentItem = 1
        waitUntil("Preview shows the note") { loaded()?.contains("<h1>Heading</h1>") == true }
        advance(5_000)

        assertTrue(loaded()!!.contains("<h1>Heading</h1>"))
    }

    private fun open(key: String, content: String, isMarkdown: Boolean = true) {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.isMarkdownEnabled = isMarkdown
        note.modificationDate = Calendar.getInstance()
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
            .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdown)
        val built = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        controller = built
        activity = built.get()
        val editor = ReflectionHelpers.getField<NoteEditorFragment>(activity, "mNoteEditorFragment")
        // The note is read off the main thread. Time stands still meanwhile, so the delay has not started to pass.
        waitUntil("the editor shows the note") {
            ReflectionHelpers.getField<Note?>(activity, "mNote") != null &&
                !ReflectionHelpers.getField<Boolean>(editor, "mIsLoadingNote") &&
                ReflectionHelpers.getField<SimplenoteEditText>(editor, "mContentEditText").length() > 0
        }
    }

    private fun chooseMarkdown() {
        idle()
        assertTrue(shadowOf(activity).clickMenuItem(R.id.menu_markdown))
        idle()
    }

    private fun loaded(): String? = shadowOf(activity.findViewById<WebView>(R.id.markdown)).lastLoadDataWithBaseURL?.data

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.nanoTime() < deadline)
            idle()
            Thread.sleep(10)
        }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // Simperium's trust store is BKS version 1, which newer JDKs only read when asked to.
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
