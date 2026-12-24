package com.automattic.simplenote

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWebView
import java.time.Duration

/** The Preview pane of the large screen layout handles links like the phone's Preview tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewPaneLinkTest {
    private lateinit var controller: ActivityController<NotesActivity>

    @Before
    fun openNotes() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun aPageThatNavigatesWithoutATapOpensNothing() {
        installBrowser()
        drainStartedActivities()

        tap("https://example.com/page", tapped = false)

        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test
    fun aTappedLinkThatNoAppOpensShowsTheLinkError() {
        installBrowser()
        shadowOf(controller.get().application).checkActivities(true)

        tap("example-app://page")

        val message = ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString()
        assertEquals(controller.get().getString(R.string.dialog_browser_exception_message), message)
    }

    @Test
    fun thePaneHasNoFileOrContentAccess() {
        assertFalse(webView().settings.allowFileAccess)
        assertFalse(webView().settings.allowContentAccess)
    }

    private fun webView(): WebView = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .single()
        .requireView()
        .findViewById(R.id.markdown)

    private fun tap(url: String, tapped: Boolean = true) {
        val request = object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = tapped
            override fun getMethod() = "GET"
            override fun getRequestHeaders(): Map<String, String> = emptyMap()
        }

        assertTrue(shadowOf(webView()).webViewClient.shouldOverrideUrlLoading(webView(), request))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    // BrowserUtils treats a browser as installed when something resolves a VIEW intent for the Simplenote site.
    private fun installBrowser() {
        val activity = controller.get()
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url))),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.browser"
                    name = "com.example.browser.Browser"
                }
            }
        )
    }

    private fun drainStartedActivities() {
        val application = shadowOf(controller.get().application)
        while (application.nextStartedActivity != null) Unit
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // The Simperium client loads a version 1 key store, which Robolectric refuses unless told otherwise.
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
