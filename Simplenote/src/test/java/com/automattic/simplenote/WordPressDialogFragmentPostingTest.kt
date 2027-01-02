package com.automattic.simplenote

import android.app.Application
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressUtils
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.IOException

/**
 * Covers WordPressDialogFragment once the account is connected: how saved and fetched sites become the site list,
 * how a note is split and published, how each publish response is reported, and the copy and share buttons on the
 * success page. WordPressUtils is stubbed, so the OkHttp callbacks are driven by hand. Connecting (the authorization
 * result) is left to WordPressDialogFragmentAuthorizationResultTest in the T04B change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentPostingTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var wordPressUtils: MockedStatic<WordPressUtils>
    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private var controller: ActivityController<AppCompatActivity>? = null
    private lateinit var dialog: AlertDialog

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

    // Sites

    @Test
    fun savedSitesBecomeTheListWithTheFirstOneChecked() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"},{"name":"Blog B","URL":"b.example.com"}]""")
        show()

        val list = siteList()
        assertEquals(2, list.adapter.count)
        val firstRow = siteRowText(list, 0)
        assertTrue(firstRow, firstRow.startsWith("Blog A") && firstRow.contains("a.example.com"))
        assertEquals(0, list.checkedItemPosition)
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        assertEquals(context.getString(R.string.send_post), postButton().text)
    }

    @Test
    fun aSavedSiteWithoutANameRendersAsUntitled() {
        saveSites("""[{"URL":"a.example.com"}]""")
        show()

        assertEquals(context.getString(R.string.untitled_site), siteRowText(siteList(), 0))
    }

    @Test
    fun withoutSavedSitesTheSitesAreFetchedSavedAndListedByHost() {
        val callback = argumentCaptor<Callback>()
        show()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())

        callback.lastValue.onResponse(
            mock<Call>(),
            response(200, """{"sites":[{"name":"Blog A","URL":"https://a.example.com/path"}]}"""),
        )
        idle()

        val list = siteList()
        assertEquals(1, list.adapter.count)
        assertTrue(siteRowText(list, 0).contains("a.example.com"))
        val saved = JSONArray(PrefUtils.getStringPref(context, PrefUtils.PREF_WORDPRESS_SITES))
        assertEquals("a.example.com", saved.getJSONObject(0).getString("URL"))
    }

    @Test
    fun aRejectedSitesFetchForgetsTheSitesAndAsksToReconnect() {
        val callback = argumentCaptor<Callback>()
        show()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())
        saveSites("""[{"name":"Stale","URL":"stale.example.com"}]""")

        callback.lastValue.onResponse(mock<Call>(), response(400, "{}"))
        idle()

        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_connect).visibility)
        assertEquals(context.getString(R.string.connect_with_wordpress), postButton().text)
        assertNull(PrefUtils.getStringPref(context, PrefUtils.PREF_WORDPRESS_SITES, null))
    }

    @Test
    fun aFailedOrUnreadableSitesFetchShowsInlineErrorWithoutResettingToConnect() {
        val callback = argumentCaptor<Callback>()
        show()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())

        callback.lastValue.onFailure(mock<Call>(), IOException("offline"))
        idle()
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_sites_error_banner).visibility)
        assertFalse(postButton().isEnabled)

        show()
        val second = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), second.capture()) }, atLeastOnce())
        second.lastValue.onResponse(mock<Call>(), response(200, "not json"))
        idle()
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_sites_error_banner).visibility)
        assertFalse(postButton().isEnabled)

        show()
        val third = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), third.capture()) }, atLeastOnce())
        third.lastValue.onResponse(mock<Call>(), failingReadResponse(200))
        idle()
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_sites_error_banner).visibility)
        assertFalse(postButton().isEnabled)
    }

    @Test
    fun canceledSitesCallbacksDoNotUpdateTheDialog() {
        val callback = argumentCaptor<Callback>()
        show()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())

        val canceledCall = mock<Call> {
            on { isCanceled() }.thenReturn(true)
        }

        callback.lastValue.onFailure(canceledCall, IOException("canceled"))
        idle()
        assertEquals(View.GONE, section(R.id.wp_dialog_sites_error_banner).visibility)

        callback.lastValue.onResponse(
            canceledCall,
            response(200, """{"sites":[{"name":"Blog A","URL":"https://a.example.com"}]}"""),
        )
        idle()
        assertEquals(0, siteList().adapter?.count ?: 0)
        assertNull(PrefUtils.getStringPref(context, PrefUtils.PREF_WORDPRESS_SITES, null))

        callback.lastValue.onResponse(canceledCall, response(401, "{}"))
        idle()
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        assertEquals(View.GONE, section(R.id.wp_dialog_section_connect).visibility)
    }

    // Publishing

    // The body keeps the newline that follows the title line.
    @Test
    fun publishingSplitsTheTitleFromTheBodyAndShowsProgress() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        show(Note("n").apply {
            content = "# My Title\nThe body"
            isMarkdownEnabled = true
        })

        postButton().performClick()

        wordPressUtils.verify {
            WordPressUtils.publishPost(
                anyOrNull(), eq("a.example.com"), eq("My Title"), eq("\nThe body"), eq("publish"), any(),
            )
        }
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_posting).visibility)
        assertEquals(View.GONE, postButton().visibility)
    }

    @Test
    fun aSingleLineNoteIsPublishedAsADraftBodyWithoutATitle() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        show(Note("n").apply { content = "Just one line" })
        dialog.findViewById<CheckBox>(R.id.wp_dialog_draft_checkbox)!!.isChecked = true

        postButton().performClick()

        wordPressUtils.verify {
            WordPressUtils.publishPost(anyOrNull(), any(), eq(""), eq("Just one line"), eq("draft"), any())
        }
    }

    @Test
    fun anEmptyNoteIsNotPublished() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        show(Note("n").apply { content = "" })

        postButton().performClick()

        assertEquals(context.getString(R.string.empty_note_post), ShadowToast.getTextOfLatestToast())
        wordPressUtils.verify(
            { WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), any()) },
            never(),
        )
    }

    @Test
    fun aPublishedPostShowsItsLinkAndCanBeCopiedSharedAndClosed() {
        val callback = publish()

        callback.onResponse(mock<Call>(), response(200, """{"URL":"https://a.example.com/my-title"}"""))
        idle()

        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_success).visibility)
        assertEquals(context.getString(R.string.done), postButton().text)
        assertEquals(
            context.getString(R.string.success, "https://a.example.com/my-title"),
            dialog.findViewById<TextView>(R.id.wp_dialog_success_summary)!!.text.toString(),
        )
        analytics.verify {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.NOTE_SHARED_TO_WORDPRESS,
                AnalyticsTracker.CATEGORY_NOTE,
                "wordpress_note_share_success",
            )
        }

        dialog.findViewById<Button>(R.id.wp_dialog_copy_url)!!.performClick()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("https://a.example.com/my-title", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertEquals(context.getString(R.string.link_copied), ShadowToast.getTextOfLatestToast())

        dialog.findViewById<Button>(R.id.wp_dialog_share)!!.performClick()
        val chooser = shadowOf(controller!!.get()).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val share = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("https://a.example.com/my-title", share.getStringExtra(Intent.EXTRA_TEXT))

        postButton().performClick()
        idle()
        assertFalse(dialog.isShowing)
    }

    @Test
    fun aForbiddenPublishAsksToReconnect() {
        val callback = publish()

        callback.onResponse(mock<Call>(), response(403, "{}"))
        idle()

        assertEquals(context.getString(R.string.reconnect_to_wordpress), ShadowToast.getTextOfLatestToast())
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_connect).visibility)
    }

    @Test
    fun serverErrorsAndUnreadableResultsReturnToTheForm() {
        listOf(response(500, "{}"), response(200, "not json"), failingReadResponse(200)).forEach { failure ->
            ShadowToast.reset()
            val callback = publish()

            callback.onResponse(mock<Call>(), failure)
            idle()

            assertEquals(context.getString(R.string.network_error_message), ShadowToast.getTextOfLatestToast())
            assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
        }
    }

    @Test
    fun aNetworkFailureReturnsToTheForm() {
        val callback = publish()

        callback.onFailure(mock<Call>(), IOException("offline"))
        idle()

        assertEquals("A network error was encountered. Please try again.", ShadowToast.getTextOfLatestToast())
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields).visibility)
    }

    private fun publish(): Callback {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        show(Note("n").apply { content = "Title\nBody" })
        postButton().performClick()
        val callback = argumentCaptor<Callback>()
        wordPressUtils.verify(
            { WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), callback.capture()) },
            atLeastOnce(),
        )
        return callback.lastValue
    }

    private fun show(note: Note = Note("n").apply { content = "Title\nBody" }) {
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
        val activityController = Robolectric.buildActivity(AppCompatActivity::class.java)
        activityController.get().setTheme(R.style.Theme_Simplestyle)
        controller = activityController
        val activity = activityController.setup().get()
        val fragment = WordPressDialogFragment().apply { setNote(note) }
        fragment.show(activity.supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        dialog = fragment.dialog as AlertDialog
    }

    private fun saveSites(json: String) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PrefUtils.PREF_WORDPRESS_SITES, json).commit()
    }

    private fun siteList(): ListView = dialog.findViewById(R.id.wp_dialog_list_view)!!

    private fun siteRowText(list: ListView, position: Int): String =
        (list.adapter.getView(position, null, list) as TextView).text.toString()

    private fun section(id: Int): View = dialog.findViewById(id)!!

    private fun postButton(): Button = dialog.getButton(Dialog.BUTTON_POSITIVE)

    private fun response(code: Int, body: String): Response = Response.Builder()
        .request(Request.Builder().url("https://public-api.wordpress.com/").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun failingReadResponse(code: Int): Response {
        val failingBody = object : ResponseBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = 1L
            override fun source(): BufferedSource = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("read failed")
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()
        }
        return Response.Builder()
            .request(Request.Builder().url("https://public-api.wordpress.com/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("status")
            .body(failingBody)
            .build()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
