package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.MissingWordPressTokenException
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressUtils
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentStateRecoveryTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var wordPressUtils: MockedStatic<WordPressUtils>
    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private var controller: ActivityController<AppCompatActivity>? = null

    @Before
    fun setUp() {
        wordPressUtils = mockStatic(WordPressUtils::class.java, CALLS_REAL_METHODS)
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(true)
        wordPressUtils.`when`<Call?> { WordPressUtils.getSites(anyOrNull(), any()) }.thenReturn(null)
        wordPressUtils.`when`<Call?> {
            WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), any())
        }.thenReturn(null)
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
    fun newInstanceResolvesNoteFromBucketAndSurvivesRecreation() {
        val bucket = mock<Bucket<Note>>()
        val note = Note("note-key-123").apply { content = "Title\nBody" }
        whenever(bucket.get("note-key-123")).thenReturn(note)
        val entryPoint = mock<AppEntryPoint>()
        whenever(entryPoint.notesBucket()).thenReturn(bucket)

        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.`when`<AppEntryPoint> {
                EntryPointAccessors.fromApplication(any(), eq(AppEntryPoint::class.java))
            }.thenReturn(entryPoint)

            val activityController = buildActivity()
            val fragment = WordPressDialogFragment.newInstance("note-key-123")
            fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
            activityController.get().supportFragmentManager.executePendingTransactions()
            idle()

            val recreated = recreateActivity(activityController)
            val restoredFragment = recreated.get().supportFragmentManager
                .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as WordPressDialogFragment
            val dialog = restoredFragment.dialog as AlertDialog

            dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
            idle()

            wordPressUtils.verify {
                WordPressUtils.publishPost(
                    anyOrNull(),
                    eq("a.example.com"),
                    eq("Title"),
                    eq("\nBody"),
                    eq("publish"),
                    any(),
                )
            }
        }
    }

    @Test
    fun openingWithEmptyCacheShowsLoadingDisablesPostAndFetchesSitesOnlyOnce() {
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        val dialog = fragment.dialog as AlertDialog
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_sites_loading)!!.visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_list_view)!!.visibility)
        assertFalse(dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled)

        wordPressUtils.verify({ WordPressUtils.getSites(any(), any()) }, times(1))
    }

    @Test
    fun emptySitesResponseShowsEmptyStateAndKeepsPostDisabled() {
        val callback = argumentCaptor<Callback>()
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(1))
        callback.lastValue.onResponse(mock<Call>(), response(200, """{"sites":[]}"""))
        idle()

        val dialog = fragment.dialog as AlertDialog
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_sites_loading)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_sites_empty)!!.visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_list_view)!!.visibility)
        assertFalse(dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled)
    }

    @Test
    fun malformedSiteUrlIsSkippedWhileValidSitesRemainSelectable() {
        val callback = argumentCaptor<Callback>()
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(1))
        val body = """{"sites":[
            {"name":"Bad","URL":"http://bad host/"},
            {"name":"Good","URL":"https://good.example.com/blog"}
        ]}"""
        callback.lastValue.onResponse(mock<Call>(), response(200, body))
        idle()

        val dialog = fragment.dialog as AlertDialog
        val list = dialog.findViewById<ListView>(R.id.wp_dialog_list_view)!!
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(1, list.adapter.count)
        assertTrue(dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled)
    }

    @Test
    fun transientSiteFetchErrorKeepsCachedSitesShowsInlineBannerAndRetries() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val callback = argumentCaptor<Callback>()
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(1))
        callback.lastValue.onResponse(mock<Call>(), response(503, "{}"))
        idle()

        val dialog = fragment.dialog as AlertDialog
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_sites_error_banner)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<ListView>(R.id.wp_dialog_list_view)!!.visibility)
        assertNotNull(PrefUtils.getStringPref(context, PrefUtils.PREF_WORDPRESS_SITES, null))
        assertTrue(dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled)

        dialog.findViewById<View>(R.id.wp_dialog_sites_retry_button)!!.performClick()
        idle()

        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(2))
        callback.lastValue.onResponse(
            mock<Call>(),
            response(200, """{"sites":[{"name":"Blog A","URL":"https://a.example.com"}]}"""),
        )
        idle()

        assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_sites_error_banner)!!.visibility)
    }

    @Test
    fun forbiddenSiteFetchClearsCacheAndResetsToConnect() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val callback = argumentCaptor<Callback>()
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(1))
        callback.lastValue.onResponse(mock<Call>(), response(403, "{}"))
        idle()

        val dialog = fragment.dialog as AlertDialog
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_connect)!!.visibility)
        assertNull(PrefUtils.getStringPref(context, PrefUtils.PREF_WORDPRESS_SITES, null))
    }

    @Test
    fun recreatingInFieldsStatePreservesSelectedSiteAndDraftToggle() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"},{"name":"Blog B","URL":"b.example.com"}]""")
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        val dialog = fragment.dialog as AlertDialog
        val list = dialog.findViewById<ListView>(R.id.wp_dialog_list_view)!!
        list.setItemChecked(1, true)
        dialog.findViewById<CheckBox>(R.id.wp_dialog_draft_checkbox)!!.isChecked = true

        val recreated = recreateActivity(activityController)
        val restored = recreated.get().supportFragmentManager
            .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as WordPressDialogFragment
        val restoredDialog = restored.dialog as AlertDialog

        assertEquals(View.VISIBLE, restoredDialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(1, restoredDialog.findViewById<ListView>(R.id.wp_dialog_list_view)!!.checkedItemPosition)
        assertTrue(restoredDialog.findViewById<CheckBox>(R.id.wp_dialog_draft_checkbox)!!.isChecked)
    }

    @Test
    fun recreatingWhilePostingReturnsToTheFormAndAsksToCheckTheSite() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val activityController = buildActivity()
        val fragment = showWithNote(activityController)
        (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()

        val recreated = recreateActivity(activityController)
        val dialog = restoredDialog(recreated)

        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_section_posting)!!.visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_publish_interrupted)!!.visibility)
        assertTrue(dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled)

        val again = restoredDialog(recreateActivity(recreated))
        assertEquals(View.VISIBLE, again.findViewById<View>(R.id.wp_dialog_publish_interrupted)!!.visibility)
    }

    @Test
    fun postingAgainRemovesTheInterruptedMessage() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val bucket = mock<Bucket<Note>>()
        whenever(bucket.get("n")).thenReturn(Note("n").apply { content = "Title\nBody" })
        val entryPoint = mock<AppEntryPoint>()
        whenever(entryPoint.notesBucket()).thenReturn(bucket)

        mockStatic(EntryPointAccessors::class.java).use { accessors ->
            accessors.`when`<AppEntryPoint> {
                EntryPointAccessors.fromApplication(any(), eq(AppEntryPoint::class.java))
            }.thenReturn(entryPoint)
            val activityController = buildActivity()
            val fragment = WordPressDialogFragment.newInstance("n")
            fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
            activityController.get().supportFragmentManager.executePendingTransactions()
            idle()
            (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
            idle()
            val dialog = restoredDialog(recreateActivity(activityController))

            dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
            idle()
            val callback = argumentCaptor<Callback>()
            wordPressUtils.verify(
                { WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), callback.capture()) },
                times(2),
            )
            callback.lastValue.onFailure(mock<Call>(), IOException("offline"))
            idle()

            assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
            assertEquals(View.GONE, dialog.findViewById<View>(R.id.wp_dialog_publish_interrupted)!!.visibility)
        }
    }

    @Test
    fun recreatingInSuccessStatePreservesThePostUrl() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val activityController = buildActivity()
        val fragment = showWithNote(activityController)
        (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val callback = argumentCaptor<Callback>()
        wordPressUtils.verify {
            WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), callback.capture())
        }
        callback.lastValue.onResponse(mock<Call>(), response(200, """{"URL":"https://a.example.com/post-1"}"""))
        idle()

        val dialog = restoredDialog(recreateActivity(activityController))

        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_success)!!.visibility)
        assertEquals(
            context.getString(R.string.success, "https://a.example.com/post-1"),
            dialog.findViewById<TextView>(R.id.wp_dialog_success_summary)!!.text.toString(),
        )
        assertEquals(context.getString(R.string.done), dialog.getButton(Dialog.BUTTON_POSITIVE).text)
    }

    @Test
    fun oauthStateSurvivesRecreationAndPassesCsrfCheck() {
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(false)
        val serviceConfig = AuthorizationServiceConfiguration(
            Uri.parse("https://example.com/authorize"),
            Uri.parse("https://example.com/token"),
        )
        wordPressUtils.`when`<AuthorizationRequest.Builder> {
            WordPressUtils.getWordPressAuthorizationRequestBuilder()
        }.thenAnswer {
            AuthorizationRequest.Builder(serviceConfig, "client", ResponseTypeValues.CODE, Uri.parse("simplenote://auth"))
        }

        val activityController = buildActivity()
        val fragment = WordPressDialogFragment.newInstance("n")
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        val capturedState = arrayOf<String?>(null)
        mockConstruction(AuthorizationService::class.java) { service, _ ->
            whenever(service.getAuthorizationRequestIntent(any<AuthorizationRequest>())).thenAnswer { inv ->
                val req = inv.getArgument<AuthorizationRequest>(0)
                capturedState[0] = req.state
                Intent("test.AUTHORIZE")
            }
        }.use {
            (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
            idle()
        }
        assertNotNull(capturedState[0])
        val launched = shadowOf(activityController.get()).nextStartedActivityForResult

        val recreated = recreateActivity(activityController)
        val restored = recreated.get().supportFragmentManager
            .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as WordPressDialogFragment

        val authRequest = AuthorizationRequest.Builder(
            serviceConfig,
            "client",
            ResponseTypeValues.CODE,
            Uri.parse("simplenote://auth"),
        ).setState(capturedState[0]).build()
        val authResponse = AuthorizationResponse.Builder(authRequest)
            .setState(capturedState[0])
            .setAdditionalParameters(mapOf("user" to "u@example.com", "token" to "sp-tok", "wp_token" to "wp-tok"))
            .build()

        wordPressUtils.`when`<Boolean> {
            WordPressUtils.processAuthResponse(anyOrNull(), any(), eq(capturedState[0]), eq(false))
        }.thenReturn(true)
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(true)

        assertTrue(
            recreated.get().activityResultRegistry.dispatchResult(
                launched.requestCode,
                Activity.RESULT_OK,
                authResponse.toIntent(),
            )
        )
        idle()

        val restoredDialog = restored.dialog as AlertDialog
        assertEquals(View.VISIBLE, restoredDialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        wordPressUtils.verify({ WordPressUtils.getSites(any(), any()) }, times(1))
    }

    @Test
    fun closingTheDialogWhilePostingLeavesTheRequestRunning() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val activeCall = mock<Call>()
        wordPressUtils.`when`<Call?> {
            WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), any())
        }.thenReturn(activeCall)
        val activityController = buildActivity()
        val fragment = showWithNote(activityController)
        (fragment.dialog as AlertDialog).getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()

        fragment.dismiss()
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        verify(activeCall, never()).cancel()
    }

    @Test
    fun publishExitsPostingOnNullBodyEmpty200AndMissingToken() {
        saveSites("""[{"name":"Blog A","URL":"a.example.com"}]""")
        val activityController = buildActivity()
        val fragment = WordPressDialogFragment().apply {
            setNote(Note("n").apply { content = "Title\nBody" })
        }
        fragment.show(activityController.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        activityController.get().supportFragmentManager.executePendingTransactions()
        idle()

        val dialog = fragment.dialog as AlertDialog

        // 1. Response with null body (!hasBody)
        dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val cb1 = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), cb1.capture()) }, times(1))
        val nullBodyResponse = Response.Builder()
            .request(Request.Builder().url("https://public-api.wordpress.com/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .build()
        cb1.lastValue.onResponse(mock<Call>(), nullBodyResponse)
        idle()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(context.getString(R.string.network_error_message), ShadowToast.getTextOfLatestToast())

        // 2. HTTP 200 with empty JSON (missing URL)
        ShadowToast.reset()
        dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val cb2 = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), cb2.capture()) }, times(2))
        cb2.lastValue.onResponse(mock<Call>(), response(200, "{}"))
        idle()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(context.getString(R.string.network_error_message), ShadowToast.getTextOfLatestToast())

        // 3. Missing token failure
        ShadowToast.reset()
        dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val cb3 = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), cb3.capture()) }, times(3))
        cb3.lastValue.onFailure(mock<Call>(), MissingWordPressTokenException())
        idle()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.wp_dialog_section_fields)!!.visibility)
        assertEquals(context.getString(R.string.reconnect_to_wordpress), ShadowToast.getTextOfLatestToast())
    }

    private fun showWithNote(current: ActivityController<AppCompatActivity>): WordPressDialogFragment {
        val fragment = WordPressDialogFragment().apply {
            setNote(Note("n").apply { content = "Title\nBody" })
        }
        fragment.show(current.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        current.get().supportFragmentManager.executePendingTransactions()
        idle()
        return fragment
    }

    private fun restoredDialog(current: ActivityController<AppCompatActivity>): AlertDialog {
        val fragment = current.get().supportFragmentManager
            .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as WordPressDialogFragment
        return fragment.dialog as AlertDialog
    }

    private fun buildActivity(): ActivityController<AppCompatActivity> {
        controller?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
        val activityController = Robolectric.buildActivity(AppCompatActivity::class.java)
        activityController.get().setTheme(R.style.Theme_Simplestyle)
        controller = activityController
        activityController.setup()
        return activityController
    }

    private fun recreateActivity(
        current: ActivityController<AppCompatActivity>,
    ): ActivityController<AppCompatActivity> {
        val savedState = Bundle()
        current.saveInstanceState(savedState).pause().stop().destroy()
        val next = Robolectric.buildActivity(AppCompatActivity::class.java)
        next.get().setTheme(R.style.Theme_Simplestyle)
        controller = next
        next.create(savedState).start().postCreate(savedState).resume().visible()
        next.get().supportFragmentManager.executePendingTransactions()
        idle()
        return next
    }

    private fun saveSites(json: String) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PrefUtils.PREF_WORDPRESS_SITES, json).commit()
    }

    private fun response(code: Int, body: String): Response = Response.Builder()
        .request(Request.Builder().url("https://public-api.wordpress.com/").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
