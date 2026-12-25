package com.automattic.simplenote

import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatButton
import androidx.core.text.HtmlCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.FullScreenDialogFragment.FullScreenDialogContent
import com.automattic.simplenote.FullScreenDialogFragment.FullScreenDialogController
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountStatus
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AccountVerificationEmailHandler
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.NetworkUtils
import kotlin.math.ceil

/**
 * A [FullScreenDialogFragment] for reviewing an account and verifying an email address. When
 * an account has not been confirmed through a verification email link, the review account interface
 * is shown. If a verification email has been sent, the verify email interface is shown.
 */
class ReviewAccountVerifyEmailFragment : Fragment(), FullScreenDialogContent {
    private var buttonPrimary: AppCompatButton? = null
    private var buttonSecondary: AppCompatButton? = null
    private var dialogController: FullScreenDialogController? = null
    private var imageIcon: ImageView? = null
    private var email: String? = null
    private var progressSending: ProgressBar? = null
    private var textSubtitle: TextView? = null
    private var textTitle: TextView? = null
    private var hasSentEmail: Boolean = false
    private var isSendingEmail: Boolean = false
    private var resendCooldownTimer: CountDownTimer? = null
    private var cooldownEndElapsedRealtime: Long = 0L

    override fun onConfirmClicked(controller: FullScreenDialogController): Boolean = handleConfirm()

    private fun handleConfirm(): Boolean {
        if (isSendingEmail || (hasSentEmail && isCooldownActive())) {
            return false
        }

        val context = requireContext()
        if (!NetworkUtils.isNetworkAvailable(context)) {
            Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
            return false
        }

        setSendingState(true)
        sendVerificationEmail()
        return false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val layout = inflater.inflate(R.layout.fragment_review_account_verify_email, container, false)
        hasSentEmail = if (savedInstanceState != null && savedInstanceState.containsKey(STATE_HAS_SENT_EMAIL)) {
            savedInstanceState.getBoolean(STATE_HAS_SENT_EMAIL)
        } else {
            arguments?.getBoolean(EXTRA_SENT_EMAIL) == true
        }
        cooldownEndElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
        email = AccountStreams.accountRepository(requireContext()).userEmail()

        imageIcon = layout.findViewById<ImageView>(R.id.image).apply {
            setImageResource(if (hasSentEmail) R.drawable.ic_mail_24dp else R.drawable.ic_warning_24dp)
            contentDescription = getString(
                if (hasSentEmail) R.string.description_mail else R.string.description_warning,
            )
        }

        @StringRes val title = if (hasSentEmail) {
            R.string.fullscreen_verify_email_title
        } else {
            R.string.fullscreen_review_account_title
        }
        textTitle = layout.findViewById<TextView>(R.id.text_title).apply {
            setText(title)
        }

        @StringRes val subtitle = if (hasSentEmail) {
            R.string.fullscreen_verify_email_subtitle
        } else {
            R.string.fullscreen_review_account_subtitle
        }
        textSubtitle = layout.findViewById<TextView>(R.id.text_subtitle).apply {
            text = HtmlCompat.fromHtml(
                String.format(resources.getString(subtitle), email),
                HtmlCompat.FROM_HTML_MODE_LEGACY,
            )
        }

        progressSending = layout.findViewById(R.id.progress_sending)

        buttonPrimary = layout.findViewById<AppCompatButton>(R.id.button_primary).apply {
            setOnClickListener {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.VERIFICATION_CONFIRM_BUTTON_TAPPED,
                    AnalyticsTracker.CATEGORY_USER,
                    "verification_confirm",
                )
                handleConfirm()
            }
            visibility = if (hasSentEmail) View.GONE else View.VISIBLE
        }

