package com.automattic.simplenote

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.appcompat.widget.AppCompatCheckedTextView
import androidx.core.content.edit
import androidx.core.text.HtmlCompat
import androidx.preference.PreferenceManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.MissingWordPressTokenException
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressOAuthResult
import com.automattic.simplenote.utils.WordPressUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.EntryPointAccessors
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.wordpress.passcodelock.AppLockManager
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

class WordPressDialogFragment : AppCompatDialogFragment() {
    companion object {
        const val DIALOG_TAG = "wordpress_dialog"
        private const val ARG_NOTE_KEY = "note_key"
        private const val STATE_AUTH_STATE = "state_auth_state"
        private const val STATE_DIALOG_STATUS = "state_dialog_status"
        private const val STATE_POST_URL = "state_post_url"
        private const val STATE_SELECTED_SITE_URL = "state_selected_site_url"
        private const val STATE_SELECTED_SITE_POSITION = "state_selected_site_position"
        private const val STATE_IS_DRAFT_CHECKED = "state_is_draft_checked"
        private const val STATE_SITES_ERROR_MESSAGE = "state_sites_error_message"
        private const val STATE_PUBLISH_INTERRUPTED = "state_publish_interrupted"
        private const val STATE_TOKEN_REJECTED = "state_token_rejected"
        private const val API_FIELD_URL = "URL"
        private const val API_FIELD_NAME = "name"
        private const val API_FIELD_SITES = "sites"

        @JvmStatic
        fun newInstance(noteKey: String): WordPressDialogFragment = WordPressDialogFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_NOTE_KEY, noteKey)
            }
        }
    }

    private lateinit var mConnectSection: View
    private lateinit var mPostingSection: View
    private lateinit var mFieldsSection: View
    private lateinit var mSuccessSection: View
    private lateinit var mSitesErrorBanner: View
    private lateinit var mSitesErrorText: TextView
    private lateinit var mSitesRetryButton: MaterialButton
    private lateinit var mSitesLoadingView: View
    private lateinit var mSitesEmptyView: TextView
    private lateinit var mDraftContainer: View
    private lateinit var mPublishInterruptedView: View
    private lateinit var mListView: ListView
    private lateinit var mDraftCheckbox: CheckBox
    private lateinit var mPostSuccessTextView: TextView
    private lateinit var mPostButton: Button
    private lateinit var mCancelButton: Button
    private var mPostUrl: String? = null

    private var mSitesArray = JSONArray()
    private var mNote: Note? = null
    private var mAuthState: String? = null
    private var mDialogStatus: DialogStatus? = null
    private var mSelectedSiteUrl: String? = null
    private var mSelectedSitePosition: Int = ListView.INVALID_POSITION
    private var mIsDraftChecked: Boolean = false
    private var mSitesErrorMessage: String? = null
    private var mIsFetchingSites: Boolean = false
    private var mHasRequestedSites: Boolean = false
    private var mActiveSitesCall: Call? = null
    private var mPublishInterrupted: Boolean = false

    // The rejected token stays stored, so having one doesn't mean the account is connected
    private var mIsTokenRejected: Boolean = false

    // Registered as a property so it exists before the dialog is STARTED.
    private val authorizationLauncher = registerForActivityResult(StartActivityForResult(), ::onAuthorizationResult)

    private enum class DialogStatus {
        CONNECT,
        FIELDS,
        POSTING,
        SUCCESS
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            mAuthState = savedInstanceState.getString(STATE_AUTH_STATE)
            mPostUrl = savedInstanceState.getString(STATE_POST_URL)
            mSelectedSiteUrl = savedInstanceState.getString(STATE_SELECTED_SITE_URL)
            mSelectedSitePosition = savedInstanceState.getInt(STATE_SELECTED_SITE_POSITION, ListView.INVALID_POSITION)
            mIsDraftChecked = savedInstanceState.getBoolean(STATE_IS_DRAFT_CHECKED, false)
            mSitesErrorMessage = savedInstanceState.getString(STATE_SITES_ERROR_MESSAGE)
            val savedStatus = savedInstanceState.getString(STATE_DIALOG_STATUS)
            mDialogStatus = savedStatus?.let { name ->
                DialogStatus.entries.firstOrNull { it.name == name }
            }
            mPublishInterrupted = savedInstanceState.getBoolean(STATE_PUBLISH_INTERRUPTED, false)
            mIsTokenRejected = savedInstanceState.getBoolean(STATE_TOKEN_REJECTED, false)
            // No new instance hears from the request the spinner waited for, and the post may already exist.
            if (mDialogStatus == DialogStatus.POSTING) {
                mDialogStatus = DialogStatus.FIELDS
                mPublishInterrupted = true
            }
        }

        resolveNote()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (::mDraftCheckbox.isInitialized) {
            mIsDraftChecked = mDraftCheckbox.isChecked
        }
        if (::mListView.isInitialized) {
            val checkedPosition = mListView.checkedItemPosition
            if (checkedPosition in 0 until mSitesArray.length()) {
                mSelectedSitePosition = checkedPosition
                mSelectedSiteUrl = mSitesArray.optJSONObject(checkedPosition)?.optString(API_FIELD_URL)
            }
        }

        outState.putString(STATE_AUTH_STATE, mAuthState)
        outState.putString(STATE_DIALOG_STATUS, mDialogStatus?.name)
        outState.putString(STATE_POST_URL, mPostUrl)
        outState.putString(STATE_SELECTED_SITE_URL, mSelectedSiteUrl)
        outState.putInt(STATE_SELECTED_SITE_POSITION, mSelectedSitePosition)
        outState.putBoolean(STATE_IS_DRAFT_CHECKED, mIsDraftChecked)
        outState.putString(STATE_SITES_ERROR_MESSAGE, mSitesErrorMessage)
        outState.putBoolean(STATE_PUBLISH_INTERRUPTED, mPublishInterrupted)
        outState.putBoolean(STATE_TOKEN_REJECTED, mIsTokenRejected)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = View.inflate(activity, R.layout.dialog_wordpress_post, null)
        mConnectSection = view.findViewById(R.id.wp_dialog_section_connect)
        mPostingSection = view.findViewById(R.id.wp_dialog_section_posting)
        mFieldsSection = view.findViewById(R.id.wp_dialog_section_fields)
        mSuccessSection = view.findViewById(R.id.wp_dialog_section_success)
        mSitesErrorBanner = view.findViewById(R.id.wp_dialog_sites_error_banner)
        mSitesErrorText = view.findViewById(R.id.wp_dialog_sites_error_text)
        mSitesRetryButton = view.findViewById(R.id.wp_dialog_sites_retry_button)
        mSitesLoadingView = view.findViewById(R.id.wp_dialog_sites_loading)
        mSitesEmptyView = view.findViewById(R.id.wp_dialog_sites_empty)
        mDraftContainer = view.findViewById(R.id.wp_dialog_draft_container)
        mPublishInterruptedView = view.findViewById(R.id.wp_dialog_publish_interrupted)

        mListView = view.findViewById(R.id.wp_dialog_list_view)
        mDraftCheckbox = view.findViewById(R.id.wp_dialog_draft_checkbox)
        mDraftCheckbox.isChecked = mIsDraftChecked
        mDraftCheckbox.setOnCheckedChangeListener { _, isChecked ->
            mIsDraftChecked = isChecked
        }

        mListView.setOnItemClickListener { _, _, position, _ ->
            mSelectedSitePosition = position
            mSelectedSiteUrl = mSitesArray.optJSONObject(position)?.optString(API_FIELD_URL)
            updatePostButtonState()
        }

        mSitesRetryButton.setOnClickListener {
            mSitesErrorMessage = null
            fetchSitesFromAPI()
        }

        val copyUrlButton = view.findViewById<Button>(R.id.wp_dialog_copy_url)
        val shareUrlButton = view.findViewById<Button>(R.id.wp_dialog_share)
        mPostSuccessTextView = view.findViewById(R.id.wp_dialog_success_summary)
        if (!mPostUrl.isNullOrEmpty()) {
            mPostSuccessTextView.text = getString(R.string.success, mPostUrl)
        }

        copyUrlButton.setOnClickListener {
            val currentActivity = activity ?: return@setOnClickListener

            val clipboard =
                currentActivity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
            if (clipboard != null) {
                val clip = ClipData.newPlainText("Simplenote", mPostUrl)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(requireContext(), R.string.link_copied, Toast.LENGTH_SHORT).show()
            }
        }

        shareUrlButton.setOnClickListener {
            if (activity == null) {
                return@setOnClickListener
            }

            val share = Intent(Intent.ACTION_SEND)
            share.type = "text/plain"
            share.putExtra(Intent.EXTRA_TEXT, mPostUrl)

            startActivity(Intent.createChooser(share, getString(R.string.wordpress_post_link)))
        }

        return if (activity != null) {
            MaterialAlertDialogBuilder(requireContext())
                .setView(view)
                .setTitle(R.string.post_to_wordpress)
                .setPositiveButton(R.string.send_post, null)
                .setNegativeButton(R.string.cancel, null)
                .create()
        } else {
            super.onCreateDialog(savedInstanceState)
        }
    }

    override fun onStart() {
        super.onStart()
        followPasscodeLock()
    }

    override fun onResume() {
        super.onResume()
        followPasscodeLock()

        if (isOpenWithoutPasscode()) {
            dismissAllowingStateLoss()
            return
        }

        // Get the alert dialog buttons, so we can set their visibility and titles
        val alertDialog = dialog as AlertDialog?
        if (alertDialog != null) {
            mPostButton = alertDialog.getButton(Dialog.BUTTON_POSITIVE)
            mPostButton.setOnClickListener(onPostClickListener)
            mCancelButton = alertDialog.getButton(Dialog.BUTTON_NEGATIVE)
        }

        val hasToken = WordPressUtils.hasWPToken(activity)
        val targetStatus = when (val currentStatus = mDialogStatus) {
            null -> if (hasToken) DialogStatus.FIELDS else DialogStatus.CONNECT
            DialogStatus.CONNECT ->
                if (hasToken && !mIsTokenRejected) DialogStatus.FIELDS else DialogStatus.CONNECT
            else -> currentStatus
        }

        setDialogStatus(targetStatus)

        when (targetStatus) {
            DialogStatus.FIELDS -> {
                if (mSitesArray.length() == 0) {
                    loadSitesFromPreferences()
                }
                bindSitesAdapter()
                updateSitesUi()
                if (!mHasRequestedSites && !mIsFetchingSites && mSitesErrorMessage == null) {
                    fetchSitesFromAPI()
                }
            }
            DialogStatus.SUCCESS -> {
                if (!mPostUrl.isNullOrEmpty() && ::mPostSuccessTextView.isInitialized) {
                    mPostSuccessTextView.text = getString(R.string.success, mPostUrl)
                }
            }
            DialogStatus.POSTING, DialogStatus.CONNECT -> Unit
        }
    }

    override fun onDestroy() {
        mActiveSitesCall?.cancel()
        mActiveSitesCall = null
        super.onDestroy()
    }

    private fun followPasscodeLock() {
        dialog?.window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
    }

    // A screen a share opened skips the lock. Any other keeps the dialog behind the unlock screen until answered.
    private fun isOpenWithoutPasscode(): Boolean {
        val appLock = AppLockManager.getInstance().getAppLock() ?: return false
        val host = activity ?: return false
        return appLock.isPasswordLocked() && appLock.isExempt(host)
    }

    private fun isUnlockPending(): Boolean {
        val appLock = AppLockManager.getInstance().getAppLock() ?: return false
        return appLock.isPasswordLocked() && appLock.isUnlockPending()
    }

    private fun resolveNote(): Note? {
        if (mNote != null) {
            return mNote
        }

        val noteKey = arguments?.getString(ARG_NOTE_KEY)
        if (noteKey.isNullOrEmpty()) {
            return null
        }

        val appContext = context?.applicationContext ?: return null
        mNote = runCatching {
            EntryPointAccessors.fromApplication(appContext, AppEntryPoint::class.java)
                .notesBucket()
                .get(noteKey)
        }.getOrNull()
        return mNote
    }

    private fun bindSitesAdapter() {
        val currentActivity = activity ?: return
        if (!::mListView.isInitialized) {
            return
        }

        mListView.adapter = SitesAdapter(currentActivity)
        restoreSiteSelection()
    }

    private fun restoreSiteSelection() {
        if (!::mListView.isInitialized) {
            return
        }

        val count = mSitesArray.length()
        if (count == 0) {
            mListView.clearChoices()
            mSelectedSitePosition = ListView.INVALID_POSITION
            updatePostButtonState()
            return
        }

        val targetPosition = findSelectedSitePosition(count)
        mListView.setItemChecked(targetPosition, true)
        mSelectedSitePosition = targetPosition
        mSelectedSiteUrl = mSitesArray.optJSONObject(targetPosition)?.optString(API_FIELD_URL)
        updatePostButtonState()
    }

    private fun findSelectedSitePosition(count: Int): Int {
        val savedUrl = mSelectedSiteUrl
        if (!savedUrl.isNullOrEmpty()) {
            for (i in 0 until count) {
                if (mSitesArray.optJSONObject(i)?.optString(API_FIELD_URL) == savedUrl) {
                    return i
                }
            }
        }

        if (mSelectedSitePosition in 0 until count) {
            return mSelectedSitePosition
        }

        return 0
    }

    private fun updateSitesUi() {
        if (!::mListView.isInitialized || !::mSitesLoadingView.isInitialized) {
            updatePostButtonState()
            return
        }

        val hasSites = mSitesArray.length() > 0
        val hasError = !mSitesErrorMessage.isNullOrEmpty()

        mSitesErrorBanner.visibility = if (hasError) View.VISIBLE else View.GONE
        if (hasError) {
            mSitesErrorText.text = mSitesErrorMessage
        }

        mSitesLoadingView.visibility = if (mIsFetchingSites && !hasSites) View.VISIBLE else View.GONE
        mSitesEmptyView.visibility = if (!mIsFetchingSites && !hasSites && !hasError) View.VISIBLE else View.GONE
        mListView.visibility = if (hasSites) View.VISIBLE else View.GONE
        mDraftContainer.visibility = if (hasSites) View.VISIBLE else View.GONE

        updatePostButtonState()
    }

    private fun updatePostButtonState() {
        if (!::mPostButton.isInitialized) {
            return
        }

        mPostButton.isEnabled = if (mDialogStatus == DialogStatus.FIELDS) {
            val hasSites = mSitesArray.length() > 0
            val checkedPos = if (::mListView.isInitialized) mListView.checkedItemPosition else ListView.INVALID_POSITION
            hasSites && checkedPos in 0 until mSitesArray.length()
        } else {
            true
        }
    }

    private inner class SitesAdapter(context: Context) : ArrayAdapter<String>(context, 0) {
        override fun getCount(): Int = mSitesArray.length()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            var rowView = convertView
            val holder: SiteViewHolder
            if (rowView == null) {
                rowView = layoutInflater.inflate(R.layout.list_item_single_choice, parent, false)
                holder = SiteViewHolder()
                holder.titleTextView = rowView.findViewById(android.R.id.text1)
                rowView.tag = holder
            } else {
                holder = rowView.tag as SiteViewHolder
            }

            try {
                val site = mSitesArray.getJSONObject(position)
                val colorHex = Integer.toHexString(
                    DrawableUtils.getColor(requireContext(), R.attr.colorOnSurfaceVariant) and 0xffffff
                )
                val rowText = HtmlCompat.fromHtml(
                    String.format(
                        Locale.ENGLISH,
                        "%s<br/><small><span style=\"color:#$colorHex\">%s</span></small>",
                        site.getString(API_FIELD_NAME),
                        site.getString(API_FIELD_URL)
                    ),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
                holder.titleTextView.text = rowText
            } catch (e: JSONException) {
                holder.titleTextView.setText(R.string.untitled_site)
            }

            if (position == 0 && mListView.checkedItemPosition < 0) {
                mListView.setItemChecked(0, true)
            }

            return rowView
        }
    }

    private class SiteViewHolder {
        lateinit var titleTextView: AppCompatCheckedTextView
    }

    private fun saveSitesToPreferences() {
        val currentActivity = activity ?: return

        PreferenceManager.getDefaultSharedPreferences(currentActivity).edit {
            putString(PrefUtils.PREF_WORDPRESS_SITES, mSitesArray.toString())
        }
    }

    private fun clearSavedSites(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            remove(PrefUtils.PREF_WORDPRESS_SITES)
        }
    }

    private fun loadSitesFromPreferences(): Boolean {
        val currentActivity = activity ?: return false

        val savedSites = PrefUtils.getStringPref(currentActivity, PrefUtils.PREF_WORDPRESS_SITES)
        if (!savedSites.isNullOrEmpty()) {
            return try {
                mSitesArray = JSONArray(savedSites)
                true
            } catch (e: JSONException) {
                false
            }
        }

        return false
    }

    fun setNote(note: Note?) {
        mNote = note
    }

    private fun setDialogStatus(requested: DialogStatus) {
        // A publish can still fail after the token was rejected, and there is no form to go back to then
        val status = if (requested == DialogStatus.FIELDS && mIsTokenRejected) DialogStatus.CONNECT else requested
        mDialogStatus = status

        if (::mConnectSection.isInitialized) {
            mConnectSection.visibility = if (status == DialogStatus.CONNECT) View.VISIBLE else View.GONE
            mFieldsSection.visibility = if (status == DialogStatus.FIELDS) View.VISIBLE else View.GONE
            mPostingSection.visibility = if (status == DialogStatus.POSTING) View.VISIBLE else View.GONE
            mSuccessSection.visibility = if (status == DialogStatus.SUCCESS) View.VISIBLE else View.GONE
        }

        if (::mPublishInterruptedView.isInitialized) {
            mPublishInterruptedView.visibility = if (mPublishInterrupted) View.VISIBLE else View.GONE
        }

        if (::mCancelButton.isInitialized) {
            mCancelButton.visibility =
                if (status == DialogStatus.FIELDS || status == DialogStatus.CONNECT) View.VISIBLE else View.GONE
        }

        if (::mPostButton.isInitialized) {
            mPostButton.visibility = if (status == DialogStatus.POSTING) View.GONE else View.VISIBLE
            when (status) {
                DialogStatus.SUCCESS -> mPostButton.setText(R.string.done)
                DialogStatus.CONNECT -> mPostButton.setText(R.string.connect_with_wordpress)
                else -> mPostButton.setText(R.string.send_post)
            }
            updatePostButtonState()
        }
    }

    // Like the request-code switch it replaces, this ignores the result code: AppAuth reports both outcomes in data.
    private fun onAuthorizationResult(result: ActivityResult) {
        val currentActivity = activity ?: return

        when (
            val authResult = WordPressUtils.handleAuthResult(
                currentActivity.application as? Simplenote,
                result.data,
                mAuthState,
                false
            )
        ) {
            WordPressOAuthResult.Success -> {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.WPCC_LOGIN_SUCCEEDED,
                    AnalyticsTracker.CATEGORY_USER,
                    "wpcc_login_succeeded_post_fragment"
                )

                // Signing in also succeeds without a WordPress.com token, which leaves the rejected one stored
                val authResponse = result.data?.let(AuthorizationResponse::fromIntent)
                if (mIsTokenRejected && authResponse?.additionalParameters?.get("wp_token") == null) {
                    return
                }
                mIsTokenRejected = false
                mSitesErrorMessage = null
                mHasRequestedSites = false
                setDialogStatus(DialogStatus.FIELDS)
                loadSitesFromPreferences()
                bindSitesAdapter()
                updateSitesUi()
                fetchSitesFromAPI()
            }
            is WordPressOAuthResult.Error -> {
                Toast.makeText(currentActivity, getString(authResult.messageRes), Toast.LENGTH_SHORT).show()
            }
            WordPressOAuthResult.Ignored -> Unit
        }
    }

    private val onPostClickListener = object : View.OnClickListener {
        override fun onClick(view: View) {
            if (!isAdded || isUnlockPending()) {
                return
            }

            // Perform different actions depending on the state of the dialog
            if (mSuccessSection.visibility == View.VISIBLE) {
                dismiss()
                return
            } else if (mConnectSection.visibility == View.VISIBLE) {
                val currentActivity = activity ?: return

                val oauthRequest = WordPressUtils.createAuthorizationRequest()
                mAuthState = oauthRequest.state

                val authService = AuthorizationService(currentActivity)
                val authIntent = authService.getAuthorizationRequestIntent(oauthRequest.request)
                authorizationLauncher.launch(authIntent)
                return
            }

            val note = resolveNote() ?: return

            val selectedListPosition = mListView.checkedItemPosition
            if (selectedListPosition < 0) {
                Toast.makeText(context, R.string.select_site, Toast.LENGTH_SHORT).show()
                return
            }

            val site = try {
                mSitesArray.getJSONObject(selectedListPosition)
            } catch (e: JSONException) {
                Toast.makeText(context, R.string.could_not_access_site_data, Toast.LENGTH_SHORT).show()
                return
            }

            val noteContent = note.content
            if (TextUtils.isEmpty(noteContent)) {
                Toast.makeText(context, R.string.empty_note_post, Toast.LENGTH_SHORT).show()
                return
            }

            val postStatus = if (mDraftCheckbox.isChecked) "draft" else "publish"

            // Split the note into a title (first line) and a body (everything after it)
            var title = ""
            var content = note.content

            val trimmedContent = content.trim { it <= ' ' }
            val firstNewLinePosition = Note.findTitleLineEnd(trimmedContent)

            // Single-line notes have no body-after-title (helper returns ""), but a
            // WordPress post still needs its full text as body - unlike widgets,
            // which correctly render an empty body. So the helper is only assigned
            // inside the branch; the fallback below stays full content + empty title.
            if (firstNewLinePosition > -1) {
                title = trimmedContent.substring(0, firstNewLinePosition).trim { it <= ' ' }
                content = note.contentAfterTitleLine

                // Get rid of the #'s in front of markdown note titles
                if (note.isMarkdownEnabled) {
                    title = Note.stripMarkdownHeading(title)
                }
            }

            mPublishInterrupted = false
            setDialogStatus(DialogStatus.POSTING)
            WordPressUtils.publishPost(
                context,
                site.optString(API_FIELD_URL, ""),
                title,
                content,
                postStatus,
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val currentActivity = activity ?: return

                        currentActivity.runOnUiThread {
                            if (!isAdded) {
                                return@runOnUiThread
                            }
                            val errorMessageRes = if (e is MissingWordPressTokenException) {
                                R.string.reconnect_to_wordpress
                            } else {
                                R.string.network_error_message
                            }
                            Toast.makeText(currentActivity, errorMessageRes, Toast.LENGTH_SHORT).show()
                            setDialogStatus(DialogStatus.FIELDS)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        var responseCode = 0
                        var hasBody = false
                        var responseString: String? = null
                        var readError: IOException? = null
                        response.use {
                            if (activity == null) {
                                return
                            }
                            responseCode = response.code
                            val body = response.body
                            hasBody = body != null
                            if (body != null && responseCode == 200) {
                                try {
                                    responseString = body.string()
                                } catch (e: IOException) {
                                    readError = e
                                }
                            }
                        }

                        val currentActivity = activity ?: return

                        currentActivity.runOnUiThread {
                            if (!isAdded) {
                                return@runOnUiThread
                            }
                            if (readError != null) {
                                Toast.makeText(currentActivity, R.string.network_error_message, Toast.LENGTH_SHORT)
                                    .show()
                                setDialogStatus(DialogStatus.FIELDS)
                                return@runOnUiThread
                            }

                            try {
                                if (responseCode == 200) {
                                    val resultBody = responseString
                                    if (hasBody && !resultBody.isNullOrEmpty()) {
                                        val postResult = JSONObject(resultBody)
                                        val postUrl = postResult.optString(API_FIELD_URL, "")
                                        if (postUrl.isNotEmpty()) {
                                            mPostUrl = postUrl
                                            mPostSuccessTextView.text = getString(R.string.success, mPostUrl)
                                            setDialogStatus(DialogStatus.SUCCESS)

                                            AnalyticsTracker.track(
                                                AnalyticsTracker.Stat.NOTE_SHARED_TO_WORDPRESS,
                                                AnalyticsTracker.CATEGORY_NOTE,
                                                "wordpress_note_share_success"
                                            )
                                            return@runOnUiThread
                                        }
                                    }
                                    Toast.makeText(
                                        currentActivity,
                                        R.string.network_error_message,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    setDialogStatus(DialogStatus.FIELDS)
                                } else if (responseCode == 401 || responseCode == 403) {
                                    Toast.makeText(
                                        currentActivity,
                                        R.string.reconnect_to_wordpress,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    mIsTokenRejected = true
                                    setDialogStatus(DialogStatus.CONNECT)
                                } else {
                                    Toast.makeText(
                                        currentActivity,
                                        R.string.network_error_message,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    setDialogStatus(DialogStatus.FIELDS)
                                }
                            } catch (e: JSONException) {
                                Toast.makeText(currentActivity, R.string.network_error_message, Toast.LENGTH_SHORT)
                                    .show()
                                setDialogStatus(DialogStatus.FIELDS)
                            }
                        }
                    }
                }
            )
        }
    }

    private fun fetchSitesFromAPI() {
        mHasRequestedSites = true
        mIsFetchingSites = true
        mSitesErrorMessage = null
        updateSitesUi()

        mActiveSitesCall?.cancel()
        mActiveSitesCall = WordPressUtils.getSites(activity, object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val currentActivity = activity ?: return

                currentActivity.runOnUiThread {
                    if (mActiveSitesCall === call) {
                        mActiveSitesCall = null
                    }
                    if (!isAdded || call.isCanceled()) {
                        return@runOnUiThread
                    }
                    mIsFetchingSites = false
                    if (e is MissingWordPressTokenException) {
                        mSitesArray = JSONArray()
                        clearSavedSites(currentActivity)
                        mSitesErrorMessage = null
                        setDialogStatus(DialogStatus.CONNECT)
                    } else {
                        mSitesErrorMessage = getString(R.string.network_error_message)
                        updateSitesUi()
                    }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                var responseCode = 0
                var resultString: String? = null
                var readError: IOException? = null
                response.use {
                    if (activity == null) {
                        return
                    }
                    responseCode = response.code
                    val body = response.body
                    if (responseCode == 200 && body != null) {
                        try {
                            resultString = body.string()
                        } catch (e: IOException) {
                            readError = e
                        }
                    }
                }

                val currentActivity = activity ?: return

                // A revoked token is answered with 400 invalid_token
                if (responseCode == 400 || responseCode == 401 || responseCode == 403) {
                    currentActivity.runOnUiThread {
                        if (mActiveSitesCall === call) {
                            mActiveSitesCall = null
                        }
                        if (!isAdded || call.isCanceled()) {
                            return@runOnUiThread
                        }
                        mIsFetchingSites = false
                        mSitesArray = JSONArray()
                        clearSavedSites(currentActivity)
                        mSitesErrorMessage = null
                        mIsTokenRejected = true
                        setDialogStatus(DialogStatus.CONNECT)
                    }
                    return
                }

                if (responseCode == 200 && resultString != null && readError == null) {
                    val parsedSites = try {
                        parseSitesResponse(resultString!!)
                    } catch (e: JSONException) {
                        null
                    }

                    currentActivity.runOnUiThread {
                        if (mActiveSitesCall === call) {
                            mActiveSitesCall = null
                        }
                        if (!isAdded || call.isCanceled()) {
                            return@runOnUiThread
                        }
                        mIsFetchingSites = false
                        if (parsedSites != null) {
                            mSitesErrorMessage = null
                            mSitesArray = parsedSites
                            if (parsedSites.length() > 0) {
                                saveSitesToPreferences()
                            } else {
                                clearSavedSites(currentActivity)
                            }
                            bindSitesAdapter()
                        } else {
                            mSitesErrorMessage = getString(R.string.network_error_message)
                        }
                        updateSitesUi()
                    }
                } else {
                    currentActivity.runOnUiThread {
                        if (mActiveSitesCall === call) {
                            mActiveSitesCall = null
                        }
                        if (!isAdded || call.isCanceled()) {
                            return@runOnUiThread
                        }
                        mIsFetchingSites = false
                        mSitesErrorMessage = getString(R.string.network_error_message)
                        updateSitesUi()
                    }
                }
            }
        })
    }

    @Throws(JSONException::class)
    private fun parseSitesResponse(resultString: String): JSONArray {
        val sitesArray = JSONObject(resultString).getJSONArray(API_FIELD_SITES)
        val newSitesArray = JSONArray()
        for (i in 0 until sitesArray.length()) {
            val site = sitesArray.optJSONObject(i) ?: continue
            val rawUrl = site.optString(API_FIELD_URL, "")
            val host = try {
                URI(rawUrl).host
            } catch (e: URISyntaxException) {
                null
            }
            if (host.isNullOrBlank()) {
                continue
            }

            val parsedSite = JSONObject()
            parsedSite.put(API_FIELD_NAME, site.optString(API_FIELD_NAME, ""))
            parsedSite.put(API_FIELD_URL, host)
            newSitesArray.put(parsedSite)
        }
        return newSitesArray
    }
}
