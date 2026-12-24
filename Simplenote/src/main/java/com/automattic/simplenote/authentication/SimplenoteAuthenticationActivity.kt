package com.automattic.simplenote.authentication

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.SystemBarUtils
import com.automattic.simplenote.utils.WordPressUtils
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.android.AuthenticationActivity
import dagger.hilt.android.AndroidEntryPoint
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class SimplenoteAuthenticationActivity : AuthenticationActivity() {
    @Inject lateinit var accountRepository: AccountRepository

    private var completeMagicLinkViewModel: CompleteMagicLinkViewModel? = null
    private var authState: String? = null
    private var pendingDialog: AlertDialog? = null

    companion object {
        private const val STATE_AUTH_STATE = "STATE_AUTH_STATE"
        const val KEY_IS_MAGIC_LINK = "KEY_IS_MAGIC_LINK"
        const val KEY_MAGIC_LINK_AUTH_KEY = "KEY_MAGIC_LINK_AUTH_KEY"
        const val KEY_MAGIC_LINK_AUTH_CODE = "KEY_MAGIC_LINK_AUTH_CODE"

        @JvmStatic
        fun startNotesActivity(context: Context, showAnimation: Boolean) {
            val notesIntent = IntentUtils.maybeAliasedIntent(context.applicationContext)
            val flags = if (showAnimation) {
                Intent.FLAG_ACTIVITY_NO_ANIMATION and
                    (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
            }
            notesIntent.addFlags(flags)
            context.startActivity(notesIntent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Simperium owns this screen's layout, so it only takes the shared edge-to-edge path on
        // Android 15+, where the platform enforces it anyway.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            SystemBarUtils.applyEdgeToEdge(this)
            SystemBarUtils.applySystemBarAndCutoutPadding(
                findViewById(com.simperium.R.id.activity_authentication_root)
            )
        }

        if (RestoredNotes.isAwaitingSignIn(this)) {
            showRestoredNotesNotice()
        }

        val isMagicLink = intent.getBooleanExtra(KEY_IS_MAGIC_LINK, false)
        val authKey = intent.getStringExtra(KEY_MAGIC_LINK_AUTH_KEY)
        val authCode = intent.getStringExtra(KEY_MAGIC_LINK_AUTH_CODE)
        if (isMagicLink && authKey != null && authCode != null) {
            val viewModel = ViewModelProvider(this)[CompleteMagicLinkViewModel::class.java]
            completeMagicLinkViewModel = viewModel
            viewModel.magicLinkUiState.observe(this) { state ->
                when (state) {
                    is MagicLinkUiState.Success -> {
                        hideDialog()
                        LoginLinkRequests.clear(this)
                        AccountStreams.logInWithToken(accountRepository, state.email, state.token)

                        startNotesActivity(this, false)

                        AnalyticsTracker.track(
                            AnalyticsTracker.Stat.USER_CONFIRMED_LOGIN_LINK,
                            AnalyticsTracker.CATEGORY_USER,
                            "user_confirmed_login_link"
                        )

                        finish()
                    }

                    is MagicLinkUiState.Loading ->
                        showLoadingDialog(R.string.magic_link_complete_login_loading_message)

                    is MagicLinkUiState.Error -> {
                        hideDialog()
                        showDialogError(state.messageRes)
                    }

                    MagicLinkUiState.Waiting -> Unit
                }
            }
            viewModel.completeLogin(authKey, authCode, false)
        }
    }

    /**
     * Takes the tagline's place between the title and the buttons of Simperium's layout. It scrolls if it doesn't fit,
     * so the buttons stay where they are.
     */
    private fun showRestoredNotesNotice() {
        val tagline = findViewById<View>(com.simperium.R.id.text_subtitle)
        val root = tagline.parent as RelativeLayout
        var buttons = findViewById<View>(com.simperium.R.id.button_signup)
        while (buttons.parent !== root) {
            buttons = buttons.parent as View
        }
        // The buttons share a row without an id in landscape.
        if (buttons.id == View.NO_ID) {
            buttons.id = View.generateViewId()
        }

        val notice = TextView(this).apply {
            id = R.id.restored_notes_notice
            gravity = Gravity.CENTER
            setText(RestoredNotes.signInNotice(context))
            setTextColor(ContextCompat.getColor(context, com.simperium.R.color.text_title))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(com.simperium.R.dimen.text_subtitle))
        }
        val scroll = ScrollView(this).apply {
            isScrollbarFadingEnabled = false
            addView(notice)
        }
        // Simperium's landscape layout doesn't clip its children, which would draw the line over the buttons.
        val frame = FrameLayout(this).apply { addView(scroll) }
        val place = RelativeLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            addRule(RelativeLayout.BELOW, com.simperium.R.id.text_title)
            addRule(RelativeLayout.ABOVE, buttons.id)
        }
        tagline.visibility = View.GONE
        root.addView(frame, place)
    }

    override fun onPause() {
        pendingDialog?.dismiss()
        super.onPause()
    }

    override fun buttonSignupClicked() {
        startActivity(Intent(this, SimplenoteSignupActivity::class.java))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != WordPressUtils.OAUTH_ACTIVITY_CODE || data == null) {
            return
        }

        val authorizationResponse = AuthorizationResponse.fromIntent(data)
        val authorizationException = AuthorizationException.fromIntent(data)

        if (authorizationException != null) {
            val dataUri = data.data ?: return

            if (StrUtils.isSameStr(dataUri.getQueryParameter("code"), "1")) {
                showDialogError(R.string.wpcom_log_in_error_unverified)
            } else {
                showDialogError(R.string.wpcom_log_in_error_generic)
            }
        } else if (authorizationResponse != null) {
            // Save token and finish activity.
            val authSuccess = WordPressUtils.processAuthResponse(
                application as Simplenote,
                authorizationResponse,
                authState,
                true
            )

            if (!authSuccess) {
                showDialogError(R.string.wpcom_log_in_error_generic)
            } else {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.WPCC_LOGIN_SUCCEEDED,
                    AnalyticsTracker.CATEGORY_USER,
                    "wpcc_login_succeeded_signin_activity"
                )

                finish()
            }
        }
    }

    override fun onLoginSheetCanceled() {
        super.onLoginSheetCanceled()
    }

    override fun onLoginSheetEmailClicked() {
        val intent = Intent(this, SimplenoteSignupActivity::class.java)
        intent.putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        startActivity(intent)
        finish()
    }

    override fun buttonLoginClicked() {
        onLoginSheetEmailClicked()
    }

    override fun onLoginSheetOtherClicked() {
        val authRequestBuilder = WordPressUtils.getWordPressAuthorizationRequestBuilder()

        // Set unique state value.
        val state = "app-${UUID.randomUUID()}"
        authState = state
        authRequestBuilder.setState(state)

        val request = authRequestBuilder.build()
        val authService = AuthorizationService(this)
        val authIntent = authService.getAuthorizationRequestIntent(request)
        startActivityForResult(authIntent, WordPressUtils.OAUTH_ACTIVITY_CODE)

        AnalyticsTracker.track(
            AnalyticsTracker.Stat.WPCC_BUTTON_PRESSED,
            AnalyticsTracker.CATEGORY_USER,
            "wpcc_button_press_signin_activity"
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_AUTH_STATE, authState)
        super.onSaveInstanceState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)

        if (savedInstanceState.containsKey(STATE_AUTH_STATE)) {
            authState = savedInstanceState.getString(STATE_AUTH_STATE)
        }
    }

    private fun showLoadingDialog(@StringRes stringRes: Int) {
        val fragment = supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
        if (fragment == null) {
            val progressDialogFragment = SimplenoteProgressDialogFragment.newInstance(getString(stringRes))
            progressDialogFragment.setStyle(DialogFragment.STYLE_NO_TITLE, R.style.Simperium)
            progressDialogFragment.show(supportFragmentManager, SimplenoteProgressDialogFragment.TAG)
        }
    }

    private fun hideDialog() {
        val fragment = supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG) ?: return
        try {
            val progressDialogFragment = fragment as SimplenoteProgressDialogFragment
            if (!progressDialogFragment.isHidden) {
                progressDialogFragment.dismiss()
            }
        } catch (e: ClassCastException) {
            Log.e(AuthenticationActivity.TAG, "We have a class other than SimplenoteProgressDialogFragment", e)
        }
    }

    private fun showDialogError(@StringRes message: Int) {
        if (isFinishing || message == 0) {
            return
        }

        pendingDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.simperium_dialog_title_error)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                completeMagicLinkViewModel?.resetState()
            }
            .setOnDismissListener { pendingDialog = null }
            .show()

        AnalyticsTracker.track(
            AnalyticsTracker.Stat.WPCC_LOGIN_FAILED,
            AnalyticsTracker.CATEGORY_USER,
            "wpcc_login_failed_signin_activity"
        )
    }
}