        buttonSecondary = layout.findViewById<AppCompatButton>(R.id.button_secondary).apply {
            setOnClickListener {
                if (hasSentEmail) {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.VERIFICATION_RESEND_EMAIL_BUTTON_TAPPED,
                        AnalyticsTracker.CATEGORY_USER,
                        "verification_resend_email",
                    )
                    handleConfirm()
                } else {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.VERIFICATION_CHANGE_EMAIL_BUTTON_TAPPED,
                        AnalyticsTracker.CATEGORY_USER,
                        "verification_change_email",
                    )
                    BrowserUtils.launchBrowserOrShowError(requireContext(), URL_SETTINGS_REDIRECT)
                }
            }
            setText(
                if (hasSentEmail) {
                    R.string.fullscreen_verify_email_button_secondary
                } else {
                    R.string.fullscreen_review_account_button_secondary
                },
            )
        }

        if (hasSentEmail) {
            val remainingCooldownMs = cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()
            if (remainingCooldownMs > 0L) {
                startResendCooldown(remainingCooldownMs)
            }
        }

        return layout
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_HAS_SENT_EMAIL, hasSentEmail)
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, cooldownEndElapsedRealtime)
    }

    override fun onDestroyView() {
        resendCooldownTimer?.cancel()
        resendCooldownTimer = null
        buttonPrimary = null
        buttonSecondary = null
        imageIcon = null
        progressSending = null
        textSubtitle = null
        textTitle = null
        super.onDestroyView()
    }

    override fun onDismissClicked(controller: FullScreenDialogController): Boolean {
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.VERIFICATION_DISMISSED,
            AnalyticsTracker.CATEGORY_USER,
            "verification_dismissed",
        )
        return false
    }

    override fun onResume() {
        super.onResume()
        Handler(Looper.getMainLooper()).post { dismissIfVerified() }
    }

    override fun onViewCreated(controller: FullScreenDialogController) {
        dialogController = controller
    }

    private fun dismissIfVerified() {
        // Posted from onResume, so the fragment may be gone, with no context left to read.
        if (!isAdded || isRemoving) {
            return
        }

        // The lifecycle scope drops the result once the fragment dies; the guard re-runs at
        // delivery because the verification read now completes asynchronously.
        AccountStreams.verificationStatus(
            lifecycleScope,
            AccountStreams.accountRepository(requireContext()),
        ) { status ->
            if (isDetached || isRemoving) {
                return@verificationStatus
            }

            if (status is AccountStatus.Verified) {
                dialogController?.dismiss()
            }
        }
    }

    private fun sendVerificationEmail() {
        val mainHandler = Handler(Looper.getMainLooper())
        AccountNetworkUtils.makeSendVerificationEmailRequest(
            email.orEmpty(),
            object : AccountVerificationEmailHandler {
                override fun onSuccess(url: String) {
                    AppLog.add(AppLog.Type.AUTH, "Email sent (200 - $url)")
                    mainHandler.post {
                        if (!isAdded || view == null) {
                            return@post
                        }
                        isSendingEmail = false
                        progressSending?.visibility = View.GONE
                        buttonPrimary?.isEnabled = true
                        buttonPrimary?.setText(R.string.fullscreen_review_account_button_primary)
                        if (hasSentEmail) {
                            Toast.makeText(requireContext(), R.string.toast_email_sent, Toast.LENGTH_SHORT).show()
                        } else {
                            hasSentEmail = true
                            showVerifyEmail()
                        }
                        startResendCooldown(RESEND_COOLDOWN_MS)
                    }
                }

                override fun onFailure(e: Exception, url: String) {
                    AppLog.add(AppLog.Type.AUTH, "Verification email error (${e.message} - $url)")
                    mainHandler.post {
                        if (!isAdded || view == null) {
                            return@post
                        }
                        setSendingState(false)
                        Toast.makeText(
                            requireContext(),
                            R.string.verification_email_send_error,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            },
        )
    }

    private fun setSendingState(sending: Boolean) {
        isSendingEmail = sending
        progressSending?.visibility = if (sending) View.VISIBLE else View.GONE
        if (sending) {
            setActionsEnabled(false)
            if (hasSentEmail) {
                buttonSecondary?.setText(R.string.verification_email_sending)
            } else {
                buttonPrimary?.setText(R.string.verification_email_sending)
            }
        } else {
            buttonPrimary?.isEnabled = true
            buttonPrimary?.setText(R.string.fullscreen_review_account_button_primary)
            if (hasSentEmail) {
                val remainingCooldownMs = cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()
                if (remainingCooldownMs > 0L) {
                    buttonSecondary?.isEnabled = false
                    updateCooldownButtonLabel(remainingCooldownMs)
                } else {
                    buttonSecondary?.isEnabled = true
                    buttonSecondary?.setText(R.string.fullscreen_verify_email_button_secondary)
                }
            } else {
                buttonSecondary?.isEnabled = true
                buttonSecondary?.setText(R.string.fullscreen_review_account_button_secondary)
            }
        }
    }

    private fun isCooldownActive(): Boolean = cooldownEndElapsedRealtime > SystemClock.elapsedRealtime()

    private fun startResendCooldown(durationMs: Long) {
        resendCooldownTimer?.cancel()
        cooldownEndElapsedRealtime = SystemClock.elapsedRealtime() + durationMs
        buttonSecondary?.isEnabled = false
        updateCooldownButtonLabel(durationMs)
        resendCooldownTimer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                updateCooldownButtonLabel(millisUntilFinished)
            }

            override fun onFinish() {
                cooldownEndElapsedRealtime = 0L
                resendCooldownTimer = null
                if (hasSentEmail && !isSendingEmail) {
                    buttonSecondary?.isEnabled = true
                    buttonSecondary?.setText(R.string.fullscreen_verify_email_button_secondary)
                }
            }
        }.start()
    }

    private fun updateCooldownButtonLabel(millisRemaining: Long) {
        val secondsRemaining = ceil(millisRemaining / 1_000.0).toInt().coerceAtLeast(1)
        buttonSecondary?.text = getString(
            R.string.fullscreen_verify_email_button_secondary_cooldown,
            secondsRemaining,
        )
    }

    private fun setActionsEnabled(enabled: Boolean) {
        buttonPrimary?.isEnabled = enabled
        buttonSecondary?.isEnabled = enabled
    }

    private fun showVerifyEmail() {
        imageIcon?.setImageResource(R.drawable.ic_mail_24dp)
        imageIcon?.contentDescription = getString(R.string.description_mail)
        textTitle?.setText(R.string.fullscreen_verify_email_title)
        textSubtitle?.text = HtmlCompat.fromHtml(
            String.format(resources.getString(R.string.fullscreen_verify_email_subtitle), email),
            HtmlCompat.FROM_HTML_MODE_LEGACY,
        )
        buttonPrimary?.visibility = View.GONE
        buttonSecondary?.setText(R.string.fullscreen_verify_email_button_secondary)
    }

    companion object {
        const val EXTRA_SENT_EMAIL = "EXTRA_SENT_EMAIL"
        private const val STATE_HAS_SENT_EMAIL = "state_has_sent_email"
        private const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"
        internal const val RESEND_COOLDOWN_MS = 60_000L
        private const val COUNTDOWN_INTERVAL_MS = 1_000L

        private const val URL_SETTINGS_REDIRECT = "https://app.simplenote.com/settings/"

        @JvmStatic
        fun newBundle(hasSentEmail: Boolean): Bundle =
            Bundle().apply {
                putBoolean(EXTRA_SENT_EMAIL, hasSentEmail)
            }
    }
}
