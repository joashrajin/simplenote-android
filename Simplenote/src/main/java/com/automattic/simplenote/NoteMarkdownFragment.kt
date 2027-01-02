package com.automattic.simplenote

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.Simplenote.Companion.SCROLL_POSITION_PREFERENCES
import com.automattic.simplenote.databinding.FragmentNoteErrorBinding
import com.automattic.simplenote.databinding.FragmentNoteMarkdownBinding
import com.automattic.simplenote.di.DefaultDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.InNoteFindController
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.PreviewFindViewport
import com.automattic.simplenote.utils.ScrollPositionKeeper
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.markdown.PreviewWebViewClient
import com.automattic.simplenote.utils.markdown.SimplenoteMarkdownFlavorDescriptor
import com.automattic.simplenote.utils.markdown.syncTextZoom
import com.automattic.simplenote.utils.markdown.turnOffLocalAccess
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
class NoteMarkdownFragment : Fragment(), NoteEditorStreams.ChangeListener, InNoteFindController.PreviewFindTarget {

    companion object {
        const val ARG_ITEM_ID = "item_id"
        const val MIN_FONT_SIZE_SP = 12
        const val MAX_FONT_SIZE_SP = 22
        const val DEFAULT_FONT_SIZE_SP = 16

        private const val CONTENT_SECURITY_POLICY = "<meta http-equiv=\"Content-Security-Policy\" content=\"" +
                "default-src 'none'; img-src http: https: data:; style-src 'unsafe-inline'; " +
                "form-action 'none'; base-uri 'none'\">\n"

        internal fun clampFontSize(fontSize: Int): Int =
            fontSize.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)

        // The themes set the text 18px on wide windows and 16px on narrow ones; 16 is the default setting.
        internal fun fontSizeStyle(fontSize: Int): String {
            val wideFontSize = (fontSize * 18f / DEFAULT_FONT_SIZE_SP).toString().removeSuffix(".0")
            return "<style>.note-detail-markdown { font-size: ${wideFontSize}px; } " +
                "@media only screen and (max-width: 480px) { " +
                ".note-detail-markdown { font-size: ${fontSize}px; } }</style>"
        }

        @JvmStatic
        @JvmOverloads
        fun getMarkdownFormattedContent(
            cssContent: String,
            sourceContent: String,
            fontSize: Int = DEFAULT_FONT_SIZE_SP
        ): String {
            val resolvedFontSize = clampFontSize(fontSize)
            val fontSizeOverride = fontSizeStyle(resolvedFontSize)
            val header = "<html><head>" +
                    CONTENT_SECURITY_POLICY +
                    "<meta name=\"viewport\" content=\"width=device-width,minimum-scale=1,initial-scale=1\">\n" +
                    cssContent + fontSizeOverride + "</head><body>"

            val normalizedContent = sourceContent.replace("\r\n", "\n").replace('\r', '\n')
            // The library can fail on text nested very deeply, or on one its own checks reject.
            val html = try {
                markdownToHtml(normalizedContent)
            } catch (exception: Exception) {
                asPlainText(normalizedContent, exception)
            } catch (error: StackOverflowError) {
                asPlainText(normalizedContent, error)
            }

            return header + "<div class=\"note-detail-markdown\">" + html + "</div></body></html>"
        }

        private fun markdownToHtml(content: String): String {
            val flavour = SimplenoteMarkdownFlavorDescriptor()
            val parsedTree = MarkdownParser(flavour).buildMarkdownTreeFromString(content)

            // Set auto alignment for lists, tables, and quotes based on language of start.
            return HtmlGenerator(content, parsedTree, flavour).generateHtml()
                .replace("<ol>", "<ol dir=\"auto\">")
                .replace("<ul>", "<ul dir=\"auto\">")
                .replace("<table>", "<table dir=\"auto\">")
                .replace("<blockquote>", "<blockquote dir=\"auto\">")
        }

