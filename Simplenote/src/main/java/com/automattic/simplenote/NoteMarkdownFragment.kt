package com.automattic.simplenote

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.Simplenote.Companion.SCROLL_POSITION_PREFERENCES
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.databinding.FragmentNoteErrorBinding
import com.automattic.simplenote.databinding.FragmentNoteMarkdownBinding
import com.automattic.simplenote.di.DefaultDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.markdown.SimplenoteMarkdownFlavorDescriptor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser
import javax.inject.Inject

@AndroidEntryPoint
class NoteMarkdownFragment : Fragment(), NoteEditorStreams.ChangeListener {

    companion object {
        const val ARG_ITEM_ID = "item_id"

        @JvmStatic
        fun getMarkdownFormattedContent(cssContent: String, sourceContent: String): String {
            val header = "<html><head>" +
                    "<meta name=\"viewport\" content=\"width=device-width,minimum-scale=1,initial-scale=1\">\n" +
                    cssContent + "</head><body>"

            val flavour = SimplenoteMarkdownFlavorDescriptor()
            val normalizedContent = sourceContent.replace("\r\n", "\n").replace('\r', '\n')
            val parsedTree = MarkdownParser(flavour).buildMarkdownTreeFromString(normalizedContent)
            var parsedMarkdown = HtmlGenerator(normalizedContent, parsedTree, flavour).generateHtml()

            // Set auto alignment for lists, tables, and quotes based on language of start.
            parsedMarkdown = parsedMarkdown
                .replace("<ol>", "<ol dir=\"auto\">")
                .replace("<ul>", "<ul dir=\"auto\">")
                .replace("<table>", "<table dir=\"auto\">")
                .replace("<blockquote>", "<blockquote dir=\"auto\">")

            return header + "<div class=\"note-detail-markdown\">" + parsedMarkdown +
                    "</div></body></html>"
        }
    }

    @Inject lateinit var notesRepository: NotesRepository
    @field:Inject
    @field:DefaultDispatcher
    @JvmField
    @VisibleForTesting
    var markdownDispatcher: CoroutineDispatcher = Dispatchers.Default

    private lateinit var mNoteEditorStreams: NoteEditorStreams
    private var mNote: Note? = null
    private var mPreferences: SharedPreferences? = null
    private var mCss: String? = null
    private var mMarkdown: WebView? = null
    private var mIsResumed = false
    private var mRenderJob: Job? = null
    private var mLastRenderedInput: Pair<String, String>? = null
    private var mInFlightInput: Pair<String, String>? = null
    private var mIsPreviewDirty = false
    private var mPendingMarkdownText: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        AppLog.add(Type.SCREEN, "Created (NoteMarkdownFragment)")
        mPreferences = requireContext().getSharedPreferences(SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)

        mNoteEditorStreams = NoteEditorStreams(notesRepository, viewLifecycleOwner.lifecycleScope)

        // Load note if we were passed an ID.
        val arguments = arguments
        if (arguments != null && arguments.containsKey(ARG_ITEM_ID)) {
            val key = arguments.getString(ARG_ITEM_ID)
            if (key != null) {
                mNoteEditorStreams.loadNote(key) { note ->
                    mNote = note
                    activity?.invalidateMenu()
                }
            }
        }

        val layout: View

        if (BrowserUtils.isWebViewInstalled(requireContext())) {
            val markdownBinding = FragmentNoteMarkdownBinding.inflate(inflater, container, false)
            layout = markdownBinding.root
            markdownBinding.root.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                mNote?.let { note ->
                    mPreferences?.edit()?.putInt(note.simperiumKey, scrollY)?.apply()
                }
            }
            mMarkdown = markdownBinding.markdown

