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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressUtils
import net.openid.appauth.AuthorizationException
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.MockedStatic
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** A token WordPress.com rejected stays stored, so Connect has to stay until a sign-in brings another one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentReconnectTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val serviceConfig = AuthorizationServiceConfiguration(
        Uri.parse("https://example.com/authorize"),
        Uri.parse("https://example.com/token"),
    )
    private lateinit var wordPressUtils: MockedStatic<WordPressUtils>
    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private lateinit var authServices: MockedConstruction<AuthorizationService>
    private lateinit var controller: ActivityController<AppCompatActivity>

    @Before
    fun setUp() {
        wordPressUtils = mockStatic(WordPressUtils::class.java, CALLS_REAL_METHODS)
        wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(any()) }.thenReturn(true)
        wordPressUtils.`when`<Call?> { WordPressUtils.getSites(anyOrNull(), any()) }.thenReturn(null)
        wordPressUtils.`when`<Call?> {
            WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), any())
        }.thenReturn(null)
        wordPressUtils.`when`<Boolean> {
            WordPressUtils.processAuthResponse(anyOrNull(), any(), anyOrNull(), any())
        }.thenReturn(true)
        wordPressUtils.`when`<AuthorizationRequest.Builder> {
            WordPressUtils.getWordPressAuthorizationRequestBuilder()
        }.thenAnswer { authorizationRequest() }
        analytics = mockStatic(AnalyticsTracker::class.java)
        authServices = mockConstruction(AuthorizationService::class.java) { service, _ ->
            whenever(service.getAuthorizationRequestIntent(any<AuthorizationRequest>()))
                .thenReturn(Intent("test.AUTHORIZE"))
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PrefUtils.PREF_WORDPRESS_SITES, SAVED_SITES).commit()

        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        controller.setup()
        val fragment = WordPressDialogFragment().apply {
            setNote(Note("n").apply { content = "Title\nBody" })
        }
        fragment.show(controller.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        controller.get().supportFragmentManager.executePendingTransactions()
        idle()
    }

    @After
    fun tearDown() {
        if (!controller.get().isDestroyed) controller.pause().stop().destroy()
        authServices.close()
        analytics.close()
        wordPressUtils.close()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun connectStaysOnResumeAfterTheSiteListIsRejected() {
        rejectSiteList()

        leaveAndReturn()

        assertAsksToConnect()
    }

    @Test
    fun connectStaysOnResumeAfterAPublishIsRejected() {
        rejectPublish(401)

        leaveAndReturn()

        assertAsksToConnect()
    }

    @Test
    fun connectStaysAfterACancelledSignInFollowingARejectedSiteList() {
        rejectSiteList()

        cancelSignIn()

        assertAsksToConnect()
    }

    @Test
    fun connectStaysAfterACancelledSignInFollowingARejectedPublish() {
        rejectPublish(403)

        cancelSignIn()

        assertAsksToConnect()
    }

    @Test
    fun connectStaysThroughRecreationAfterARejectedPublish() {
        rejectPublish(403)

        recreate()

        assertAsksToConnect()
    }

    @Test
    fun aNewTokenAfterRecreationLoadsTheSitesAndKeepsTheChoices() {
        val list = dialog().findViewById<ListView>(R.id.wp_dialog_list_view)!!
        list.setItemChecked(1, true)
        list.performItemClick(null, 1, 1L)
        dialog().findViewById<CheckBox>(R.id.wp_dialog_draft_checkbox)!!.isChecked = true
        rejectSiteList()
        recreate()
        assertAsksToConnect()

        signIn(mapOf("wp_token" to "new-token"))
        val callback = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, times(2))
        callback.lastValue.onResponse(mock<Call>(), response(200, SITES_RESPONSE))
        idle()

        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields))
        assertEquals(1, dialog().findViewById<ListView>(R.id.wp_dialog_list_view)!!.checkedItemPosition)
        assertTrue(dialog().findViewById<CheckBox>(R.id.wp_dialog_draft_checkbox)!!.isChecked)
        leaveAndReturn()
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_fields))
    }

    @Test
    fun aSignInThatBringsNoWordPressTokenStaysOnConnect() {
        rejectPublish(401)

        signIn(emptyMap())

        assertAsksToConnect()
    }

    @Test
    fun aPublishThatFailsAfterTheSiteListWasRejectedEndsOnConnect() {
        val sites = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), sites.capture()) }, atLeastOnce())
        val publish = publish()

        sites.lastValue.onResponse(mock<Call>(), response(400, "{}"))
        publish.onResponse(mock<Call>(), response(400, "{}"))
        idle()

        assertAsksToConnect()
    }

    private fun rejectSiteList() {
        val callback = argumentCaptor<Callback>()
        wordPressUtils.verify({ WordPressUtils.getSites(any(), callback.capture()) }, atLeastOnce())
        callback.lastValue.onResponse(mock<Call>(), response(400, """{"error":"invalid_token"}"""))
        idle()
        assertAsksToConnect()
    }

    private fun rejectPublish(code: Int) {
        publish().onResponse(mock<Call>(), response(code, "{}"))
        idle()
        assertAsksToConnect()
    }

    private fun publish(): Callback {
        dialog().getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val callback = argumentCaptor<Callback>()
        wordPressUtils.verify { WordPressUtils.publishPost(anyOrNull(), any(), any(), any(), any(), callback.capture()) }
        return callback.lastValue
    }

    private fun assertAsksToConnect() {
        assertEquals(View.VISIBLE, section(R.id.wp_dialog_section_connect))
        assertEquals(View.GONE, section(R.id.wp_dialog_section_fields))
        assertEquals(
            context.getString(R.string.connect_with_wordpress),
            dialog().getButton(Dialog.BUTTON_POSITIVE).text,
        )
    }

    private fun leaveAndReturn() {
        controller.pause().stop().restart().start().resume()
        idle()
    }

    private fun recreate() {
        val state = Bundle()
        controller.saveInstanceState(state).pause().stop().destroy()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        controller.create(state).start().postCreate(state).resume().visible()
        controller.get().supportFragmentManager.executePendingTransactions()
        idle()
    }

    private fun cancelSignIn() {
        val data = AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.toIntent()
        finishSignIn(Activity.RESULT_CANCELED) { data }
    }

    private fun signIn(parameters: Map<String, String>) {
        finishSignIn(Activity.RESULT_OK) {
            AuthorizationResponse.Builder(authorizationRequest().build())
                .setAdditionalParameters(parameters)
                .build()
                .toIntent()
        }
    }

    private fun finishSignIn(resultCode: Int, data: () -> Intent) {
        dialog().getButton(Dialog.BUTTON_POSITIVE).performClick()
        idle()
        val launched = shadowOf(controller.get()).nextStartedActivityForResult
        controller.pause().stop()
        assertTrue(controller.get().activityResultRegistry.dispatchResult(launched.requestCode, resultCode, data()))
        controller.restart().start().resume()
        idle()
    }

    private fun authorizationRequest() = AuthorizationRequest.Builder(
        serviceConfig,
        "client",
        ResponseTypeValues.CODE,
        Uri.parse("simplenote://auth"),
    )

    private fun dialog(): AlertDialog {
        val fragment = controller.get().supportFragmentManager
            .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as WordPressDialogFragment
        return fragment.dialog as AlertDialog
    }

    private fun section(id: Int): Int = dialog().findViewById<View>(id)!!.visibility

    private fun response(code: Int, body: String): Response = Response.Builder()
        .request(Request.Builder().url("https://public-api.wordpress.com/").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val SAVED_SITES = """[{"name":"Blog A","URL":"a.example.com"},{"name":"Blog B","URL":"b.example.com"}]"""
        const val SITES_RESPONSE = """{"sites":[
            {"name":"Blog A","URL":"https://a.example.com"},
            {"name":"Blog B","URL":"https://b.example.com"}
        ]}"""
    }
}
