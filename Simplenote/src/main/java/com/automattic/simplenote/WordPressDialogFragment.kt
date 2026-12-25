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
import androidx.preference.PreferenceManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HtmlCompat
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.WordPressUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import net.openid.appauth.AuthorizationException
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
import java.util.UUID

class WordPressDialogFragment : AppCompatDialogFragment() {
    companion object {
        const val DIALOG_TAG = "wordpress_dialog"
        private const val API_FIELD_URL = "URL"
        private const val API_FIELD_NAME = "name"
        private const val API_FIELD_SITES = "sites"
    }

    private lateinit var mConnectSection: View
    private lateinit var mPostingSection: View
    private lateinit var mFieldsSection: View
    private lateinit var mSuccessSection: View
    private lateinit var mListView: ListView
    private lateinit var mDraftCheckbox: CheckBox
    private lateinit var mPostSuccessTextView: TextView
    private lateinit var mPostButton: Button
    private lateinit var mCancelButton: Button
    private var mPostUrl: String? = null

    private var mSitesArray = JSONArray()
    private var mNote: Note? = null
    private var mAuthState: String? = null

    // Registered as a property so it exists before the dialog is STARTED.
    private val authorizationLauncher = registerForActivityResult(StartActivityForResult(), ::onAuthorizationResult)

    private enum class DialogStatus {
        CONNECT,
        FIELDS,
        POSTING,
        SUCCESS
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = View.inflate(activity, R.layout.dialog_wordpress_post, null)
        mConnectSection = view.findViewById(R.id.wp_dialog_section_connect)
        mPostingSection = view.findViewById(R.id.wp_dialog_section_posting)
        mFieldsSection = view.findViewById(R.id.wp_dialog_section_fields)
        mSuccessSection = view.findViewById(R.id.wp_dialog_section_success)

        mListView = view.findViewById(R.id.wp_dialog_list_view)
        mDraftCheckbox = view.findViewById(R.id.wp_dialog_draft_checkbox)

        val copyUrlButton = view.findViewById<Button>(R.id.wp_dialog_copy_url)
        val shareUrlButton = view.findViewById<Button>(R.id.wp_dialog_share)
        mPostSuccessTextView = view.findViewById(R.id.wp_dialog_success_summary)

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

    override fun onResume() {
        super.onResume()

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

        // Don't reset if we've resumed in a state besides connect
        if (mConnectSection.visibility != View.VISIBLE) {
            return
        }

        if (!WordPressUtils.hasWPToken(activity)) {
            // No WordPress token found, show connect UI
            setDialogStatus(DialogStatus.CONNECT)
        } else {
            setDialogStatus(DialogStatus.FIELDS)
        }

        loadSites() // Load locally stored sites
        fetchSitesFromAPI() // Fetch any new sites from the API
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

    private fun loadSites() {
        val currentActivity = activity ?: return
        if (!WordPressUtils.hasWPToken(currentActivity)) {
            return
        }

        if (loadSitesFromPreferences()) {
            mListView.adapter = SitesAdapter(currentActivity)
            return
        }

        fetchSitesFromAPI()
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
                    )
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

    private fun setDialogStatus(status: DialogStatus) {
        mConnectSection.visibility = if (status == DialogStatus.CONNECT) View.VISIBLE else View.GONE
        mFieldsSection.visibility = if (status == DialogStatus.FIELDS) View.VISIBLE else View.GONE
        mPostingSection.visibility = if (status == DialogStatus.POSTING) View.VISIBLE else View.GONE
        mSuccessSection.visibility = if (status == DialogStatus.SUCCESS) View.VISIBLE else View.GONE
        mCancelButton.visibility =
            if (status == DialogStatus.FIELDS || status == DialogStatus.CONNECT) View.VISIBLE else View.GONE
        mPostButton.visibility = if (status == DialogStatus.POSTING) View.GONE else View.VISIBLE

        if (status == DialogStatus.SUCCESS) {
            mPostButton.setText(R.string.done)
        } else if (status == DialogStatus.CONNECT) {
            mPostButton.setText(R.string.connect_with_wordpress)
        } else {
            mPostButton.setText(R.string.send_post)
        }
    }

    // Like the request-code switch it replaces, this ignores the result code: AppAuth reports both outcomes in data.
    private fun onAuthorizationResult(result: ActivityResult) {
        val data = result.data
        val currentActivity = activity
        if (data == null || currentActivity == null) {
            return
        }

        val authResponse = AuthorizationResponse.fromIntent(data)
        val authException = AuthorizationException.fromIntent(data)
        if (authException != null) {
            // Error encountered
            val dataUri = data.data ?: return

            if (StrUtils.isSameStr(dataUri.getQueryParameter("code"), "1")) {
                Toast.makeText(currentActivity, getString(R.string.wpcom_log_in_error_unverified), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(currentActivity, getString(R.string.wpcom_log_in_error_generic), Toast.LENGTH_SHORT).show()
            }
        } else if (authResponse != null) {
            // Save token and finish activity
            val app = currentActivity.application as Simplenote
            val authSuccess = WordPressUtils.processAuthResponse(app, authResponse, mAuthState, false)
            if (!authSuccess) {
                Toast.makeText(currentActivity, getString(R.string.wpcom_log_in_error_generic), Toast.LENGTH_SHORT).show()
            } else {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.WPCC_LOGIN_SUCCEEDED,
                    AnalyticsTracker.CATEGORY_USER,
                    "wpcc_login_succeeded_post_fragment"
                )

                loadSites()
                setDialogStatus(DialogStatus.FIELDS)
            }
        }
    }

    private val onPostClickListener = object : View.OnClickListener {
        override fun onClick(view: View) {
            val note = mNote
            if (note == null || !isAdded || isUnlockPending()) {
                return
            }

            // Perform different actions depending on the state of the dialog
            if (mSuccessSection.visibility == View.VISIBLE) {
                dismiss()
                return
            } else if (mConnectSection.visibility == View.VISIBLE) {
                val currentActivity = activity ?: return

                val authBuilder = WordPressUtils.getWordPressAuthorizationRequestBuilder()
                // Set a unique state value
                mAuthState = "app-${UUID.randomUUID()}"
                authBuilder.setState(mAuthState)

                val request = authBuilder.build()
                val authService = AuthorizationService(currentActivity)
                val authIntent = authService.getAuthorizationRequestIntent(request)
                authorizationLauncher.launch(authIntent)
                return
            }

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
                            Toast.makeText(context, "A network error was encountered. Please try again.", Toast.LENGTH_SHORT).show()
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
                            hasBody = response.body != null
                            var bodyText: String? = null
                            var ioError: IOException? = null
                            if (hasBody && responseCode == 200) {
                                val body = response.body
                                if (body != null) {
                                    try {
                                        bodyText = body.string()
                                    } catch (e: IOException) {
                                        ioError = e
                                    }
                                }
                            }
                            responseString = bodyText
                            readError = ioError
                        }

                        val currentActivity = activity ?: return

                        currentActivity.runOnUiThread {
                            if (!hasBody) {
                                return@runOnUiThread
                            }
                            if (readError != null) {
                                Toast.makeText(context, R.string.network_error_message, Toast.LENGTH_SHORT).show()
                                setDialogStatus(DialogStatus.FIELDS)
                                return@runOnUiThread
                            }

                            try {
                                if (responseCode == 200) {
                                    val resultBody = responseString
                                    if (resultBody != null) {
                                        val postResult = JSONObject(resultBody)

                                        mPostUrl = postResult.getString(API_FIELD_URL)
                                        mPostSuccessTextView.text = getString(R.string.success, mPostUrl)
                                        setDialogStatus(DialogStatus.SUCCESS)

                                        AnalyticsTracker.track(
                                            AnalyticsTracker.Stat.NOTE_SHARED_TO_WORDPRESS,
                                            AnalyticsTracker.CATEGORY_NOTE,
                                            "wordpress_note_share_success"
                                        )
                                    }
                                } else if (responseCode == 403) {
                                    Toast.makeText(
                                        context,
                                        R.string.reconnect_to_wordpress,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    setDialogStatus(DialogStatus.CONNECT)
                                } else {
                                    Toast.makeText(
                                        context,
                                        R.string.network_error_message,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    setDialogStatus(DialogStatus.FIELDS)
                                }
                            } catch (e: JSONException) {
                                Toast.makeText(context, R.string.network_error_message, Toast.LENGTH_SHORT).show()
                                setDialogStatus(DialogStatus.FIELDS)
                            }
                        }
                    }
                }
            )
        }
    }