            val delay = requireContext().resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
            mMarkdown?.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)

                    Handler(Looper.getMainLooper()).postDelayed({
                        mNote?.let { note ->
                            note.simperiumKey?.let { key ->
                                markdownBinding.root.smoothScrollTo(0, mPreferences?.getInt(key, 0) ?: 0)
                            }
                        }
                    }, delay)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url.toString()

                    if (url.startsWith(SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX)) {
                        AnalyticsTracker.track(
                            AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
                            AnalyticsTracker.CATEGORY_LINK,
                            "internote_link_tapped_markdown"
                        )
                        SimplenoteLinkify.openNote(requireActivity(), url.replace(SIMPLENOTE_LINK_PREFIX, ""))
                    } else {
                        BrowserUtils.launchBrowserOrShowError(requireContext(), url)
                    }

                    return true
                }
            }
            mCss = ContextUtils.readCssFile(requireContext(), ThemeUtils.getCssFromStyle(requireContext()))
        } else {
            val errorBinding = FragmentNoteErrorBinding.inflate(inflater, container, false)
            layout = errorBinding.root
            errorBinding.error.visibility = View.VISIBLE
            errorBinding.button.setOnClickListener {
                BrowserUtils.launchBrowserOrShowError(requireContext(), BrowserUtils.URL_WEB_VIEW)
            }
        }

        return layout
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mIsResumed = false
        mRenderJob?.cancel()
        mRenderJob = null
        mInFlightInput = null
        mLastRenderedInput = null
        if (::mNoteEditorStreams.isInitialized) {
            mNoteEditorStreams.stopChangeCollection()
        }
        mMarkdown = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::mNoteEditorStreams.isInitialized) {
            mNoteEditorStreams.stopChangeCollection()
        }
        AppLog.add(Type.SYNC, "Removed note bucket listener (NoteMarkdownFragment)")
        AppLog.add(Type.SCREEN, "Destroyed (NoteMarkdownFragment)")
    }

    override fun onPause() {
        super.onPause()
        mIsResumed = false
    }

    override fun onResume() {
        super.onResume()
        mIsResumed = true
        // First inflation of the webview may invalidate the value of uiMode,
        // so we re-apply it to make sure that the webview has the right css files
        // Check https://issuetracker.google.com/issues/37124582 for more details
        (requireActivity() as AppCompatActivity).delegate.applyDayNight()
        checkWebView()
        mNoteEditorStreams.startChangeCollection(this)
        AppLog.add(Type.SYNC, "Added note bucket listener (NoteMarkdownFragment)")
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Resumed (NoteMarkdownFragment)")
        if (mIsPreviewDirty && isPreviewVisible()) {
            val pendingText = mPendingMarkdownText
            if (pendingText != null) {
                updateMarkdown(pendingText)
            } else {
                val hostActivity = activity
                if (hostActivity is NoteEditorActivity) {
                    hostActivity.refreshMarkdownPreview()
                } else {
                    mNote?.content?.let { updateMarkdown(it) }
                }
            }
        }
    }

    override fun currentNoteKey(): String? = mNote?.simperiumKey

    override fun onNoteModifiedRemotely(refreshed: Note) {
        mNote = refreshed
        // Preview goes on showing the History revision that Restore would save.
        if ((activity as? NoteEditorActivity)?.isShowingHistoryRevision() != true) {
            updateMarkdown(refreshed.content)
        }
        activity?.invalidateMenu()
    }

    override fun onNoteSaved(note: Note) {
        if (note == mNote) {
            mNote = note
            activity?.invalidateMenu()
        }

        AppLog.add(
            Type.SYNC,
            "Saved note callback in NoteMarkdownFragment (ID: " + note.simperiumKey +
                    " / Title: " + note.title +
                    " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                    " / Words: " + NoteUtils.getWordCount(note.content) + ")"
        )
    }

    private fun checkWebView() {
        // When a WebView is installed and mMarkdown is null, a WebView was not installed when the
        // fragment was created.  So, open the note again to show the markdown preview.
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown == null) {
            mNote?.let { note ->
                SimplenoteLinkify.openNote(requireActivity(), note.simperiumKey)
            }
        }
    }

    private fun isPreviewVisible(): Boolean {
        if (view == null || mMarkdown == null) {
            return false
        }
        val hostActivity = activity
        return if (hostActivity is NoteEditorActivity) {
            mIsResumed && hostActivity.isPreviewTabSelected()
        } else {
            mIsResumed
        }
    }

    internal fun markPreviewDirty() {
        mIsPreviewDirty = true
        mPendingMarkdownText = null
    }

    internal fun needsRefresh(): Boolean {
        return mIsPreviewDirty || (mLastRenderedInput == null && mRenderJob?.isActive != true)
    }

    fun updateMarkdown(text: String) {
        if (!isPreviewVisible()) {
            mRenderJob?.cancel()
            mRenderJob = null
            mInFlightInput = null
            mIsPreviewDirty = true
            mPendingMarkdownText = text
            return
        }

        val markdown = mMarkdown ?: return
        val css = mCss ?: return
        val input = css to text

        mIsPreviewDirty = false
        mPendingMarkdownText = null

        if (input == mLastRenderedInput && mRenderJob?.isActive != true) {
            return
        }
        if (input == mInFlightInput && mRenderJob?.isActive == true) {
            return
        }

        mRenderJob?.cancel()
        mInFlightInput = input
        mRenderJob = viewLifecycleOwner.lifecycleScope.launch {
            val formattedContent = withContext(markdownDispatcher) {
                getMarkdownFormattedContent(css, text)
            }
            if (!isActive || mInFlightInput != input) {
                return@launch
            }
            mInFlightInput = null
            if (!isPreviewVisible() || mMarkdown !== markdown) {
                mIsPreviewDirty = true
                mPendingMarkdownText = text
                return@launch
            }
            mLastRenderedInput = input
            markdown.loadDataWithBaseURL(null, formattedContent, "text/html", "utf-8", null)
        }
    }
}
