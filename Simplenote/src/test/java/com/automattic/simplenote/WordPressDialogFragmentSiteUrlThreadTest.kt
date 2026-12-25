package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.WordPressUtils
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentSiteUrlThreadTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var wordPressUtils: MockedStatic<WordPressUtils>
    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private var controller: ActivityController<AppCompatActivity>? = null

    @Before
    fun setUp() {
        wordPressUtils = mockStatic(WordPressUtils::class.java)
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(true)
        analytics = mockStatic(AnalyticsTracker::class.java)
    }

    @After
    fun tearDown() {
        analytics.close()
        wordPressUtils.close()
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun aMalformedSiteUrlIsSkippedAndUpdatesViewsOnlyOnceTheMainLooperRuns() {
        val callback = argumentCaptor<Callback>()
        val dialog = show()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())
        val connect = dialog.findViewById<View>(R.id.wp_dialog_section_connect)!!
        val fields = dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!
        val loading = dialog.findViewById<View>(R.id.wp_dialog_sites_loading)!!
        val empty = dialog.findViewById<View>(R.id.wp_dialog_sites_empty)!!
        assertEquals(View.VISIBLE, fields.visibility)
        assertEquals(View.VISIBLE, loading.visibility)

        val body = """{"sites":[{"name":"Bad","URL":"http://bad host/"}]}"""
        val worker = Thread { callback.lastValue.onResponse(mock<Call>(), response(body)) }
        worker.start()
        worker.join()

        // Background thread must not mutate views before main looper runs
        assertEquals(View.VISIBLE, loading.visibility)
        assertEquals(View.GONE, empty.visibility)
        assertEquals(View.GONE, connect.visibility)

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(View.VISIBLE, fields.visibility)
        assertEquals(View.GONE, connect.visibility)
        assertEquals(View.GONE, loading.visibility)
        assertEquals(View.VISIBLE, empty.visibility)
    }

    private fun show(): AlertDialog {
        val activityController = Robolectric.buildActivity(AppCompatActivity::class.java)
        activityController.get().setTheme(R.style.Theme_Simplestyle)
        controller = activityController
        val activity = activityController.setup().get()
        val fragment = WordPressDialogFragment().apply { setNote(Note("n").apply { content = "Title\nBody" }) }
        fragment.show(activity.supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activity.supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
        return fragment.dialog as AlertDialog
    }

    private fun response(body: String): Response = Response.Builder()
        .request(Request.Builder().url("https://public-api.wordpress.com/").build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()
}
