package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuCompat
import androidx.core.view.MenuProvider
import androidx.core.view.get
import androidx.core.view.size
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_NOTE
import com.automattic.simplenote.databinding.FragmentNoteErrorBinding
import com.automattic.simplenote.databinding.FragmentNoteMarkdownBinding
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.ScrollPositionStore
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.markdown.SimplenoteMarkdownFlavorDescriptor
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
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
    @Inject lateinit var scrollPositionStore: ScrollPositionStore
    private lateinit var mNoteEditorStreams: NoteEditorStreams
    private var mNote: Note? = null
    private var mScrollView: NestedScrollView? = null
    private var mIsRestoringScroll = false
    private var mRestoreTargetY = 0
    private val mScrollRestoreHandler = Handler(Looper.getMainLooper())
    private var mScrollRestoreRunnable: Runnable? = null
    private var mCss: String? = null
    private var mMarkdown: WebView? = null
    private var mIsLoadingNote = false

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
            copyLinkItem.isEnabled = false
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

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        AppLog.add(Type.SCREEN, "Created (NoteMarkdownFragment)")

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
            val scrollView = markdownBinding.root
            layout = scrollView
            mScrollView = scrollView
            scrollView.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    mIsRestoringScroll = false
                }
                false
            }
            scrollView.setOnScrollChangeListener { view, _, scrollY, _, _ ->
                if (mIsRestoringScroll) {
                    if (scrollY == mRestoreTargetY || !view.canScrollVertically(1)) {
                        mIsRestoringScroll = false
                    }
                    return@setOnScrollChangeListener
                }
                mNote?.simperiumKey?.let { key ->
                    scrollPositionStore.record(key, scrollY)
                }
            }
            mMarkdown = markdownBinding.markdown

            val delay = requireContext().resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
            mMarkdown?.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)

                    mScrollRestoreRunnable?.let { mScrollRestoreHandler.removeCallbacks(it) }
                    val restoreRunnable = Runnable {
                        val currentScrollView = mScrollView ?: return@Runnable
                        val key = mNote?.simperiumKey ?: return@Runnable
                        val targetY = scrollPositionStore.get(key)
                        if (targetY != currentScrollView.scrollY) {
                            mIsRestoringScroll = true
                            mRestoreTargetY = targetY
                            currentScrollView.smoothScrollTo(0, targetY)
                            if (!currentScrollView.canScrollVertically(1) && !currentScrollView.canScrollVertically(-1)) {
                                mIsRestoringScroll = false
                            }
                        }
                    }
                    mScrollRestoreRunnable = restoreRunnable
                    mScrollRestoreHandler.postDelayed(restoreRunnable, delay)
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

    override fun onPause() {
        super.onPause()
        if (::scrollPositionStore.isInitialized) {
            scrollPositionStore.flush()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mScrollRestoreRunnable?.let { mScrollRestoreHandler.removeCallbacks(it) }
        mScrollRestoreRunnable = null
        mIsRestoringScroll = false
        mScrollView?.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
        mScrollView?.setOnTouchListener(null)
        mScrollView = null
        if (::scrollPositionStore.isInitialized) {
            scrollPositionStore.flush()
        }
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

    override fun onResume() {
        super.onResume()
        // First inflation of the webview may invalidate the value of uiMode,
        // so we re-apply it to make sure that the webview has the right css files
        // Check https://issuetracker.google.com/issues/37124582 for more details
        (requireActivity() as AppCompatActivity).delegate.applyDayNight()
        checkWebView()
        mNoteEditorStreams.startChangeCollection(this)
        AppLog.add(Type.SYNC, "Added note bucket listener (NoteMarkdownFragment)")
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Resumed (NoteMarkdownFragment)")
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

    fun updateMarkdown(text: String) {
        mMarkdown?.let { markdown ->
            mCss?.let { css ->
                markdown.loadDataWithBaseURL(null, getMarkdownFormattedContent(css, text), "text/html", "utf-8", null)
            }
        }
    }
}
