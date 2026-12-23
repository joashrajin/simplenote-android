package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuCompat
import androidx.core.view.MenuProvider
import androidx.core.view.get
import androidx.core.view.size
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.Simplenote.Companion.SCROLL_POSITION_PREFERENCES
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_NOTE
import com.automattic.simplenote.databinding.FragmentNoteErrorBinding
import com.automattic.simplenote.databinding.FragmentNoteMarkdownBinding
import com.automattic.simplenote.di.DefaultDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.markdown.SimplenoteMarkdownFlavorDescriptor
import com.google.android.material.snackbar.Snackbar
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
    private var mIsLoadingNote = false
    private var mIsResumed = false
    private var mRenderJob: Job? = null
    private var mLastRenderedInput: Pair<String, String>? = null
    private var mInFlightInput: Pair<String, String>? = null
    private var mIsPreviewDirty = false
    private var mPendingMarkdownText: String? = null

    private val menuProvider = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.note_markdown, menu)
            MenuCompat.setGroupDividerEnabled(menu, true)

            DrawableUtils.tintMenuWithAttribute(
                requireContext(),
                menu,
                R.attr.toolbarIconColor
            )

            for (i in 0 until menu.size) {
                val item = menu[i]
                DrawableUtils.setMenuItemAlpha(item, 0.3) // 0.3 is 30% opacity.
            }

            mNote?.let { note ->
                val viewPublishedNoteItem = menu.findItem(R.id.menu_info)
                viewPublishedNoteItem.isVisible = true
                val trashItem = menu.findItem(R.id.menu_trash)

                if (note.isDeleted) {
                    trashItem.setTitle(R.string.restore)
                } else {
                    trashItem.setTitle(R.string.trash)
                }

                DrawableUtils.tintMenuItemWithAttribute(activity, trashItem, R.attr.toolbarIconColor)
            }
        }

        override fun onPrepareMenu(menu: Menu) {
            // Show delete action only when note is in Trash.
            menu.findItem(R.id.menu_delete).isVisible = mNote?.isDeleted == true
            // Disable trash action until note is loaded.
            menu.findItem(R.id.menu_trash).isEnabled = !mIsLoadingNote

            val pinItem = menu.findItem(R.id.menu_pin)
            val publishItem = menu.findItem(R.id.menu_publish)
            val copyLinkItem = menu.findItem(R.id.menu_copy)
            val markdownItem = menu.findItem(R.id.menu_markdown)
            val copyLinkInternalItem = menu.findItem(R.id.menu_copy_internal)

            mNote?.let { note ->
                pinItem.isChecked = note.isPinned
                publishItem.isChecked = note.isPublished
                markdownItem.isChecked = note.isMarkdownEnabled
            }

            pinItem.isEnabled = false
            publishItem.isEnabled = false
            copyLinkItem.isEnabled = mNote?.isPublished == true
            markdownItem.isEnabled = false
            copyLinkInternalItem.isEnabled = true
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean {
            return when (item.itemId) {
                android.R.id.home -> {
                    if (!isAdded) {
                        return false
                    }
                    requireActivity().finish()
                    true
                }
                R.id.menu_delete -> {
                    mNote?.let { note ->
                        NoteUtils.showDialogDeletePermanently(requireActivity(), note)
                    }
                    true
                }
                R.id.menu_collaborators -> {
                    navigateToCollaborators()
                    true
                }
                R.id.menu_trash -> {
                    if (!isAdded) {
                        return false
                    }
                    deleteNote()
                    true
                }
                R.id.menu_copy -> {
                    if (!isAdded) {
                        return false
                    }

                    mNote?.takeIf { it.publishedUrl.isNotEmpty() }?.let { note ->
                        val snackbarView = mMarkdown ?: view
                        if (BrowserUtils.copyToClipboard(requireContext(), note.publishedUrl)) {
                            HapticFeedbackUtils.performConfirm(snackbarView)
                            snackbarView?.let { anchor ->
                                Snackbar.make(anchor, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                            }
                        } else {
                            HapticFeedbackUtils.performReject(snackbarView)
                            snackbarView?.let { anchor ->
                                Snackbar.make(anchor, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                            }
                        }
                    }
                    true
                }
                R.id.menu_copy_internal -> {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                        AnalyticsTracker.CATEGORY_LINK,
                        "internote_link_copied_markdown"
                    )

                    if (!isAdded) {
                        return false
                    }

                    mNote?.let { note ->
                        if (BrowserUtils.copyToClipboard(
                                requireContext(),
                                SimplenoteLinkify.getNoteLinkWithTitle(note.title, note.simperiumKey)
                            )
                        ) {
                            mMarkdown?.let { markdown ->
                                Snackbar.make(markdown, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                            }
                        } else {
                            mMarkdown?.let { markdown ->
                                Snackbar.make(markdown, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        AppLog.add(Type.SCREEN, "Created (NoteMarkdownFragment)")
        mPreferences = requireContext().getSharedPreferences(SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)

        mNoteEditorStreams = NoteEditorStreams(notesRepository, viewLifecycleOwner.lifecycleScope)

        // Load note if we were passed an ID.
        val arguments = arguments
        if (arguments != null && arguments.containsKey(ARG_ITEM_ID)) {
            val key = arguments.getString(ARG_ITEM_ID)
            if (key != null) {
                mIsLoadingNote = true
                mNoteEditorStreams.loadNote(key) { note ->
                    mIsLoadingNote = false
                    mNote = note
                    activity?.invalidateMenu()
                }
            }
        }

        requireActivity().addMenuProvider(menuProvider, viewLifecycleOwner, Lifecycle.State.RESUMED)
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

    private fun navigateToCollaborators() {
        if (activity == null || mNote == null) {
            return
        }

        val intent = Intent(requireActivity(), CollaboratorsActivity::class.java)
        intent.putExtra(CollaboratorsActivity.NOTE_ID_ARG, mNote?.simperiumKey)
        startActivity(intent)

        AnalyticsTracker.track(
            AnalyticsTracker.Stat.EDITOR_COLLABORATORS_ACCESSED,
            CATEGORY_NOTE,
            "collaborators_ui_accessed"
        )
    }

    private fun deleteNote() {
        NoteUtils.deleteNote(mNote, activity)
        requireActivity().finish()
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
        reloadNoteForMenu()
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

    // The editor may have published or unpublished the note before this page started listening.
    private fun reloadNoteForMenu() {
        val key = mNote?.simperiumKey ?: return
        mNoteEditorStreams.loadNote(key) { note ->
            if (note != null && note.simperiumKey == mNote?.simperiumKey) {
                mNote = note
                activity?.invalidateMenu()
            }
        }
    }

    override fun currentNoteKey(): String? = mNote?.simperiumKey

    override fun onNoteModifiedRemotely(refreshed: Note) {
        mNote = refreshed
        updateMarkdown(refreshed.content)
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