    private fun fetchSitesFromAPI() {
        WordPressUtils.getSites(activity, object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val currentActivity = activity ?: return

                currentActivity.runOnUiThread {
                    if (mSitesArray.length() == 0) {
                        // Reset to connect state if we reached an error
                        setDialogStatus(DialogStatus.CONNECT)
                    }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val currentActivity = activity ?: return

                    val body = response.body
                    if (response.code == 200 && body != null) {
                        val resultString = body.string()
                        try {
                            val sitesArray = JSONObject(resultString).getJSONArray(API_FIELD_SITES)
                            val newSitesArray = JSONArray()
                            for (i in 0 until sitesArray.length()) {
                                val site = sitesArray.getJSONObject(i)
                                val parsedSite = JSONObject()
                                parsedSite.put(API_FIELD_NAME, site.getString(API_FIELD_NAME))

                                val uri = try {
                                    URI(site.getString(API_FIELD_URL))
                                } catch (e: URISyntaxException) {
                                    // Reset to connect state if we reach an error
                                    currentActivity.runOnUiThread { setDialogStatus(DialogStatus.CONNECT) }
                                    return
                                }

                                parsedSite.put(API_FIELD_URL, uri.host)
                                newSitesArray.put(i, parsedSite)
                            }

                            currentActivity.runOnUiThread {
                                if (newSitesArray.length() > 0) {
                                    mSitesArray = newSitesArray
                                    saveSitesToPreferences()
                                }
                                mListView.adapter = SitesAdapter(currentActivity)
                            }
                        } catch (e: JSONException) {
                            currentActivity.runOnUiThread {
                                // Reset to connect state if we reached an error
                                if (mSitesArray.length() == 0) {
                                    setDialogStatus(DialogStatus.CONNECT)
                                }
                            }
                        }
                    } else if (response.code == 400 || mSitesArray.length() == 0) {
                        if (!isAdded) {
                            return
                        }

                        currentActivity.runOnUiThread {
                            // Remove WordPress sites
                            PreferenceManager.getDefaultSharedPreferences(currentActivity).edit {
                                remove(PrefUtils.PREF_WORDPRESS_SITES)
                            }
                            // Reset to connect state if we reached an error
                            setDialogStatus(DialogStatus.CONNECT)
                        }
                    }
                }
            }
        })
    }
}
