package com.automattic.simplenote

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.PrefUtils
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowWebView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentMarkdownWebViewTest {
    private lateinit var application: Simplenote
    private var controller: ActivityController<NotesActivity>? = null

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    @Suppress("DEPRECATION")
    fun largeLandscapePreviewWebViewAppliesFullHardeningAndBlocksSubresources() {
        val opened = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controller = opened
        shadowOf(Looper.getMainLooper()).idle()

        val activity = opened.get()
        installBrowser(activity)

        val editorFragment = activity.supportFragmentManager.fragments
            .filterIsInstance<NoteEditorFragment>()
            .single()
        val webView = editorFragment.requireView().findViewById<WebView>(R.id.markdown)
        assertNotNull("Large-landscape NoteEditorFragment must inflate its preview WebView", webView)

        assertFalse(webView.settings.javaScriptEnabled)
        assertTrue(webView.settings.blockNetworkLoads)
        assertFalse(webView.settings.loadsImagesAutomatically)
        assertFalse(webView.settings.allowContentAccess)
        assertFalse(webView.settings.allowFileAccess)
        assertFalse(webView.settings.saveFormData)

        val client = shadowOf(webView).webViewClient
        val blocked = client.shouldInterceptRequest(
            webView,
            request("https://example.invalid/pixel.png", isForMainFrame = false, hasGesture = false)
        )
        assertNotNull(blocked)
        assertEquals(403, blocked!!.statusCode)

        assertTrue(client.shouldOverrideUrlLoading(webView, request("https://example.com/auto", hasGesture = false)))
        assertNull(shadowOf(activity.application).nextStartedActivity)

        assertTrue(client.shouldOverrideUrlLoading(webView, request("javascript:alert(1)", hasGesture = true)))
        assertNull(shadowOf(activity.application).nextStartedActivity)

        assertTrue(client.shouldOverrideUrlLoading(webView, request("https://example.com/page", hasGesture = true)))
        val started = shadowOf(activity.application).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://example.com/page"), started.data)
    }

    private fun installBrowser(activity: NotesActivity) {
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url))),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.browser"
                    name = "com.example.browser.Browser"
                }
            },
        )
    }

    private fun request(
        url: String,
        isForMainFrame: Boolean = true,
        hasGesture: Boolean = true
    ): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = isForMainFrame
        override fun isRedirect() = false
        override fun hasGesture() = hasGesture
        override fun getMethod() = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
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
