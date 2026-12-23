package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.util.SparseIntArray
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CursorAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.core.app.ShareCompat
import androidx.core.view.MenuCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.automattic.android.tracks.crashlogging.CrashLogging
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_NOTE
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_CHECKLIST_INSERTED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_NOTE_CONTENT_SHARED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_NOTE_EDITED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_NOTE_PUBLISHED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_NOTE_UNPUBLISHED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.MatchOffsetHighlighter
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.SimplenoteMovementMethod
import com.automattic.simplenote.utils.SpaceTokenizer
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView.OnTagAddedListener
import com.automattic.simplenote.utils.TextHighlighter
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.automattic.simplenote.viewmodels.NoteEditorViewModel
import com.automattic.simplenote.viewmodels.NoteEditorViewModel.NoteEditorEvent
import com.automattic.simplenote.widgets.ChecklistTyping
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.GhostMissingException
import com.simperium.client.Query
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import javax.inject.Inject

@AndroidEntryPoint
class NoteEditorFragment :
    Fragment(),
    Bucket.OnBeforeUpdateObjectListener<Note>,
    NoteEditorStreams.ChangeListener,
    TextWatcher,
    OnTagAddedListener,
    View.OnFocusChangeListener,
    SimplenoteEditText.OnSelectionChangedListener,
    SimplenoteEditText.OnCheckboxToggledListener {

    @Inject
    lateinit var mCrashLogging: CrashLogging
    private var mNote: Note? = null
    private val mAutoSaveRunnable = Runnable { saveAndSyncNote() }

    @Inject
    lateinit var mNotesBucket: Bucket<Note>

    @Inject
    lateinit var mTagsBucket: Bucket<Tag>

    @Inject
    lateinit var notesRepository: NotesRepository
    private var mRootView: View? = null
    private var mTagPadding: View? = null
    private var mContentEditText: SimplenoteEditText? = null
    private var mTagChips: ChipGroup? = null
    private var mTagInput: TagsMultiAutoCompleteTextView? = null
    private var mAutoSaveHandler: Handler? = null
    private var mPublishTimeoutHandler: Handler? = null
    private var mHistoryTimeoutHandler: Handler? = null
    private var mPlaceholderView: LinearLayout? = null
    private var mLinkAutocompleteAdapter: CursorAdapter? = null
    private var mTagAutocompleteAdapter: CursorAdapter? = null
    private var mIsLoadingNote = false
        set(value) {
            field = value
            historyViewModel?.setNoteLoading(value)
        }

    // DODROID-884: cursor position/focus to restore after activity recreation; -1 = none
    private var mRestoreCursorPosition = -1
    private var mRestoreContentFocus = false
    private var mIsMarkdownEnabled = false
    private var mIsPreviewEnabled = false
    private var mActionMode: ActionMode? = null
    private var mChecklistMenuItem: MenuItem? = null
    private var mCopyMenuItem: MenuItem? = null
    private var mInformationMenuItem: MenuItem? = null
    private var mShareMenuItem: MenuItem? = null
    private var mViewLinkMenuItem: MenuItem? = null
    private var mLinkUrl: String? = null
    private var mLinkText: String? = null
    private var mHighlighter: MatchOffsetHighlighter? = null
    private var mBrowserIcon: Drawable? = null
    private var mCallIcon: Drawable? = null
    private var mCopyIcon: Drawable? = null
    private var mEmailIcon: Drawable? = null
    private var mLinkIcon: Drawable? = null
    private var mMapIcon: Drawable? = null
    private var mShareIcon: Drawable? = null
    private var mMatchHighlighter: MatchOffsetHighlighter.SpanFactory? = null
    private var mMatchOffsets: String? = null
    private var mSearchMatchIndexedContent: String? = null
    private val mSearchMatchCharacterLocations = SparseIntArray()
    private var mChecklistTyping: ChecklistTyping? = null

    // A remote update of the open note arrived while the history sheet was showing a revision in the editor.
    private var mHasRemoteUpdateDuringHistory = false

    // The editor holds a history revision rather than the note, from the sheet's show until Cancel, Restore, a
    // dismiss, the timeout or closeHistory. Unlike the sheet's dialog, it stays set while the host is stopped and
    // the dialog hidden. Read on Simperium's and the save's background threads.
    @Volatile
    private var mIsHistoryPreviewActive = false

    // The editor text and the stored content of the open note when the two last matched: after a load, a refresh
    // or a save. Text equal to the first has no local edits; stored content other than the second changed
    // elsewhere. A stopped editor hears of no changes, so it compares them before saving and when it resumes.
    // Written on the save's background thread.
    @Volatile
    private var mSyncedEditorContent: String? = null

    @Volatile
    private var mSyncedStoredContent: String? = null

    // Held from a save until the two above describe it.
    private val mSaveLock = Any()

    // Changes with each save of the editor, so a read can tell whether one happened meanwhile. Needs mSaveLock.
    private var mSaveCount = 0

    private var mError: LinearLayout? = null
    private var mNoteMarkdownFragment: NoteMarkdownFragment? = null
    private var mPreferences: SharedPreferences? = null
    private var mCss: String? = null
    private var mMarkdown: WebView? = null
    private var mIsPaused = false
    private var mIsKeyboardVisible = false
    private var mKeyboardState = NoteEditorKeyboardState(false)
    private var mIsFromWidget = false

    private var viewModel: NoteEditorViewModel? = null
    private var historyViewModel: HistoryBottomSheetViewModel? = null

    // The system rebuilt the history sheet with this editor, and its versions have to be loaded again.
    private var mIsReloadingHistory = false
    private val mHistoryReloadRunnable = Runnable { requestRevisionsOfRebuiltSheet() }

    private var mNoteEditorStreams: NoteEditorStreams? = null

    // Hides the history bottom sheet if no revisions are loaded
    private val mHistoryTimeoutRunnable = Runnable {
        if (!isAdded) {
            return@Runnable
        }

        requireActivity().runOnUiThread {
            val historyBottomSheet = findHistoryBottomSheet()
            val dialog = historyBottomSheet?.dialog

            if (historyBottomSheet != null && dialog != null && dialog.isShowing &&
                !historyBottomSheet.isHistoryLoaded
            ) {
                historyBottomSheet.dismiss()
                Toast.makeText(activity, R.string.error_history, Toast.LENGTH_LONG).show()
                refreshRemoteUpdateHeldDuringHistory()
                mIsHistoryPreviewActive = false
                stopReloadingHistory()
            }
        }
    }

    // The note the share sheet was opened for. Its actions only act on that note.
    private var mShareSheetNoteKey: String? = null

    // The user typed in the editor since it last showed the stored note, e.g. on a load or a remote update.
    private var mHasTypedSinceShown = false

    // Posted by showMarkdown(). The editor can be removed (two-pane rotation to portrait) or its activity
    // destroyed before it runs; isDetached stays false then, so check isAdded and skip the refresh.
    private val mInvalidateOptionsMenuRunnable = Runnable {
        if (isAdded) {
            activity?.invalidateOptionsMenu()
        }
    }

    // Contextual action bar for dealing with links
    private val mActionModeCallback: ActionMode.Callback = object : ActionMode.Callback {
        // Called when the action mode is created; startActionMode() was called
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            // Inflate a menu resource providing context menu items
            val inflater: MenuInflater? = mode.menuInflater

            if (inflater != null) {
                inflater.inflate(R.menu.view_link, menu)
                mCopyMenuItem = menu.findItem(R.id.menu_copy)
                mShareMenuItem = menu.findItem(R.id.menu_share)
                mViewLinkMenuItem = menu.findItem(R.id.menu_view_link)
                mode.title = getString(R.string.link)
                mode.setTitleOptionalHint(false)

                DrawableUtils.tintMenuWithAttribute(requireActivity(), menu, R.attr.toolbarIconColor)
            }

            return true
        }

        // Called each time the action mode is shown. Always called after onCreateActionMode, but
        // may be called multiple times if the mode is invalidated.
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            return false // Return false if nothing is done
        }

        // Called when the user selects a contextual menu item
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            return when (item.itemId) {
                R.id.menu_view_link -> {
                    val linkText = mLinkText

                    if (linkText != null) {
                        if (linkText.startsWith(SIMPLENOTE_LINK_PREFIX)) {
                            AnalyticsTracker.track(
                                AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
                                AnalyticsTracker.CATEGORY_LINK,
                                "internote_link_tapped_editor"
                            )
                            SimplenoteLinkify.openNote(requireActivity(), linkText.replace(SIMPLENOTE_LINK_PREFIX, ""))
                        } else if (!mLinkUrl!!.startsWith("geo:") &&
                            !mLinkUrl!!.startsWith("mailto:") &&
                            !mLinkUrl!!.startsWith("tel:")
                        ) {
                            try {
                                BrowserUtils.launchBrowserOrShowError(requireContext(), linkText)
                            } catch (e: Exception) {
                                BrowserUtils.showDialogErrorException(requireContext(), linkText)
                                e.printStackTrace()
                            }
                        } else {
                            val uri = Uri.parse(mLinkUrl!!)
                            val i = Intent(Intent.ACTION_VIEW)
                            i.data = uri
                            startActivity(i)
                        }

                        mode.finish() // Action picked, so close the CAB
                    }

                    true
                }
                R.id.menu_copy -> {
                    if (mLinkText != null && activity != null) {
                        if (BrowserUtils.copyToClipboard(requireContext(), mLinkText)) {
                            Snackbar.make(mRootView!!, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                        } else {
                            Snackbar.make(mRootView!!, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                        }

                        mode.finish()
                    }

                    true
                }
                R.id.menu_share -> {
                    if (mLinkText != null) {
                        showShare(mLinkText)
                        mode.finish()
                    }

                    true
                }
                else -> false
            }
        }

        // Called when the user exits the action mode
        override fun onDestroyActionMode(mode: ActionMode) {
            if (mActionMode != null) {
                mActionMode!!.subtitle = ""
                mActionMode = null
            }
        }
    }
    private var mPublishingSnackbar: Snackbar? = null
    private var mPublishResultSnackbar: Snackbar? = null
    // The note the pending publish or unpublish was started for, so its result never acts on another note.
    private var mPublishNoteKey: String? = null
    private var mHideActionOnSuccess = false

    // Resets note publish status if Simperium never returned the new publish status
    private val mPublishTimeoutRunnable = Runnable {
        if (!isAdded) return@Runnable

        requireActivity().runOnUiThread {
            val note = mNote ?: return@runOnUiThread
            if (note.simperiumKey != mPublishNoteKey) {
                return@runOnUiThread
            }

            note.isPublished = !note.isPublished
            note.save()

            updatePublishedState(false)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Created (NoteEditorFragment)")
        mPreferences = requireContext().getSharedPreferences(
            Simplenote.SCROLL_POSITION_PREFERENCES,
            Context.MODE_PRIVATE
        )

        viewModel = ViewModelProvider(this)[NoteEditorViewModel::class.java]
        historyViewModel = ViewModelProvider(requireActivity())[HistoryBottomSheetViewModel::class.java]
        if (savedInstanceState != null) {
            if (historyViewModel!!.noteKey != null) {
                mIsHistoryPreviewActive = savedInstanceState.getBoolean(STATE_HISTORY_PREVIEW_ACTIVE, false)
                mHasRemoteUpdateDuringHistory =
                    savedInstanceState.getBoolean(STATE_REMOTE_UPDATE_DURING_HISTORY, false)
                mIsReloadingHistory = mIsHistoryPreviewActive && historyViewModel!!.revisions == null
            }
            mShareSheetNoteKey = savedInstanceState.getString(STATE_SHARE_SHEET_NOTE_KEY)
        }
        registerSheetResultListeners()
        setObservers()

        mNoteEditorStreams = NoteEditorStreams(notesRepository, lifecycleScope)

        val iconContext = requireActivity()
        mCallIcon = DrawableUtils.tintDrawableWithAttribute(
            iconContext,
            R.drawable.ic_call_white_24dp,
            R.attr.colorPrimary
        )
        mEmailIcon = DrawableUtils.tintDrawableWithAttribute(iconContext, R.drawable.ic_email_24dp, R.attr.colorPrimary)
        mLinkIcon = DrawableUtils.tintDrawableWithAttribute(iconContext, R.drawable.ic_note_24dp, R.attr.colorPrimary)
        mMapIcon = DrawableUtils.tintDrawableWithAttribute(iconContext, R.drawable.ic_map_24dp, R.attr.colorPrimary)
        mBrowserIcon = DrawableUtils.tintDrawableWithAttribute(
            iconContext,
            R.drawable.ic_browser_24dp,
            R.attr.colorPrimary
        )
        mCopyIcon = DrawableUtils.tintDrawableWithAttribute(iconContext, R.drawable.ic_copy_24dp, R.attr.colorPrimary)
        mShareIcon = DrawableUtils.tintDrawableWithAttribute(iconContext, R.drawable.ic_share_24dp, R.attr.colorPrimary)

        mAutoSaveHandler = Handler()
        mPublishTimeoutHandler = Handler()
        mHistoryTimeoutHandler = Handler()

        mMatchHighlighter = TextHighlighter(
            requireActivity(),
            R.attr.editorSearchHighlightForegroundColor,
            R.attr.editorSearchHighlightBackgroundColor
        )
        mTagAutocompleteAdapter = object : CursorAdapter(activity, null, 0x0) {
            override fun newView(context: Context?, cursor: Cursor?, parent: ViewGroup?): View? {
                val hostActivity = context as Activity? ?: return null
                return hostActivity.layoutInflater.inflate(R.layout.autocomplete_list_item, null)
            }

            override fun bindView(view: View?, context: Context?, cursor: Cursor?) {
                val textView = view as TextView
                textView.text = convertToString(cursor)
            }

            override fun convertToString(cursor: Cursor?): CharSequence? {
                return cursor!!.getString(cursor.getColumnIndexOrThrow(Tag.NAME_PROPERTY))
            }

            override fun runQueryOnBackgroundThread(filter: CharSequence?): Cursor? {
                if (activity == null || !this@NoteEditorFragment::mTagsBucket.isInitialized) return null
                val query: Query<Tag> = mTagsBucket.query()
                // make the tag name available to the cursor
                query.include(Tag.NAME_PROPERTY)
                // sort the tags by their names
                query.order(Tag.NAME_PROPERTY)
                // if there's a filter string find only matching tag names
                if (filter != null) {
                    query.where(Tag.NAME_PROPERTY, Query.ComparisonType.LIKE, String.format("%s%%", filter))
                }
                return query.execute()
            }
        }

        mLinkAutocompleteAdapter = object : CursorAdapter(getContext(), null, 0x0) {
            private val mActivity: Activity = requireActivity()

            override fun bindView(view: View?, context: Context?, cursor: Cursor?) {
                (view as TextView).text = convertToString(cursor)
            }

            override fun convertToString(cursor: Cursor?): CharSequence? {
                return cursor!!.getString(cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME))
            }

            override fun newView(context: Context?, cursor: Cursor?, parent: ViewGroup?): View? {
                return mActivity.layoutInflater.inflate(R.layout.autocomplete_list_item, null)
            }

            override fun runQueryOnBackgroundThread(filter: CharSequence?): Cursor? {
                if (filter == null) {
                    return null
                }

                val sortOrder = SortOrder.fromPreference(
                    PrefUtils.getIntPref(requireContext(), PrefUtils.PREF_SORT_ORDER)
                )
                val result = mNoteEditorStreams!!.interlinkSuggestions(filter.toString(), sortOrder)

                if (result !is NoteQueryResult.Notes) {
                    return null
                }

                val cursor: Cursor = result.cursor

                val heightAutocomplete = DisplayUtils.dpToPx(requireContext(), cursor.count * 48)
                val heightDisplay = DisplayUtils.getDisplayPixelSize(requireContext()).y
                val heightDropdown = minOf(heightDisplay / 4, heightAutocomplete)

                mActivity.runOnUiThread {
                    mContentEditText!!.dropDownHeight = heightDropdown
                }
                return cursor
            }
        }

        WidgetUtils.updateNoteWidgets(requireActivity().applicationContext)
    }

    @Suppress("DEPRECATION")
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val rootView = inflater.inflate(R.layout.fragment_note_editor, container, false)
        mRootView = rootView
        val contentEditText: SimplenoteEditText = rootView.findViewById(R.id.note_content)
        mContentEditText = contentEditText
        mChecklistTyping = ChecklistTyping(contentEditText)
        // DODROID-884: don't persist the (potentially huge) note body in saved instance
        // state — it overflows the binder transaction limit on activityStopped. The content
        // is restored from Simperium (mNote.getContent()) on resume, so view-state text is
        // redundant.
        contentEditText.isSaveEnabled = false
        // DODROID-884: stop feeding the body to ContentCapture, which on Pixel devices
        // overflows the on-device "Play Protect" service (com.google.android.odad) for
        // large notes.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            contentEditText.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        }
        if (savedInstanceState != null) {
            mRestoreCursorPosition = savedInstanceState.getInt(STATE_CURSOR_POSITION, -1)
            mRestoreContentFocus = savedInstanceState.getBoolean(STATE_CONTENT_HAS_FOCUS, false)
            mKeyboardState = NoteEditorKeyboardState(
                savedInstanceState.getBoolean(STATE_KEYBOARD_DISMISSED, false)
            )
        }
        contentEditText.addOnSelectionChangedListener(this)
        contentEditText.setOnCheckboxToggledListener(this)
        contentEditText.setOnChecklistErrorListener { error ->
            mCrashLogging.sendReport(error, emptyMap(), null)
        }
        contentEditText.movementMethod = SimplenoteMovementMethod.getInstance()
        contentEditText.onFocusChangeListener = this
        contentEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, PrefUtils.getFontSize(requireContext()).toFloat())
        contentEditText.setDropDownBackgroundResource(R.drawable.bg_list_popup)
        contentEditText.setAdapter(mLinkAutocompleteAdapter!!)
        val tagInput: TagsMultiAutoCompleteTextView = rootView.findViewById(R.id.tag_input)
        mTagInput = tagInput
        tagInput.setBucketTag(mTagsBucket)
        tagInput.setDropDownBackgroundResource(R.drawable.bg_list_popup)
        tagInput.setTokenizer(SpaceTokenizer())
        tagInput.setAdapter(mTagAutocompleteAdapter!!)
        tagInput.onFocusChangeListener = this
        mTagChips = rootView.findViewById(R.id.tag_chips)
        mTagPadding = rootView.findViewById(R.id.tag_padding)
        mHighlighter = MatchOffsetHighlighter(mMatchHighlighter!!, contentEditText)
        mPlaceholderView = rootView.findViewById(R.id.placeholder)
        trackKeyboardVisibility()

        if (DisplayUtils.isLargeScreenLandscape(requireActivity()) && mNote == null) {
            mPlaceholderView!!.visibility = View.VISIBLE
            requireActivity().invalidateOptionsMenu()

            if (BrowserUtils.isWebViewInstalled(requireContext())) {
                (rootView.findViewById<View>(R.id.stub_webview) as ViewStub).inflate()
                mMarkdown = mRootView!!.findViewById(R.id.markdown)
                mMarkdown!!.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        super.onPageFinished(view, url)
                        if (mMarkdown!!.visibility == View.VISIBLE) {
                            Handler().postDelayed(
                                {
                                    if (mNote != null && mNote!!.simperiumKey != null) {
                                        (mRootView as NestedScrollView).scrollTo(
                                            0,
                                            mPreferences!!.getInt(mNote!!.simperiumKey, 0)
                                        )
                                    }
                                },
                                requireContext().resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
                            )
                        }
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url.toString()

                        if (url.startsWith(SIMPLENOTE_LINK_PREFIX)) {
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
                (rootView.findViewById<View>(R.id.stub_error) as ViewStub).inflate()
                mError = mRootView!!.findViewById(R.id.error)
                mRootView!!.findViewById<View>(R.id.button).setOnClickListener {
                    BrowserUtils.launchBrowserOrShowError(requireContext(), BrowserUtils.URL_WEB_VIEW)
                }
            }
        }

        val args = arguments

        if (args != null && args.containsKey(ARG_ITEM_ID)) {
            // Load note if we were passed a note Id
            val key = args.getString(ARG_ITEM_ID)

            if (args.containsKey(ARG_MATCH_OFFSETS)) {
                setMatchOffsets(args.getString(ARG_MATCH_OFFSETS))
            }

            mIsFromWidget = args.getBoolean(ARG_IS_FROM_WIDGET)

            if (mIsFromWidget) {
                AppLog.add(Type.ACTION, "Opened from widget (NoteEditorFragment)")
            } else {
                AppLog.add(Type.ACTION, "Opened from list (NoteEditorFragment)")
            }

            loadNote(key)
        } else if (DisplayUtils.isLargeScreenLandscape(requireActivity()) && savedInstanceState != null) {
            // Restore selected note when in dual pane mode
            val noteId = savedInstanceState.getString(STATE_NOTE_ID)

            if (noteId != null) {
                setNote(noteId)
            }
        }

        if (savedInstanceState != null && mNote == null && !mIsLoadingNote) {
            // No note comes back, e.g. the pane was rebuilt in portrait, so its sheets have nothing to act on.
            closeSheetsBeforeNoteChange()
        }

        setHasOptionsMenu(true)
        return mRootView
    }

    // The Java version observed with the fragment as the lifecycle owner, and this keeps it that way.
    @SuppressLint("FragmentLiveDataObserve")
    private fun setObservers() {
        viewModel!!.uiState.observe(this) { uiState -> updateTagList(uiState.tags) }

        viewModel!!.event.observe(this) { noteEditorEvent ->
            if (context == null) {
                return@observe
            }

            if (noteEditorEvent is NoteEditorEvent.TagAsCollaborator) {
                val collaborator = noteEditorEvent.collaborator
                val toastMessage = getString(R.string.tag_added_as_collaborator, collaborator)
                Toast.makeText(requireContext(), toastMessage, Toast.LENGTH_LONG).show()
            } else if (noteEditorEvent is NoteEditorEvent.InvalidTag) {
                Toast.makeText(requireContext(), R.string.invalid_tag, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // If the user changes configuration and is still traversing keywords, we need to keep the scroll to the last
        // keyword checked
        if (mMatchOffsets != null) {
            // mContentEditText.getLayout() can be null after a configuration change, thus, we need to check when the
            // layout becomes available so that the scroll position can be set.
            mRootView!!.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (mContentEditText!!.layout != null) {
                        setScroll()
                        mRootView!!.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    return true
                }
            })
        }

        hideToolbarForLandscapeEditing()
    }

    private fun getFirstSearchMatchLocation(): Int {
        val editorActivity = activity
        if (editorActivity is NoteEditorActivity) {
            val byteLocation = editorActivity.getCurrentSearchMatchIndexLocation()
            return getSearchMatchCharacterLocation(byteLocation)
        }

        val defaultFirstLocation = MatchOffsetHighlighter.getFirstMatchLocation(
            mContentEditText!!.text,
            mMatchOffsets,
            getSearchMatchIndexedContent()
        )

        return defaultFirstLocation
    }

    private fun getSearchMatchCharacterLocation(byteLocation: Int): Int {
        val indexedContent = getSearchMatchIndexedContent()
        val cachedIndex = mSearchMatchCharacterLocations.indexOfKey(byteLocation)
        if (cachedIndex >= 0) {
            return mSearchMatchCharacterLocations.valueAt(cachedIndex)
        }

        val characterLocation = MatchOffsetHighlighter.getCharacterLocation(
            mContentEditText!!.text,
            indexedContent,
            byteLocation
        )
        mSearchMatchCharacterLocations.put(byteLocation, characterLocation)
        return characterLocation
    }

    private fun getSearchMatchIndexedContent(): String? {
        if (mSearchMatchIndexedContent == null) {
            mSearchMatchIndexedContent = if (mNote == null) {
                mContentEditText!!.plainTextContent
            } else {
                mNote!!.content
            }
        }
        return mSearchMatchIndexedContent
    }

    private fun setMatchOffsets(matchOffsets: String?) {
        mMatchOffsets = matchOffsets
        mSearchMatchIndexedContent = null
        mSearchMatchCharacterLocations.clear()
    }

    private fun setScroll() {
        // If a note was loaded with search matches, scroll to the first match in the editor
        if (mMatchOffsets != null) {
            if (!isAdded) {
                return
            }

            // Get the character location of the first search match
            val matchLocation = getFirstSearchMatchLocation()
            if (matchLocation == 0) {
                return
            }

            mContentEditText!!.scrollViewportToOffset(mRootView as NestedScrollView, matchLocation, true)
        } else if (mNote != null && mNote!!.simperiumKey != null) {
            val savedScroll = mPreferences!!.getInt(mNote!!.simperiumKey, 0)
            mContentEditText!!.scrollViewportTo(mRootView as NestedScrollView, savedScroll)
            mRootView!!.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                if (mNote != null) {
                    mPreferences!!.edit().putInt(mNote!!.simperiumKey, scrollY).apply()
                }
            }
        }
    }

    fun removeScrollListener() {
        mRootView!!.setOnScrollChangeListener(null)
    }

    fun scrollToMatch(location: Int) {
        if (isAdded && view != null && mMatchOffsets != null) {
            val characterLocation = getSearchMatchCharacterLocation(location)
            mContentEditText!!.scrollViewportToOffset(mRootView as NestedScrollView, characterLocation, true)
        }
    }

    override fun onResume() {
        super.onResume()
        checkWebView()
        mIsPaused = false
        mNoteEditorStreams!!.startChangeCollection(this)
        mNotesBucket.addOnBeforeUpdateObjectListener(this)
        AppLog.add(Type.SYNC, "Added note bucket listener (NoteEditorFragment)")
        refreshTagsChangedElsewhere()
        mTagInput!!.setOnTagAddedListener(this)
        showNoteChangedWhileAway()
        reloadHistoryOfRebuiltSheet()

        val contentEditText = mContentEditText
        if (contentEditText != null) {
            contentEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, PrefUtils.getFontSize(requireContext()).toFloat())

            if (mKeyboardState.shouldShowKeyboardOnResume(contentEditText.hasFocus())) {
                showSoftKeyboard()
            }
        }
    }

    private fun refreshTagsChangedElsewhere() {
        val note = mNote ?: return
        if (mIsLoadingNote) {
            return
        }

        readTagsChangedElsewhere(note)

        // The save on pause can have read the new tags already, without showing them.
        if (viewModel!!.isShowingTagsOf(note)) {
            return
        }

        val typedTag = mTagInput!!.text.toString()
        viewModel!!.update(note)
        mTagInput!!.setText(typedTag)
        mTagInput!!.setSelection(mTagInput!!.length())
    }

    // The Collaborators and Edit Tags screens save tags through their own copy of the note, and a rename started in
    // Edit Tags can still be running while the editor is open. Adding or removing a tag here saves the whole list, so
    // it has to start from the newest one. This reads on the main thread, as onPause() does, so that no tag can be
    // added before the list is current.
    private fun readTagsChangedElsewhere(note: Note) {
        val storedNote = try {
            mNotesBucket.getNewest(note.simperiumKey)
        } catch (exception: BucketObjectMissingException) {
            return
        }

        // An older stored note means the editor's own last save is still being stored. A date in the future is not
        // the editor's own: it came from a device whose clock runs ahead.
        val isOwnSavePending = storedNote.modificationDate.before(note.modificationDate) &&
            !note.modificationDate.after(Calendar.getInstance())
        if (isOwnSavePending) {
            return
        }

        if (storedNote.tags != note.tags) {
            note.tags = storedNote.tags
        }
    }

    /**
     * A paused editor stops hearing of changes to its note once anything saves, so an edit synced from another
     * device or made in another editor, e.g. one a widget opened, never reached it. Its own edits were saved on
     * pause. Show the stored note when only it changed, rather than letting the next save write the old text
     * over it. The note is read off the main thread.
     */
    private fun showNoteChangedWhileAway() {
        val openNote = mNote ?: return

        if (mContentEditText == null || mIsLoadingNote) {
            return
        }

        val saveCountBeforeRead = synchronized(mSaveLock) { mSaveCount }
        mNoteEditorStreams!!.loadNote(openNote.simperiumKey) { storedNote ->
            val isSavedSinceRead = synchronized(mSaveLock) { mSaveCount != saveCountBeforeRead }

            if (isSavedSinceRead) {
                // The editor saved during the read, which may predate that save.
                showNoteChangedWhileAway()
            } else if (storedNote != null) {
                showStoredNoteChangedWhileAway(storedNote)
            }
        }
    }

    private fun showStoredNoteChangedWhileAway(storedNote: Note) {
        val contentEditText = mContentEditText ?: return

        if (!isResumed || mIsLoadingNote || mNote?.simperiumKey != storedNote.simperiumKey) {
            return
        }

        if (storedNote.content == mSyncedStoredContent) {
            return
        }

        if (isHistoryPreviewActive()) {
            // The sheet takes it as its newest version, and the editor shows it when the sheet closes.
            updateNote(storedNote)
            return
        }

        val editorContent = contentEditText.plainTextContent
        if (editorContent == mSyncedEditorContent || editorContent == storedNote.content) {
            mNote = storedNote
            refreshContent(isNoteUpdate = true, saveUpdate = false)
        } else {
            keepEditsChangedElsewhere(storedNote, editorContent)
        }
    }

    private fun checkWebView() {
        // When a WebView is installed and mMarkdown is null on a large landscape device, a WebView
        // was not installed when the fragment was created.  So, recreate the activity to refresh
        // the editor view.
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown == null &&
            DisplayUtils.isLargeScreenLandscape(requireContext())
        ) {
            requireActivity().recreate()
        }
    }

    private var mWindowFocusChangeListener: ViewTreeObserver.OnWindowFocusChangeListener? = null
    private var mKeyboardStateFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null
    private val mKeyboardCommitHandler = Handler(Looper.getMainLooper())
    private val mKeyboardCommitRunnable = Runnable { mKeyboardState.commitPendingDismissal() }

    private fun showSoftKeyboard() {
        if (activity == null || mContentEditText == null) {
            return
        }

        if (mContentEditText!!.hasWindowFocus()) {
            val controller = WindowCompat.getInsetsController(requireActivity().window, mContentEditText!!)
            controller.show(WindowInsetsCompat.Type.ime())
        } else {
            removeWindowFocusListener()
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    removeWindowFocusListener()
                    if (activity != null && mContentEditText != null) {
                        val controller = WindowCompat.getInsetsController(requireActivity().window, mContentEditText!!)
                        controller.show(WindowInsetsCompat.Type.ime())
                    }
                }
            }
            mWindowFocusChangeListener = listener
            mContentEditText!!.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        }
    }

    private fun removeWindowFocusListener() {
        if (mWindowFocusChangeListener != null && mContentEditText != null) {
            mContentEditText!!.viewTreeObserver.removeOnWindowFocusChangeListener(mWindowFocusChangeListener)
            mWindowFocusChangeListener = null
        }
    }

    private fun registerKeyboardStateFocusListener() {
        if (mKeyboardStateFocusListener == null && mContentEditText != null) {
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (!hasFocus) {
                    mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
                }
                mKeyboardState.onWindowFocusChanged(hasFocus)
            }
            mKeyboardStateFocusListener = listener
            mContentEditText!!.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        }
    }

    private fun removeKeyboardStateFocusListener() {
        if (mKeyboardStateFocusListener != null && mContentEditText != null) {
            mContentEditText!!.viewTreeObserver.removeOnWindowFocusChangeListener(mKeyboardStateFocusListener)
            mKeyboardStateFocusListener = null
        }
    }

    override fun onPause() {
        super.onPause() // Always call the superclass method first
        mIsPaused = true

        mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
        mKeyboardState.onPause()
        removeWindowFocusListener()

        // Hide soft keyboard if it is showing...
        DisplayUtils.hideKeyboard(mContentEditText)

        mTagInput!!.setOnTagAddedListener(null)

        mAutoSaveHandler?.let { handler ->
            handler.removeCallbacks(mAutoSaveRunnable)
            handler.post(mAutoSaveRunnable)
        }

        mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)

        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryReloadRunnable)

        mHighlighter!!.stop()
        saveNote()
        AppLog.add(Type.SCREEN, "Paused (NoteEditorFragment)")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
        removeWindowFocusListener()
        removeKeyboardStateFocusListener()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRemoving) {
            dismissSheetsWithoutEditor()
        }
        mNoteEditorStreams!!.stopChangeCollection()
        mNotesBucket.removeOnBeforeUpdateObjectListener(this)
        AppLog.add(Type.SYNC, "Removed note bucket listener (NoteEditorFragment)")
        AppLog.add(Type.SCREEN, "Destroyed (NoteEditorFragment)")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (DisplayUtils.isLargeScreenLandscape(requireActivity()) && mNote != null) {
            outState.putString(STATE_NOTE_ID, mNote!!.simperiumKey)
        }

        // DODROID-884: persist the cursor position/focus the EditText no longer saves itself.
        val contentEditText = mContentEditText
        if (contentEditText != null) {
            outState.putInt(STATE_CURSOR_POSITION, contentEditText.selectionStart)
            outState.putBoolean(STATE_CONTENT_HAS_FOCUS, contentEditText.hasFocus())
            outState.putBoolean(STATE_KEYBOARD_DISMISSED, mKeyboardState.isDismissed)
        }

        outState.putBoolean(STATE_HISTORY_PREVIEW_ACTIVE, mIsHistoryPreviewActive)
        outState.putBoolean(STATE_REMOTE_UPDATE_DURING_HISTORY, mHasRemoteUpdateDuringHistory)
        outState.putString(STATE_SHARE_SHEET_NOTE_KEY, mShareSheetNoteKey)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        if (!isAdded) {
            return
        }

        // NotesActivity's two-pane menu already holds the editor items. NoteEditorActivity needs them inflated here,
        // even when it was opened in a large landscape window (from a widget or an internote link).
        if (!mIsFromWidget && activity is NotesActivity && DisplayUtils.isLargeScreenLandscape(requireActivity()) &&
            mNoteMarkdownFragment == null
        ) {
            return
        }

        inflater.inflate(R.menu.note_editor, menu)
        MenuCompat.setGroupDividerEnabled(menu, true)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.menu_checklist -> {
                insertChecklist()
                true
            }
            R.id.menu_copy -> {
                // A menu opened before the pane lost its note can still offer the item.
                val note = mNote ?: return true
                if (BrowserUtils.copyToClipboard(requireContext(), note.publishedUrl)) {
                    HapticFeedbackUtils.performConfirm(mRootView)
                    Snackbar.make(mRootView!!, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                } else {
                    HapticFeedbackUtils.performReject(mRootView)
                    Snackbar.make(mRootView!!, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                }

                true
            }
            R.id.menu_copy_internal -> {
                val note = mNote ?: return true
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                    AnalyticsTracker.CATEGORY_LINK,
                    "internote_link_copied_editor"
                )
                val noteLink = SimplenoteLinkify.getNoteLinkWithTitle(note.title, note.simperiumKey)
                if (BrowserUtils.copyToClipboard(requireContext(), noteLink)) {
                    HapticFeedbackUtils.performConfirm(mRootView)
                    Snackbar.make(mRootView!!, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                } else {
                    HapticFeedbackUtils.performReject(mRootView)
                    Snackbar.make(mRootView!!, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                }

                true
            }
            R.id.menu_collaborators -> {
                navigateToCollaborators()
                true
            }
            R.id.menu_history -> {
                showHistory()
                true
            }
            R.id.menu_info -> {
                showInfo()
                true
            }
            R.id.menu_markdown -> {
                HapticFeedbackUtils.performConfirm(mRootView)
                setMarkdown(!item.isChecked)
                true
            }
            R.id.menu_pin -> {
                HapticFeedbackUtils.performConfirm(mRootView)
                NoteUtils.setNotePin(mNote, !item.isChecked, requireActivity()) { refreshed ->
                    // The pane may show another note by the time the pin is stored.
                    if (refreshed != null && refreshed.simperiumKey == mNote?.simperiumKey) {
                        mNote = refreshed
                    }

                    activity?.invalidateOptionsMenu()
                }
                true
            }
            R.id.menu_publish -> {
                if (item.isChecked) {
                    unpublishNote()
                } else {
                    publishNote()
                }

                true
            }
            R.id.menu_share -> {
                shareNote()
                true
            }
            R.id.menu_delete -> {
                NoteUtils.showDialogDeletePermanently(requireActivity(), mNote)
                true
            }
            R.id.menu_trash -> {
                if (!isAdded) {
                    return false
                }

                HapticFeedbackUtils.performConfirm(mRootView)
                deleteNote()
                true
            }
            android.R.id.home -> {
                AppLog.add(Type.ACTION, "Tapped back arrow in app bar (NoteEditorFragment)")
                if (!isAdded) {
                    return false
                }

                requireActivity().finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun navigateToCollaborators() {
        if (activity == null || mNote == null) {
            return
        }

        val intent = Intent(requireActivity(), CollaboratorsActivity::class.java)
        intent.putExtra(CollaboratorsActivity.NOTE_ID_ARG, mNote!!.simperiumKey)
        startActivity(intent)

        AnalyticsTracker.track(
            AnalyticsTracker.Stat.EDITOR_COLLABORATORS_ACCESSED,
            CATEGORY_NOTE,
            "collaborators_ui_accessed"
        )
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onPrepareOptionsMenu(menu: Menu) {
        val note = mNote
        // Every menu with the editor items has all of them, so a missing info item means there are none to prepare.
        val infoItem = menu.findItem(R.id.menu_info)
        if (note != null && infoItem != null) {
            val pinItem = menu.findItem(R.id.menu_pin)
            val shareItem = menu.findItem(R.id.menu_share)
            val historyItem = menu.findItem(R.id.menu_history)
            val publishItem = menu.findItem(R.id.menu_publish)
            val copyLinkItem = menu.findItem(R.id.menu_copy)
            val markdownItem = menu.findItem(R.id.menu_markdown)
            val deleteItem = menu.findItem(R.id.menu_delete)
            val trashItem = menu.findItem(R.id.menu_trash)
            val checklistItem = menu.findItem(R.id.menu_checklist)
            mChecklistMenuItem = checklistItem
            mInformationMenuItem = infoItem.setVisible(true)

            pinItem.isChecked = note.isPinned
            publishItem.isChecked = note.isPublished
            markdownItem.isChecked = note.isMarkdownEnabled

            // Disable actions when note is in Trash or markdown view is shown on large device.
            if (note.isDeleted || (mMarkdown != null && mMarkdown!!.visibility == View.VISIBLE)) {
                pinItem.isEnabled = false
                shareItem.isEnabled = false
                historyItem.isEnabled = false
                publishItem.isEnabled = false
                copyLinkItem.isEnabled = false
                markdownItem.isEnabled = false
                checklistItem.isEnabled = false
                DrawableUtils.setMenuItemAlpha(checklistItem, 0.3) // 0.3 is 30% opacity.
            } else {
                pinItem.isEnabled = true
                shareItem.isEnabled = true
                historyItem.isEnabled = true
                publishItem.isEnabled = true
                copyLinkItem.isEnabled = note.isPublished
                markdownItem.isEnabled = true
                checklistItem.isEnabled = true
                DrawableUtils.setMenuItemAlpha(checklistItem, 1.0) // 1.0 is 100% opacity.
            }

            // Show delete action only when note is in Trash.
            // Change trash action to restore when note is in Trash.
            if (note.isDeleted) {
                deleteItem.isVisible = true
                trashItem.setTitle(R.string.restore)
            } else {
                deleteItem.isVisible = false
                trashItem.setTitle(R.string.trash)
            }
        }

        DrawableUtils.tintMenuWithAttribute(requireActivity(), menu, R.attr.toolbarIconColor)
        super.onPrepareOptionsMenu(menu)
    }

    fun insertChecklist() {
        DrawableUtils.startAnimatedVectorDrawable(mChecklistMenuItem!!.icon)

        try {
            mContentEditText!!.insertChecklist()
        } catch (e: Exception) {
            e.printStackTrace()
            return
        }

        AnalyticsTracker.track(
            EDITOR_CHECKLIST_INSERTED,
            CATEGORY_NOTE,
            "toolbar_button"
        )
    }

    override fun onCheckboxToggled() {
        clearSearchMatches()

        // Save note (using delay) after toggling a checkbox
        mAutoSaveHandler?.let { handler ->
            handler.removeCallbacks(mAutoSaveRunnable)
            handler.postDelayed(mAutoSaveRunnable, AUTOSAVE_DELAY_MILLIS)
        }
    }

    private fun deleteNote() {
        // Flush pending edits before the trash write moves to the IO dispatcher, so the
        // onPause save that follows finish() has nothing left to race it with.
        saveNote()
        NoteUtils.deleteNote(mNote, activity)
        requireActivity().finish()
    }

    fun clearMarkdown() {
        mMarkdown?.loadDataWithBaseURL("file:///android_asset/", mCss + "", "text/html", "utf-8", null)
    }

    fun hideMarkdown() {
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown != null) {
            mMarkdown!!.visibility = View.INVISIBLE
        } else {
            mError!!.visibility = View.INVISIBLE
        }
    }

    @Suppress("DEPRECATION")
    fun showMarkdown() {
        loadMarkdownData()

        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown != null) {
            mMarkdown!!.visibility = View.VISIBLE
        } else {
            mError!!.visibility = View.VISIBLE
        }

        Handler().postDelayed(
            mInvalidateOptionsMenuRunnable,
            resources.getInteger(R.integer.time_animation).toLong()
        )
    }

    fun shareNote() {
        if (mNote != null) {
            mContentEditText!!.clearFocus()
            showShareSheet()
            AnalyticsTracker.track(
                EDITOR_NOTE_CONTENT_SHARED,
                CATEGORY_NOTE,
                "action_bar_share_button"
            )
        }
    }

    fun showHistory() {
        // Until the load ends, mNote is still the note the pane is leaving.
        if (mIsLoadingNote) {
            return
        }

        if (mNote != null && hasOlderVersions(mNote!!)) {
            mContentEditText!!.clearFocus()
            mHistoryTimeoutHandler!!.postDelayed(mHistoryTimeoutRunnable, HISTORY_TIMEOUT)
            showHistorySheet()
        } else {
            Toast.makeText(activity, R.string.error_history, Toast.LENGTH_LONG).show()
        }
    }

    // The open note can predate the sync of its own last save, which the bucket knows about.
    private fun hasOlderVersions(note: Note): Boolean = note.version > 1 || try {
        mNotesBucket.getKeyVersion(note.simperiumKey) > 1
    } catch (exception: GhostMissingException) {
        false
    }

    fun showInfo() {
        DrawableUtils.startAnimatedVectorDrawable(mInformationMenuItem!!.icon)

        if (mNote != null) {
            mContentEditText!!.clearFocus()
            saveNote()
            showInfoSheet()
        }
    }

    private fun setMarkdown(isChecked: Boolean) {
        mIsMarkdownEnabled = isChecked
        showMarkdownActionOrTabs()
        saveNote()

        // Set preference so that next new note will have markdown enabled.
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val editor = prefs.edit()
        editor.putBoolean(PrefUtils.PREF_MARKDOWN_ENABLED, isChecked)
        editor.apply()
    }

    private fun setMarkdownEnabled(enabled: Boolean) {
        mIsMarkdownEnabled = enabled

        if (mIsMarkdownEnabled) {
            loadMarkdownData()
        }
    }

    private fun showMarkdownActionOrTabs() {
        val hostActivity = activity

        if (hostActivity is NoteEditorActivity) {
            hostActivity.setMarkdownEnabled(mIsMarkdownEnabled)

            if (mIsMarkdownEnabled && mNoteMarkdownFragment == null) {
                // Get markdown fragment and update content
                val noteMarkdownFragment = hostActivity.getNoteMarkdownFragment()
                mNoteMarkdownFragment = noteMarkdownFragment
                noteMarkdownFragment.updateMarkdown(mContentEditText!!.previewTextContent)
            }
        } else if (hostActivity is NotesActivity) {
            setMarkdownEnabled(mIsMarkdownEnabled)
            hostActivity.setMarkdownShowing(false)
        }
    }

    private fun loadMarkdownData() {
        val formattedContent = NoteMarkdownFragment.getMarkdownFormattedContent(
            mCss!!,
            mContentEditText!!.previewTextContent
        )

        mMarkdown?.loadDataWithBaseURL(null, formattedContent, "text/html", "utf-8", null)
    }

    fun setNote(noteID: String?, matchOffsets: String?) {
        mAutoSaveHandler?.removeCallbacks(mAutoSaveRunnable)

        val endedHistoryPreview = isLeavingNoteOfSheets(noteID) && closeSheetsBeforeNoteChange()

        mPlaceholderView!!.visibility = View.GONE
        // The editor's own edits were saved when History opened, and since then it held a revision and maybe an
        // update it never applied. Saving now could write that older copy over the stored note.
        if (!endedHistoryPreview) {
            saveNote()
        }
        setMatchOffsets(matchOffsets)
        loadNote(noteID)
    }

    private fun updateNote(updatedNote: Note) {
        // update note if network change arrived
        mNote = updatedNote

        if (isHistoryPreviewActive()) {
            // The editor shows a history revision, which must not be saved as the note. The sheet takes the
            // update as its newest version, and the editor gets it when the sheet closes without a restore.
            mHasRemoteUpdateDuringHistory = true
            findHistoryBottomSheet()?.onNoteUpdated(updatedNote)
            return
        }

        refreshContent(true)
    }

    // A sheet that went without telling the editor, e.g. one its host dismissed, no longer holds the preview.
    private fun isHistoryPreviewActive(): Boolean = mIsHistoryPreviewActive && findHistoryBottomSheet()?.isAdded == true

    // Applies a remote update held back while the history sheet was showing. Returns false if there was none.
    private fun refreshRemoteUpdateHeldDuringHistory(): Boolean {
        if (!mHasRemoteUpdateDuringHistory) {
            return false
        }

        mHasRemoteUpdateDuringHistory = false
        // The pane moved to the placeholder: there is no note left to show.
        val note = mNote ?: return true

        // Simperium stored the update before reporting it, and the note may have been saved again since, e.g. by
        // another editor. Show the newest save and save nothing, so the held copy cannot overwrite newer content.
        try {
            mNote = mNotesBucket.getNewest(note.simperiumKey)
        } catch (exception: BucketObjectMissingException) {
            exception.printStackTrace()
        }

        refreshContent(isNoteUpdate = true, saveUpdate = false)
        return true
    }

    // Leaves the history preview: the editor shows the note again, with any update that synced meanwhile.
    private fun showNoteAfterHistory() {
        if (!isAdded) {
            // A sheet outlived its editor: there is no editor to update and nothing of its stale copy to save.
            mHasRemoteUpdateDuringHistory = false
            return
        }

        if (!refreshRemoteUpdateHeldDuringHistory()) {
            val note = mNote ?: return
            val contentEditText = mContentEditText!!
            contentEditText.setText(note.content)
            // An editor rebuilt under the sheet has only recorded the revision as its text. Left like that, the
            // note would pass for a local edit, and the next save could write it over newer stored text.
            recordSyncedContent(contentEditText.plainTextContent, note.content)
            mHasTypedSinceShown = false
        }
    }

    // An editor that was rebuilt has no note yet. Its sheets were rebuilt too, and stay for the note they are about.
    private fun isLeavingNoteOfSheets(nextNoteKey: String?): Boolean =
        listOfNotNull(mNote?.simperiumKey, mShareSheetNoteKey, historyViewModel?.noteKey).any { it != nextNoteKey }

    /**
     * Closes the history and share sheets before the pane shows another note or none. Each sheet was opened for
     * the note the pane showed then, and must not restore a revision into, publish or share a different one.
     * Returns true if this ended a History preview, after which the note being left must not be saved.
     */
    private fun closeSheetsBeforeNoteChange(): Boolean {
        val endsHistoryPreview = isHistoryPreviewActive()
        // A remote update held while History showed belongs to the note the pane leaves; applying it now would
        // make that note current again, e.g. over the placeholder.
        mHasRemoteUpdateDuringHistory = false
        closeHistory()
        mShareSheetNoteKey = null
        findShareBottomSheet()?.takeIf { it.isAdded }?.dismissAllowingStateLoss()
        // As onPause does: a publish still waiting for its confirmation must not flip the next note's flag.
        mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)
        // Nor may its snackbars report on, undo or retry for the next note.
        mPublishingSnackbar?.dismiss()
        mPublishingSnackbar = null
        mPublishResultSnackbar?.dismiss()
        mPublishResultSnackbar = null
        mPublishNoteKey = null
        mHideActionOnSuccess = false
        return endsHistoryPreview
    }

    // True while the user is typing in this editor: its content or tag field has the focus.
    fun isEditing(): Boolean {
        if (mNote == null || isPlaceholderVisible()) {
            return false
        }

        return mContentEditText?.hasFocus() == true || mTagInput?.hasFocus() == true
    }

    /**
     * The open note was trashed or deleted elsewhere, e.g. by a sync, while the user is typing in it. Opening
     * another note under the cursor would send the next keystrokes there, so the host shows the placeholder
     * after this instead. The typing stays with the note it was meant for: a trashed note keeps the editor's
     * text in the trash, and when the note is gone for good, what the user typed is saved as a new note.
     */
    fun leaveRemovedNote() {
        val note = mNote ?: return
        mAutoSaveHandler?.removeCallbacks(mAutoSaveRunnable)
        val endedHistoryPreview = closeSheetsBeforeNoteChange()

        val isStillStored = try {
            mNotesBucket.get(note.simperiumKey)
            true
        } catch (exception: BucketObjectMissingException) {
            false
        }

        val content = mContentEditText?.plainTextContent ?: ""
        val message = if (isStillStored) {
            // As in setNote: after a History preview there is nothing of the editor's own left to save.
            if (!endedHistoryPreview) {
                saveNote()
            }
            R.string.note_trashed_elsewhere_while_editing
        } else if (mHasTypedSinceShown && !mIsLoadingNote && content.isNotBlank()) {
            saveAsNewNote(note, content)
            R.string.note_deleted_elsewhere_edits_saved_as_new_note
        } else {
            R.string.note_deleted_elsewhere_while_editing
        }

        mHasTypedSinceShown = false
        if (!isStillStored) {
            // The tag field adds its text to the open note when it loses focus, which would store the note again.
            mTagInput?.setText("")
        }
        mContentEditText?.clearFocus()
        mTagInput?.clearFocus()
        DisplayUtils.hideKeyboard(mContentEditText)
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    private fun saveAsNewNote(deletedNote: Note, content: String) {
        val newNote = mNotesBucket.newObject()
        newNote.content = content
        newNote.creationDate = Calendar.getInstance()
        newNote.modificationDate = newNote.creationDate
        // A collaborator is an email tag. Keeping it would share the note again after someone deleted it for good.
        newNote.tags = deletedNote.tags.filterNot { StrUtils.isEmail(it) }
        newNote.isMarkdownEnabled = deletedNote.isMarkdownEnabled
        newNote.save()
    }

    /**
     * Closes the history sheet as Cancel does, for a host about to remove this editor. A sheet left open would
     * outlive the editor and come back over the host's next screen.
     */
    fun closeHistory() {
        val historyBottomSheet = findHistoryBottomSheet()

        if (historyBottomSheet == null || !historyBottomSheet.isAdded) {
            return
        }

        showNoteAfterHistory()
        mIsHistoryPreviewActive = false
        historyBottomSheet.dismissAllowingStateLoss()
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        stopReloadingHistory()
    }

    // This editor goes and the activity stays. Nothing would answer a sheet left open over the next screen.
    private fun dismissSheetsWithoutEditor() {
        listOf(HistoryBottomSheetDialog.TAG, ShareBottomSheetDialog.TAG).forEach { tag ->
            (parentFragmentManager.findFragmentByTag(tag) as? BottomSheetDialogBase)?.dismissAllowingStateLoss()
        }
    }

    private fun refreshContent(isNoteUpdate: Boolean, saveUpdate: Boolean = true) {
        if (mNote != null) {
            val contentEditText = mContentEditText!!
            // Restore the cursor position if possible.
            val cursorPosition = newCursorLocation(
                mNote!!.content,
                getNoteContentString(),
                contentEditText.selectionEnd
            )
            val displayContent = if (!isNoteUpdate && mIsHistoryPreviewActive && isHistoryOfOpenNote()) {
                historyViewModel?.currentPreviewContent() ?: mNote!!.content
            } else {
                mNote!!.content
            }
            contentEditText.setText(displayContent)
            // Set the scroll position after the note's content has been rendered
            mRootView!!.post { setScroll() }

            // DODROID-884: restore the cursor position persisted across activity recreation,
            // since the EditText no longer saves its own instance state.
            if (mRestoreCursorPosition >= 0) {
                if (mRestoreContentFocus) {
                    contentEditText.requestFocus()
                }
                contentEditText.setSelection(minOf(mRestoreCursorPosition, contentEditText.length()))
                mRestoreCursorPosition = -1
            }

            if (isNoteUpdate) {
                // Update markdown and preview flags from updated note.
                mIsMarkdownEnabled = mNote!!.isMarkdownEnabled
                mIsPreviewEnabled = mNote!!.isPreviewEnabled

                // Show/Hide action/tabs based on markdown flag.
                showMarkdownActionOrTabs()

                // Save note so any local changes get synced.
                if (saveUpdate) {
                    mNote!!.save()
                }

                // Update current note object on large screen devices in landscape orientation. A NoteEditorActivity
                // opened in a large landscape window (from a widget or an internote link) has no current note to set.
                if (DisplayUtils.isLargeScreenLandscape(requireContext())) {
                    (activity as? NotesActivity)?.setCurrentNote(mNote)
                }

                // Update overflow popup menu.
                requireActivity().invalidateOptionsMenu()

                if (contentEditText.hasFocus() &&
                    cursorPosition != contentEditText.selectionEnd &&
                    cursorPosition < contentEditText.text.length
                ) {
                    contentEditText.setSelection(cursorPosition)
                }
            }

            afterTextChanged(contentEditText.text)
            contentEditText.processChecklistsOutsideUndoHistory()
            recordSyncedContent(contentEditText.plainTextContent, mNote!!.content)
            viewModel!!.update(mNote!!)
            mHasTypedSinceShown = false
        }
    }

    private fun recordSyncedContent(editorContent: String?, storedContent: String?) {
        mSyncedEditorContent = editorContent
        mSyncedStoredContent = storedContent
    }

    private fun updateTagList(tags: List<String>) {
        setChips(tags)
        mTagInput!!.setText("")
    }

    private fun newCursorLocation(newText: String, oldText: String, cursorLocation: Int): Int {
        // Ported from the iOS app :)
        // Cases:
        // 0. All text after cursor (and possibly more) was removed ==> put cursor at end
        // 1. Text was added after the cursor ==> no change
        // 2. Text was added before the cursor ==> location advances
        // 3. Text was removed after the cursor ==> no change
        // 4. Text was removed before the cursor ==> location retreats
        // 5. Text was added/removed on both sides of the cursor ==> not handled

        val location = maxOf(cursorLocation, 0)

        var newCursorLocation = location

        val deltaLength = newText.length - oldText.length

        // Case 0
        if (newText.length < location) {
            return newText.length
        }

        var beforeCursorMatches = false
        var afterCursorMatches = false

        try {
            beforeCursorMatches = oldText.substring(0, location) == newText.substring(0, location)
            afterCursorMatches = oldText.substring(location) == newText.substring(location + deltaLength)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Cases 2 and 4
        if (!beforeCursorMatches && afterCursorMatches) {
            newCursorLocation += deltaLength
        }

        // Cases 1, 3 and 5 have no change
        return newCursorLocation
    }

    override fun onTagAdded(tag: String?) {
        // When a tag is added, it triggers an event that sends an empty tag. For those cases or if the note is null,
        // we avoid updating the UI and the note
        val note = mNote
        if (note == null || !isAdded || TextUtils.isEmpty(tag)) {
            return
        }

        readTagsChangedElsewhere(note)
        viewModel!!.addTag(tag!!, note)
    }

    override fun beforeTextChanged(charSequence: CharSequence, i: Int, i2: Int, i3: Int) {
        // Unused
    }

    override fun afterTextChanged(editable: Editable) {
        mChecklistTyping?.afterTextChanged(editable)
        setTitleSpan(editable)
    }

    override fun onTextChanged(charSequence: CharSequence, start: Int, before: Int, count: Int) {
        mHasTypedSinceShown = true

        // When text changes, start timer that will fire after AUTOSAVE_DELAY_MILLIS passes
        mAutoSaveHandler?.let { handler ->
            handler.removeCallbacks(mAutoSaveRunnable)
            handler.postDelayed(mAutoSaveRunnable, AUTOSAVE_DELAY_MILLIS)
        }

        clearSearchMatches()

        mChecklistTyping?.onTextChanged(this, start, count)
    }

    private fun clearSearchMatches() {
        if (mMatchOffsets != null) {
            setMatchOffsets(null)
            mHighlighter!!.removeMatches()

            arguments?.remove(ARG_MATCH_OFFSETS)

            activity?.let { currentActivity ->
                currentActivity.intent.removeExtra(ARG_MATCH_OFFSETS)
            }
        }

        (activity as? NoteEditorActivity)?.onSearchMatchesCleared()
    }

    /**
     * Set the note title to be a larger size and bold style.
     *
     * Remove all existing spans before applying spans or performance issues will occur.  Since both
     * [RelativeSizeSpan] and [StyleSpan] inherit from [MetricAffectingSpan], all
     * spans are removed when [MetricAffectingSpan] is removed.
     */
    private fun setTitleSpan(editable: Editable?) {
        if (editable == null || editable.length == 0) {
            return
        }

        for (span in editable.getSpans(0, editable.length, MetricAffectingSpan::class.java)) {
            if (span is RelativeSizeSpan || span is StyleSpan) {
                editable.removeSpan(span)
            }
        }

        val newLinePosition = TextUtils.indexOf(editable, '\n')

        if (newLinePosition == 0) {
            return
        }

        val titleEndPosition = if (newLinePosition > 0) newLinePosition else editable.length
        editable.setSpan(RelativeSizeSpan(1.3f), 0, titleEndPosition, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        editable.setSpan(StyleSpan(Typeface.BOLD), 0, titleEndPosition, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
    }

    private fun saveAndSyncNote() {
        val note = mNote ?: return

        AppLog.add(
            Type.ACTION,
            "Edited note (ID: " + note.simperiumKey +
                " / Title: " + note.title +
                " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                " / Words: " + NoteUtils.getWordCount(note.content) + ")"
        )
        mNoteEditorStreams!!.saveNote({ saveNote() }) {
            val hostActivity = activity
            if (hostActivity != null && !hostActivity.isFinishing) {
                // Update links
                linkifyEditorContent()
                updateMarkdownView()
            }
        }
    }

    /**
     * Saves the editor's text now, for a host that is about to check for unsynced notes. Returns a count of the
     * editor's saves, which differs between two calls when the editor saved anything in between.
     */
    fun saveNoteNow(): Int = synchronized(mSaveLock) {
        saveNote()
        mSaveCount
    }

    fun isPlaceholderVisible(): Boolean {
        val placeholderView = mPlaceholderView
        return if (placeholderView != null) {
            placeholderView.visibility == View.VISIBLE
        } else {
            false
        }
    }

    fun setPlaceholderVisible(isVisible: Boolean) {
        if (isVisible) {
            closeSheetsBeforeNoteChange()
            mNote = null
            mContentEditText!!.setText("")
        }

        mPlaceholderView?.visibility = if (isVisible) View.VISIBLE else View.GONE
    }

    override fun onFocusChange(v: View, hasFocus: Boolean) {
        if (!hasFocus) {
            // When the tag field looses focus, if it is not empty, the tag is added. The trim matches
            // java.lang.String.trim(), which strips every character up to U+0020.
            val tag = mTagInput!!.text.toString().trim { it <= ' ' }
            val note = mNote
            if (tag.isNotEmpty() && note != null) {
                readTagsChangedElsewhere(note)
                viewModel!!.addTag(tag, note)
            }
        }

        hideToolbarForLandscapeEditing()
    }

    /**
     * Keeps the landscape editing chrome and the keyboard re-show on resume in step with the keyboard.
     *
     * The toolbar and the markdown tabs are hidden to make room for the keyboard, so keyboard
     * visibility is what they should follow. Focus alone is not enough: a predictive back gesture
     * hides the keyboard at the system level without sending a key event to the view hierarchy, so
     * SimplenoteEditText.onKeyPreIme() never runs, the content field keeps focus, and the chrome
     * would stay hidden with no way to bring it back. For the same reason onResume() asks
     * mKeyboardState rather than the focus whether to show the keyboard again.
     */
    private fun trackKeyboardVisibility() {
        mIsKeyboardVisible = false

        registerKeyboardStateFocusListener()

        ViewCompat.setWindowInsetsAnimationCallback(
            mRootView!!,
            object : WindowInsetsAnimationCompat.Callback(
                WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE
            ) {
                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: List<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    super.onEnd(animation)
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
                        if (isResumed && mContentEditText != null && mContentEditText!!.hasWindowFocus()) {
                            mKeyboardState.commitPendingDismissal()
                        }
                    }
                }
            }
        )

        ViewCompat.setOnApplyWindowInsetsListener(mRootView!!) { _, windowInsets ->
            val isKeyboardVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())

            if (isKeyboardVisible != mIsKeyboardVisible) {
                mIsKeyboardVisible = isKeyboardVisible
                mKeyboardState.onKeyboardVisibilityChanged(
                    isKeyboardVisible,
                    isResumed,
                    mContentEditText!!.hasWindowFocus()
                )
                if (!isKeyboardVisible && isResumed && mContentEditText!!.hasWindowFocus()) {
                    mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
                    mKeyboardCommitHandler.postDelayed(mKeyboardCommitRunnable, 300)
                } else {
                    mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
                }
                hideToolbarForLandscapeEditing()
            }

            windowInsets
        }
    }

    @VisibleForTesting
    fun isKeyboardDismissed(): Boolean {
        return mKeyboardState.isDismissed
    }

    internal fun hideToolbarForLandscapeEditing() {
        if (activity == null || activity !is NoteEditorActivity || mNote == null) {
            return
        }

        val editorActivity = requireActivity() as NoteEditorActivity
        val displayMode = resources.configuration.orientation

        if (mContentEditText!!.hasFocus() &&
            mIsKeyboardVisible &&
            displayMode == Configuration.ORIENTATION_LANDSCAPE &&
            !editorActivity.isPreviewTabSelected()
        ) {
            if (mNote!!.isMarkdownEnabled) {
                editorActivity.hideTabs()
            }

            editorActivity.supportActionBar?.hide()
        } else {
            if (mNote!!.isMarkdownEnabled) {
                editorActivity.showTabs()
            }

            editorActivity.supportActionBar?.show()
        }
    }

    private fun getNote(): Note? {
        return mNote
    }

    fun setNote(noteID: String?) {
        setNote(noteID, null)
    }

    private fun getNoteContentString(): String {
        return mContentEditText?.text?.toString() ?: ""
    }

    /**
     * Share bottom sheet callbacks
     */

    private fun registerSheetResultListeners() {
        parentFragmentManager.setFragmentResultListener(ShareBottomSheetDialog.REQUEST_KEY, this) { _, bundle ->
            when (bundle.getString(ShareBottomSheetDialog.RESULT_ACTION)) {
                ShareBottomSheetDialog.ACTION_PUBLISH -> onSharePublishClicked()
                ShareBottomSheetDialog.ACTION_UNPUBLISH -> onShareUnpublishClicked()
                ShareBottomSheetDialog.ACTION_WORDPRESS_POST -> onWordPressPostClicked()
                ShareBottomSheetDialog.ACTION_COLLABORATE -> onShareCollaborateClicked()
                ShareBottomSheetDialog.ACTION_DISMISSED -> onShareDismissed()
                ShareBottomSheetDialog.ACTION_OTHER -> onShareOtherClicked()
            }
        }
        parentFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_ACTION,
            this,
        ) { _, bundle ->
            when (bundle.getString(HistoryBottomSheetDialog.RESULT_ACTION)) {
                HistoryBottomSheetDialog.ACTION_SHOWN -> onHistoryShown()
                HistoryBottomSheetDialog.ACTION_CANCEL -> onHistoryCancelClicked()
                HistoryBottomSheetDialog.ACTION_RESTORE -> onHistoryRestoreClicked()
                HistoryBottomSheetDialog.ACTION_DISMISSED -> onHistoryDismissed()
            }
        }
        parentFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_UPDATE_NOTE,
            this,
        ) { _, bundle ->
            // A preview that arrives late, e.g. sent to a pane that was removed, must not replace a note's text.
            if (isHistoryPreviewActive() && isHistoryOfOpenNote()) {
                bundle.getString(HistoryBottomSheetDialog.RESULT_CONTENT)?.let(::onHistoryUpdateNote)
            }
        }
    }

    // Two loads can overlap: History opens after the first, and the second brings another note under the sheet.
    private fun isHistoryOfOpenNote(): Boolean = historyViewModel?.noteKey == mNote?.simperiumKey

    // A share sheet left over from a note the pane no longer shows must not act on the one it shows now.
    private fun isShareSheetForOpenNote(): Boolean {
        val key = mShareSheetNoteKey
        return key != null && key == mNote?.simperiumKey
    }

    fun onSharePublishClicked() {
        if (isShareSheetForOpenNote()) {
            publishNote()
        }
        dismissBottomSheet(findShareBottomSheet())
    }

    fun onShareUnpublishClicked() {
        if (isShareSheetForOpenNote()) {
            unpublishNote()
        }
        dismissBottomSheet(findShareBottomSheet())
    }

    @Suppress("DEPRECATION")
    fun onWordPressPostClicked() {
        dismissBottomSheet(findShareBottomSheet())

        if (!isShareSheetForOpenNote()) {
            return
        }

        val manager = fragmentManager ?: return

        val ft = manager.beginTransaction()
        val prev = manager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG)
        if (prev != null) {
            ft.remove(prev)
        }
        ft.addToBackStack(null)

        // Create and show the dialog.
        val wpDialogFragment = WordPressDialogFragment()
        wpDialogFragment.setNote(mNote)
        wpDialogFragment.show(ft, WordPressDialogFragment.DIALOG_TAG)
    }

    fun onShareCollaborateClicked() {
        dismissBottomSheet(findShareBottomSheet())

        if (isShareSheetForOpenNote()) {
            navigateToCollaborators()
        }
    }

    fun onShareDismissed() {
        dismissBottomSheet(findShareBottomSheet())
    }

    fun onShareOtherClicked() {
        if (mNote != null && isShareSheetForOpenNote()) {
            showShare(mNote!!.content)
        }
    }

    /**
     * History bottom sheet listeners
     */

    fun onHistoryShown() {
        mIsHistoryPreviewActive = true
    }

    fun onHistoryCancelClicked() {
        // Clear the preview only once the editor shows the note again: until then a sync must not take the revision.
        // A sheet the editor already closed, e.g. before it moved to another note, has no preview to leave.
        if (mIsHistoryPreviewActive) {
            showNoteAfterHistory()
        }
        mIsHistoryPreviewActive = false
        dismissBottomSheet(findHistoryBottomSheet())
    }

    fun onHistoryRestoreClicked() {
        if (mIsHistoryPreviewActive && !isHistoryOfOpenNote()) {
            // Close the sheet as Cancel does, so that the revision is not saved into another note.
            onHistoryCancelClicked()
            return
        }

        // The revision belongs to the note the sheet opened for. Once the editor closed the preview, e.g. to show
        // another note, it holds that other note, and saving it would write the revision there.
        val isRevisionShown = mIsHistoryPreviewActive
        mIsHistoryPreviewActive = false
        dismissBottomSheet(findHistoryBottomSheet())
        // The restored revision is the user's choice even when it matches the text the editor last saved.
        mSyncedEditorContent = null

        if (!isRevisionShown) {
            mHasRemoteUpdateDuringHistory = false
            return
        }

        if (!isAdded) {
            // The editor that held the restored revision is gone; saving its stale copy could lose newer content.
            mHasRemoteUpdateDuringHistory = false
            return
        }

        if (mHasRemoteUpdateDuringHistory) {
            // Keep the restored revision in the editor, but take the markdown flag that synced meanwhile.
            mHasRemoteUpdateDuringHistory = false
            mIsMarkdownEnabled = mNote!!.isMarkdownEnabled
            showMarkdownActionOrTabs()
            requireActivity().invalidateOptionsMenu()
        }

        saveAndSyncNote()
    }

    fun onHistoryDismissed() {
        // The dialog reports its dismissal later. When the editor closed the preview itself, it already shows the
        // note again, and may have moved to another note or the placeholder since.
        if (mIsHistoryPreviewActive && historyViewModel?.didTapButton != true) {
            showNoteAfterHistory()
        }

        mIsHistoryPreviewActive = false

        dismissBottomSheet(findHistoryBottomSheet())

        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        stopReloadingHistory()
    }

    fun onHistoryUpdateNote(content: String) {
        mContentEditText!!.setText(content)
    }

    private fun dismissBottomSheet(bottomSheet: BottomSheetDialogBase?) {
        bottomSheet?.dismiss()
    }

    private fun findInfoBottomSheet(): InfoBottomSheetDialog? =
        if (isAdded) {
            runCatching { parentFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG) as? InfoBottomSheetDialog }
                .getOrNull()
        } else {
            null
        }

    private fun findShareBottomSheet(): ShareBottomSheetDialog? =
        if (isAdded) {
            runCatching {
                parentFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG) as? ShareBottomSheetDialog
            }.getOrNull()
        } else {
            null
        }

    private fun findHistoryBottomSheet(): HistoryBottomSheetDialog? =
        if (isAdded) {
            runCatching {
                parentFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG) as? HistoryBottomSheetDialog
            }.getOrNull()
        } else {
            null
        }

    private fun saveNote() = synchronized(mSaveLock) {
        try {
            if (mNote == null || !::mNotesBucket.isInitialized || mContentEditText == null || mIsLoadingNote ||
                isHistoryPreviewActive()
            ) {
                return
            }

            val note: Note = mNotesBucket.getNewest(mNote!!.simperiumKey)
            mNote = note
            mIsPreviewEnabled = note.isPreviewEnabled

            val editorContent = mContentEditText!!.plainTextContent
            val hasLocalEdits = editorContent != mSyncedEditorContent
            val changedElsewhere = note.content != mSyncedStoredContent

            if (changedElsewhere && hasLocalEdits && editorContent != note.content &&
                !mNoteEditorStreams!!.isCollectingChanges
            ) {
                keepEditsChangedElsewhere(note, editorContent)
                return
            }

            // With no local edits, text that differs from a note changed elsewhere is out of date: keep the stored
            // content, which the editor shows when it next refreshes.
            val isEditorOutOfDate = changedElsewhere && !hasLocalEdits
            val content = if (isEditorOutOfDate) note.content else editorContent

            if (note.hasChanges(content, note.isPinned, mIsMarkdownEnabled, mIsPreviewEnabled)) {
                if (!TextUtils.equals(note.content, content)) {
                    clearSearchMatches()
                }
                note.content = content
                note.modificationDate = Calendar.getInstance()
                note.isMarkdownEnabled = mIsMarkdownEnabled
                note.isPreviewEnabled = mIsPreviewEnabled
                note.save()
                mSaveCount++

                AnalyticsTracker.track(
                    EDITOR_NOTE_EDITED,
                    CATEGORY_NOTE,
                    "editor_save"
                )

                AppLog.add(
                    Type.SYNC,
                    "Saved note locally in NoteEditorFragment (ID: " + note.simperiumKey +
                        " / Title: " + note.title +
                        " / Characters: " + NoteUtils.getCharactersCount(content) +
                        " / Words: " + NoteUtils.getWordCount(content) + ")"
                )
            }

            if (!isEditorOutOfDate) {
                recordSyncedContent(content, content)
            }
        } catch (exception: BucketObjectMissingException) {
            exception.printStackTrace()
        }
    }

    /**
     * Both the editor and the stored note changed while the editor heard of no changes, e.g. typing in a paused
     * multi-window editor after another device edited the note. Neither side may overwrite the other: the stored
     * note stays, the editor's text becomes a new note with the same tags, and the editor shows the stored note.
     * Runs on the main thread or the save's background thread.
     */
    private fun keepEditsChangedElsewhere(storedNote: Note, editorContent: String) {
        val copy = mNotesBucket.newObject()
        copy.content = editorContent
        copy.creationDate = Calendar.getInstance()
        copy.modificationDate = copy.creationDate
        copy.tags = storedNote.tags
        copy.isMarkdownEnabled = mIsMarkdownEnabled
        copy.save()
        mSaveCount++
        recordSyncedContent(editorContent, mSyncedStoredContent)

        Handler(Looper.getMainLooper()).post {
            if (!isAdded || mNote?.simperiumKey != storedNote.simperiumKey) {
                return@post
            }

            mNote = storedNote
            refreshContent(isNoteUpdate = true, saveUpdate = false)
            Toast.makeText(requireContext(), R.string.note_edits_saved_as_new_note, Toast.LENGTH_LONG).show()
        }
    }

    // Checks if cursor is at a URL when the selection changes
    // If it is a URL, show the contextual action bar
    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        mChecklistTyping?.cursorPosition = selEnd

        if (selStart == selEnd) {
            val noteContent = mContentEditText!!.text ?: return

            val urlSpans = noteContent.getSpans(selStart, selStart, URLSpan::class.java)

            if (urlSpans.isNotEmpty()) {
                val urlSpan = urlSpans[0]
                mLinkUrl = urlSpan.url
                mLinkText = noteContent.subSequence(
                    noteContent.getSpanStart(urlSpan),
                    noteContent.getSpanEnd(urlSpan)
                ).toString()

                if (mActionMode != null) {
                    mActionMode!!.subtitle = mLinkText
                    updateMenuItems()
                    return
                }

                // Show the Contextual Action Bar
                val hostActivity = activity
                if (hostActivity != null) {
                    mActionMode = (hostActivity as AppCompatActivity).startSupportActionMode(mActionModeCallback)

                    if (mActionMode != null) {
                        mActionMode!!.subtitle = mLinkText
                    }

                    updateMenuItems()
                }
            } else if (mActionMode != null) {
                mActionMode!!.finish()
                mActionMode = null
            }
        } else if (mActionMode != null) {
            mActionMode!!.finish()
            mActionMode = null
        }
    }

    private fun updateMenuItems() {
        mCopyMenuItem!!.icon = mCopyIcon
        mShareMenuItem!!.icon = mShareIcon

        val viewLinkMenuItem = mViewLinkMenuItem
        val linkUrl = mLinkUrl

        if (viewLinkMenuItem != null && linkUrl != null) {
            if (linkUrl.startsWith("tel:")) {
                viewLinkMenuItem.icon = mCallIcon
                viewLinkMenuItem.title = getString(R.string.call)
            } else if (linkUrl.startsWith("mailto:")) {
                viewLinkMenuItem.icon = mEmailIcon
                viewLinkMenuItem.title = getString(R.string.email)
            } else if (linkUrl.startsWith("geo:")) {
                viewLinkMenuItem.icon = mMapIcon
                viewLinkMenuItem.title = getString(R.string.view_map)
            } else if (linkUrl.startsWith(SIMPLENOTE_LINK_PREFIX)) {
                viewLinkMenuItem.icon = mLinkIcon
                viewLinkMenuItem.title = getString(R.string.open_note)
            } else {
                viewLinkMenuItem.icon = mBrowserIcon
                viewLinkMenuItem.title = getString(R.string.view_in_browser)
            }
        }
    }

    private fun setPublishedNote(isPublished: Boolean) {
        if (mNote != null) {
            // reset publish status in 20 seconds if we don't hear back from Simperium. Armed
            // before the write launches so the onPause disarm and the remote-confirm cancel
            // always run after the arm, as they did around the legacy synchronous save.
            mPublishTimeoutHandler?.postDelayed(mPublishTimeoutRunnable, PUBLISH_TIMEOUT)
            mPublishNoteKey = mNote!!.simperiumKey

            mNoteEditorStreams!!.setPublished(mNote!!.simperiumKey, isPublished) { refreshed ->
                // The pane may show another note by the time the publish is stored.
                if (refreshed != null && refreshed.simperiumKey == mNote?.simperiumKey) {
                    mNote = refreshed
                }
            }

            AnalyticsTracker.track(
                if (isPublished) EDITOR_NOTE_PUBLISHED else EDITOR_NOTE_UNPUBLISHED,
                CATEGORY_NOTE,
                "publish_note_button"
            )
        }
    }

    private fun updatePublishedState(isSuccess: Boolean) {
        val publishingSnackbar = mPublishingSnackbar ?: return

        publishingSnackbar.dismiss()
        mPublishingSnackbar = null
        val publishNoteKey = mPublishNoteKey
        mPublishNoteKey = null
        val note = mNote
        if (note == null || note.simperiumKey != publishNoteKey) {
            // The result is for a note the editor no longer shows.
            mHideActionOnSuccess = false
            return
        }

        val resultSnackbar = if (isSuccess && isAdded) {
            if (note.isPublished) {
                if (mHideActionOnSuccess) {
                    Snackbar.make(mRootView!!, R.string.publish_successful, Snackbar.LENGTH_LONG)
                } else {
                    Snackbar.make(mRootView!!, R.string.publish_successful, Snackbar.LENGTH_LONG)
                        .setAction(R.string.undo) { actOnPublishedNote(publishNoteKey) { unpublishNote() } }
                }
            } else {
                if (mHideActionOnSuccess) {
                    Snackbar.make(mRootView!!, R.string.unpublish_successful, Snackbar.LENGTH_LONG)
                } else {
                    Snackbar.make(mRootView!!, R.string.unpublish_successful, Snackbar.LENGTH_LONG)
                        .setAction(R.string.undo) { actOnPublishedNote(publishNoteKey) { publishNote() } }
                }
            }
        } else {
            if (note.isPublished) {
                Snackbar.make(mRootView!!, R.string.unpublish_error, Snackbar.LENGTH_LONG)
                    .setAction(R.string.retry) { actOnPublishedNote(publishNoteKey) { unpublishNote() } }
            } else {
                Snackbar.make(mRootView!!, R.string.publish_error, Snackbar.LENGTH_LONG)
                    .setAction(R.string.retry) { actOnPublishedNote(publishNoteKey) { publishNote() } }
            }
        }
        mPublishResultSnackbar = resultSnackbar
        resultSnackbar.show()

        mHideActionOnSuccess = false
        requireActivity().invalidateOptionsMenu()
    }

    // An Undo or Retry acts only while the editor still shows the note whose publish result it came with.
    private fun actOnPublishedNote(noteKey: String?, action: () -> Unit) {
        if (!isAdded || mNote?.simperiumKey != noteKey) {
            return
        }

        mHideActionOnSuccess = true
        action()
    }

    private fun publishNote() {
        // A menu opened before the pane lost its note can still offer Publish.
        if (mNote == null) {
            return
        }

        if (!NetworkUtils.isNetworkAvailable(requireContext())) {
            Toast.makeText(requireContext(), R.string.error_network_required, Toast.LENGTH_LONG).show()
            return
        }

        if (isAdded) {
            val publishingSnackbar = Snackbar.make(mRootView!!, R.string.publishing, Snackbar.LENGTH_INDEFINITE)
            mPublishingSnackbar = publishingSnackbar
            publishingSnackbar.show()
        }

        setPublishedNote(true)
    }

    private fun unpublishNote() {
        if (mNote == null) {
            return
        }

        if (!NetworkUtils.isNetworkAvailable(requireContext())) {
            Toast.makeText(requireContext(), R.string.error_network_required, Toast.LENGTH_LONG).show()
            return
        }

        if (isAdded) {
            val publishingSnackbar = Snackbar.make(mRootView!!, R.string.unpublishing, Snackbar.LENGTH_INDEFINITE)
            mPublishingSnackbar = publishingSnackbar
            publishingSnackbar.show()
        }

        setPublishedNote(false)
    }

    private fun showShare(text: String?) {
        startActivity(
            ShareCompat.IntentBuilder(requireActivity())
                .setText(text)
                .setType("text/plain")
                .createChooserIntent()
        )
    }

    private fun showShareSheet() {
        if (isAdded && !parentFragmentManager.isStateSaved && findShareBottomSheet() == null) {
            mShareSheetNoteKey = mNote?.simperiumKey
            ShareBottomSheetDialog().show(parentFragmentManager, mNote)
        }
    }

    private fun showInfoSheet() {
        val note = mNote ?: return
        if (isAdded && !parentFragmentManager.isStateSaved && findInfoBottomSheet() == null) {
            InfoBottomSheetDialog().show(parentFragmentManager, note)
        }
    }

    private fun showHistorySheet() {
        if (isAdded && !parentFragmentManager.isStateSaved && findHistoryBottomSheet() == null) {
            // This replaces mNote with a copy that has the text typed since the last save. The sheet's newest
            // version has to be that copy.
            saveNote()
            val note = mNote ?: return
            stopReloadingHistory()

            val historyBottomSheet = HistoryBottomSheetDialog()
            historyBottomSheet.show(parentFragmentManager, note)

            // Request revisions for the current note
            val revisionsRequestGeneration = historyViewModel!!.beginRevisionsRequest()
            mNoteEditorStreams!!.getRevisions(note.simperiumKey, MAX_REVISIONS) { result ->
                historyViewModel?.onRevisionsResult(revisionsRequestGeneration, result)
            }
        }
    }

    /**
     * The system rebuilt the history sheet, but the versions it showed are gone: the process was killed in the
     * background, or a configuration change interrupted their request. Loads them again for the sheet to return to
     * the version it showed. If that fails until the timeout, the sheet closes and the editor shows the stored note.
     */
    private fun reloadHistoryOfRebuiltSheet() {
        val note = mNote

        if (!mIsReloadingHistory || note == null || mIsLoadingNote || !isResumed) {
            return
        }

        if (historyViewModel!!.noteKey != note.simperiumKey) {
            stopReloadingHistory()
            return
        }

        historyViewModel!!.resumeSession(note)
        mHistoryTimeoutHandler!!.removeCallbacks(mHistoryTimeoutRunnable)
        mHistoryTimeoutHandler!!.postDelayed(mHistoryTimeoutRunnable, HISTORY_TIMEOUT)
        requestRevisionsOfRebuiltSheet()
    }

    // Simperium refuses the request until it has connected, which takes a moment in a new process, so ask again.
    private fun requestRevisionsOfRebuiltSheet() {
        val note = mNote ?: return
        mHistoryTimeoutHandler!!.removeCallbacks(mHistoryReloadRunnable)

        if (!mIsReloadingHistory || !isHistoryPreviewActive()) {
            return
        }

        val revisionsRequestGeneration = historyViewModel!!.beginRevisionsRequest()
        mNoteEditorStreams!!.getRevisions(note.simperiumKey, MAX_REVISIONS) { result ->
            if (!mIsReloadingHistory || !historyViewModel!!.isCurrentRequest(revisionsRequestGeneration)) {
                return@getRevisions
            }

            if (result is RevisionsResult.Success && result.revisions.isNotEmpty()) {
                stopReloadingHistory()
                historyViewModel!!.onRevisionsResult(revisionsRequestGeneration, result)
                historyViewModel!!.currentPreviewContent()?.let(::onHistoryUpdateNote)
            } else if (!mIsPaused) {
                mHistoryTimeoutHandler!!.postDelayed(mHistoryReloadRunnable, HISTORY_RELOAD_DELAY)
            }
        }
    }

    private fun stopReloadingHistory() {
        mIsReloadingHistory = false
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryReloadRunnable)
    }

    /* Note change stream, collected on Main by NoteEditorStreams */
    override fun currentNoteKey(): String? {
        return mNote?.simperiumKey
    }

    // the open note changed on the network, apply the refreshed copy
    override fun onNoteModifiedRemotely(refreshed: Note) {
        mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)

        updateNote(refreshed)
        updatePublishedState(true)
    }

    override fun onNoteSaved(note: Note) {
        if (mIsPaused) {
            mNoteEditorStreams!!.stopChangeCollection()
            mNotesBucket.removeOnBeforeUpdateObjectListener(this)
            AppLog.add(Type.SYNC, "Removed note bucket listener (NoteEditorFragment)")
        }

        AppLog.add(
            Type.SYNC,
            "Saved note callback in NoteEditorFragment (ID: " + note.simperiumKey +
                " / Title: " + note.title +
                " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                " / Words: " + NoteUtils.getWordCount(note.content) + ")"
        )
    }

    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        // Don't apply updates if we haven't loaded the note yet
        if (mIsLoadingNote) {
            return
        }

        val openNote = getNote() ?: return
        // The !! keeps the NullPointerException the Java String.equals() call threw on a missing key.
        if (openNote.simperiumKey!! != note!!.simperiumKey) {
            return
        }

        // While the history sheet is showing, the editor holds a revision, not the note. Local edits were
        // saved before the sheet opened, so the incoming note keeps its content.
        if (isHistoryPreviewActive()) {
            return
        }

        note.content = mContentEditText!!.plainTextContent
    }

    private fun loadNote(noteID: String?) {
        if (isLeavingNoteOfSheets(noteID)) {
            closeSheetsBeforeNoteChange()
        }

        mContentEditText!!.removeTextChangedListener(this)
        mIsLoadingNote = true
        if (!mIsHistoryPreviewActive) {
            mHasRemoteUpdateDuringHistory = false
        }

        mNoteEditorStreams!!.loadNote(noteID!!) { note -> onNoteLoaded(note) }
    }

    @Suppress("DEPRECATION")
    private fun onNoteLoaded(note: Note?) {
        val hostActivity = activity
        if (hostActivity == null || hostActivity.isFinishing) {
            return
        }

        if (note != null) {
            mNote = note

            // Set the current note in NotesActivity when on a tablet
            if (hostActivity is NotesActivity) {
                hostActivity.setCurrentNote(note)
            }

            // Set markdown and preview flags for current note
            mIsMarkdownEnabled = note.isMarkdownEnabled
            mIsPreviewEnabled = note.isPreviewEnabled
            AppLog.add(
                Type.SYNC,
                "Loaded note (ID: " + note.simperiumKey +
                    " / Title: " + note.title +
                    " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                    " / Words: " + NoteUtils.getWordCount(note.content) + ")"
            )
        } else if (mNote == null) {
            // It was deleted since it was tapped. An editor without a note would drop what is typed in it.
            onNoteMissing(hostActivity)
            return
        }

        refreshContent(false)

        if (mMatchOffsets != null) {
            val columnIndex = mNote!!.getBucket().getSchema().getFullTextIndex()
                .getColumnIndex(Note.CONTENT_PROPERTY)
            mHighlighter!!.highlightMatches(
                mMatchOffsets,
                columnIndex,
                mNote!!.content
            )
        }

        mContentEditText!!.addTextChangedListener(this)

        // NoteEditorActivity loads its note without setNote(), so an empty note must hide the placeholder here too.
        if (mNote != null) {
            setPlaceholderVisible(false)
        }

        if (mNote != null && mNote!!.content.isEmpty()) {
            // Show soft keyboard
            mContentEditText!!.requestFocus()

            Handler().postDelayed({
                val currentActivity = activity

                if (currentActivity != null) {
                    val inputMethodManager =
                        currentActivity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?

                    inputMethodManager?.showSoftInput(mContentEditText, 0)
                }
            }, 100)
        }

        updateMarkdownView()
        requireActivity().invalidateOptionsMenu()
        linkifyEditorContent()
        mIsLoadingNote = false

        if (mNote != null && mShareSheetNoteKey == mNote!!.simperiumKey) {
            findShareBottomSheet()?.updatePublishedState(mNote!!.isPublished)
        }
        reloadHistoryOfRebuiltSheet()
    }

    private fun onNoteMissing(hostActivity: Activity) {
        Toast.makeText(hostActivity, R.string.open_note_error, Toast.LENGTH_SHORT).show()

        if (hostActivity is NotesActivity) {
            mIsLoadingNote = false
            mContentEditText!!.addTextChangedListener(this)
            setPlaceholderVisible(true)
        } else {
            hostActivity.finish()
        }
    }

    private fun linkifyEditorContent() {
        val hostActivity = activity
        if (hostActivity == null || hostActivity.isFinishing) {
            return
        }

        if (PrefUtils.getBoolPref(hostActivity, PrefUtils.PREF_DETECT_LINKS)) {
            SimplenoteLinkify.addLinks(mContentEditText!!, Linkify.ALL)
        }
    }

    // Show tabs if markdown is enabled globally, for current note, and not tablet landscape
    private fun updateMarkdownView() {
        if (!mIsMarkdownEnabled) {
            return
        }

        if (activity is NotesActivity) {
            // This fragment lives in NotesActivity, so load markdown in this fragment's WebView.
            loadMarkdownData()
        } else {
            // This fragment lives in the NoteEditorActivity's ViewPager.
            if (mNoteMarkdownFragment == null) {
                mNoteMarkdownFragment = (requireActivity() as NoteEditorActivity).getNoteMarkdownFragment()
                (requireActivity() as NoteEditorActivity).showTabs()
            }
            // Load markdown in the sibling NoteMarkdownFragment's WebView.
            mNoteMarkdownFragment!!.updateMarkdown(mContentEditText!!.previewTextContent)
        }
    }

    private fun setChips(tags: List<String>) {
        mTagPadding!!.visibility = if (tags.isNotEmpty()) View.VISIBLE else View.GONE
        mTagChips!!.visibility = if (tags.isNotEmpty()) View.VISIBLE else View.GONE
        mTagChips!!.setSingleSelection(true)
        mTagChips!!.removeAllViews()

        for (tag in tags) {
            val chip = layoutInflater.inflate(R.layout.tag_chip, mTagChips, false) as Chip
            chip.text = tag
            chip.setCheckedIcon(null)
            chip.setCloseIconVisible(false)
            chip.setStateListAnimator(null)
            chip.setOnCheckedChangeListener { _, isChecked -> chip.setCloseIconVisible(isChecked) }
            chip.setOnCloseIconClickListener { view ->
                mNote?.let { note ->
                    val tagName = (view as Chip).text.toString()
                    readTagsChangedElsewhere(note)
                    viewModel!!.removeTag(tagName, note)
                }
            }
            mTagChips!!.addView(chip)
        }
    }

    companion object {
        const val ARG_IS_FROM_WIDGET = "is_from_widget"
        const val ARG_ITEM_ID = "item_id"
        const val ARG_NEW_NOTE = "new_note"
        const val ARG_MATCH_OFFSETS = "match_offsets"
        const val ARG_MARKDOWN_ENABLED = "markdown_enabled"
        const val ARG_PREVIEW_ENABLED = "preview_enabled"

        private const val STATE_NOTE_ID = "state_note_id"

        // DODROID-884: the content EditText no longer saves its own instance state (it would
        // overflow binder for large notes), so we persist just the cursor position ourselves.
        private const val STATE_CURSOR_POSITION = "state_cursor_position"
        private const val STATE_CONTENT_HAS_FOCUS = "state_content_has_focus"
        private const val STATE_KEYBOARD_DISMISSED = "state_keyboard_dismissed"
        private const val STATE_HISTORY_PREVIEW_ACTIVE = "state_history_preview_active"
        private const val STATE_REMOTE_UPDATE_DURING_HISTORY = "state_remote_update_during_history"
        private const val STATE_SHARE_SHEET_NOTE_KEY = "state_share_sheet_note_key"
        private const val AUTOSAVE_DELAY_MILLIS = 2000L
        private const val MAX_REVISIONS = 30
        private const val PUBLISH_TIMEOUT = 20000L
        private const val HISTORY_TIMEOUT = 10000L
        private const val HISTORY_RELOAD_DELAY = 500L
    }
}