        private fun asPlainText(content: String, failure: Throwable): String {
            Log.e(Simplenote.TAG, "Unable to convert Markdown", failure)
            val escaped = content.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<p dir=\"auto\" style=\"white-space: pre-wrap; overflow-wrap: anywhere\">$escaped</p>"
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
    private var mFindViewport: PreviewFindViewport? = null
    private var mScrollKeeper: ScrollPositionKeeper? = null
    private var mIsResumed = false
    private var mRenderJob: Job? = null
    private var mLastRenderedInput: MarkdownRenderInput? = null
    private var mInFlightInput: MarkdownRenderInput? = null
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
            // While a find scrolls the page itself, the outer scroll stays at the top, which is not to be saved.
            val scrollKeeper = ScrollPositionKeeper(
                markdownBinding.root,
                { markdownBinding.root.scrollTo(0, it) },
                { mFindViewport?.isOn == true },
                ::saveScrollPosition
            )
            scrollKeeper.listen()
            mScrollKeeper = scrollKeeper
            mMarkdown = markdownBinding.markdown
            mFindViewport = PreviewFindViewport(
                markdownBinding.markdown,
                markdownBinding.root,
                ::saveScrollPosition,
                onTouched = scrollKeeper::cancel
            )

            val delay = requireContext().resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
            mMarkdown?.turnOffLocalAccess()
            mMarkdown?.syncTextZoom(resources.configuration.fontScale)
            mMarkdown?.webViewClient = object : PreviewWebViewClient(requireActivity()) {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)

                    Handler(Looper.getMainLooper()).postDelayed({
                        // A find scrolls to its match, which the saved position would undo.
                        mNote?.takeUnless { mFindViewport?.isOn == true }?.let { note ->
                            note.simperiumKey?.let { key ->
                                scrollKeeper.restore(mPreferences?.getInt(key, 0) ?: 0, waitsForContent = true)
                            }
                        }
                    }, delay)
                    (activity as? NoteEditorActivity)?.onMarkdownPreviewLoaded()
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mMarkdown?.syncTextZoom(newConfig.fontScale)

        // A shorter window, or wider lines, can have clamped the view short of where it was. The saved position
        // can since have been written by the Edit tab.
        val position = mScrollKeeper?.lastPosition ?: return
        if (mFindViewport?.isOn != true) {
            mScrollKeeper?.restore(position, waitsForContent = true)
        }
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
        mScrollKeeper?.stop()
        mScrollKeeper = null
        mFindViewport?.destroy()
        mFindViewport = null
        mMarkdown = null
    }

    private fun saveScrollPosition(scrollY: Int) {
        mNote?.let { note ->
            mPreferences?.edit()?.putInt(note.simperiumKey, scrollY)?.apply()
        }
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
        mMarkdown?.syncTextZoom(resources.configuration.fontScale)
        mNoteEditorStreams.startChangeCollection(this)
        AppLog.add(Type.SYNC, "Added note bucket listener (NoteMarkdownFragment)")
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Resumed (NoteMarkdownFragment)")
        if ((mIsPreviewDirty || hasFontSizeChanged()) && isPreviewVisible()) {
            val pendingText = mPendingMarkdownText
            if (pendingText != null) {
                updateMarkdown(pendingText)
            } else {
                val hostActivity = activity
                if (hostActivity is NoteEditorActivity) {
                    hostActivity.refreshMarkdownPreview()
                } else {
                    (mNote?.content ?: mLastRenderedInput?.text)?.let { updateMarkdown(it) }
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

    internal fun markPreviewDirty(cancelInFlight: Boolean = false) {
        if (cancelInFlight) {
            mRenderJob?.cancel()
            mRenderJob = null
            mInFlightInput = null
        }
        mIsPreviewDirty = true
        mPendingMarkdownText = null
    }

    private fun hasFontSizeChanged(): Boolean {
        val lastRendered = mLastRenderedInput ?: return false
        val context = context ?: return false
        return lastRendered.fontSize != clampFontSize(PrefUtils.getFontSize(context))
    }

    internal fun needsRefresh(): Boolean {
        return mIsPreviewDirty ||
            hasFontSizeChanged() ||
            (mLastRenderedInput == null && mRenderJob?.isActive != true)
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
        val fontSize = clampFontSize(PrefUtils.getFontSize(requireContext()))
        val input = MarkdownRenderInput(css, text, fontSize)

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
                getMarkdownFormattedContent(css, text, fontSize)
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
            // A new page starts at full height, and the find run on it anew takes it from there.
            mFindViewport?.exit()
            markdown.loadDataWithBaseURL(null, formattedContent, "text/html", "utf-8", null)
        }
    }

    override fun findAllInPreview(query: String, onResults: (activeOrdinal: Int, total: Int) -> Unit) {
        val webView = mMarkdown
        if (webView == null) {
            onResults(0, 0)
            return
        }
        webView.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            if (isDoneCounting && mFindViewport?.onFindResult(activeMatchOrdinal, numberOfMatches) != false) {
                onResults(activeMatchOrdinal, numberOfMatches)
            }
        }
        mFindViewport?.onSearch()
        webView.findAllAsync(query)
    }

    override fun findNextInPreview(forward: Boolean) {
        mMarkdown?.findNext(forward)
    }

    override fun clearPreviewFindMatches() {
        mMarkdown?.setFindListener(null)
        mMarkdown?.clearMatches()
        mFindViewport?.exit()
    }
}

internal data class MarkdownRenderInput(
    val css: String,
    val text: String,
    val fontSize: Int
)
