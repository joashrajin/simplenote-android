package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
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
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TextAppearanceSpan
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
import android.webkit.WebView
import android.widget.CursorAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ShareCompat
import androidx.core.view.MenuCompat
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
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
import com.automattic.simplenote.compose.LongLineNote
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.di.DefaultDispatcher
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteSaves
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.content
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.getNewestOf
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.models.hasDeleted
import com.automattic.simplenote.models.resetCount
import com.automattic.simplenote.models.saveAsNewNote
import com.automattic.simplenote.models.whenAllStored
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
import com.automattic.simplenote.utils.FindHighlights
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.InNoteFindController
import com.automattic.simplenote.utils.LongLines
import com.automattic.simplenote.utils.MatchOffsetHighlighter
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.PreviewFindViewport
import com.automattic.simplenote.utils.ScrollPositionKeeper
import com.automattic.simplenote.utils.SharedNoteFile
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.SimplenoteMovementMethod
import com.automattic.simplenote.utils.SpaceTokenizer
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView.OnTagAddedListener
import com.automattic.simplenote.utils.TextHighlighter
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.carryEdits
import com.automattic.simplenote.utils.markdown.PreviewWebViewClient
import com.automattic.simplenote.utils.markdown.syncTextZoom
import com.automattic.simplenote.utils.markdown.turnOffLocalAccess
import com.automattic.simplenote.utils.withEntryChanges
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.automattic.simplenote.viewmodels.NoteEditorViewModel
import com.automattic.simplenote.viewmodels.NoteEditorViewModel.NoteEditorEvent
import com.automattic.simplenote.widgets.ChecklistTyping
import com.automattic.simplenote.widgets.InNoteFindBarView
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.Query
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.wordpress.passcodelock.AppLockManager
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.FutureTask
import javax.inject.Inject

@AndroidEntryPoint
class NoteEditorFragment :
    Fragment(),
    Bucket.OnBeforeUpdateObjectListener<Note>,
    Bucket.OnNetworkChangeListener<Note>,
    Bucket.OnSyncObjectListener<Note>,
    NoteEditorStreams.ChangeListener,
    TextWatcher,
    OnTagAddedListener,
    View.OnFocusChangeListener,
    SimplenoteEditText.OnSelectionChangedListener,
    SimplenoteEditText.OnCheckboxToggledListener,
    InNoteFindController.EditFindTarget,
    InNoteFindController.PreviewFindTarget {

    @Inject
    lateinit var mCrashLogging: CrashLogging

    // A save renews it in the background with mSaveLock held, so another note only replaces it between saves.
    @Volatile
    private var mNote: Note? = null
        set(value) {
            synchronized(mSaveLock) {
                if (value?.simperiumKey != field?.simperiumKey) {
                    mKeptEditsKey = null
                }
                field = value
            }
        }
    private val mAutoSaveRunnable = Runnable { saveAndSyncNote() }

    @Inject
    lateinit var mNotesBucket: Bucket<Note>

    @Inject
    lateinit var mTagsBucket: Bucket<Tag>

    @Inject
    lateinit var notesRepository: NotesRepository

    @field:Inject
    @field:DefaultDispatcher
    @JvmField
    @VisibleForTesting
    var markdownDispatcher: CoroutineDispatcher = Dispatchers.Default

    private var mRootView: View? = null
    private var mTagPadding: View? = null
    private var mContentEditText: SimplenoteEditText? = null

    // Inflated when the first text too long to lay out is shown.
    private var mLongLineNote: ComposeView? = null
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

    // The one read whose note the pane may show: reads run side by side and can end in any order.
    private var mNoteRead: Job? = null
    // The note it reads, until that is delivered. A rebuild before then saves it, not the note still shown.
    private var mReadingNoteKey: String? = null
    internal val readingNoteKey: String? get() = mReadingNoteKey

    // Where the user was typing before this editor took over, until its note is shown.
    private var mTypingState: NoteEditorTypingState? = null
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
    private var mActiveMatchHighlighter: TextHighlighter? = null
    private val mFindHighlights = FindHighlights()
    private var mScrollView: NestedScrollView? = null
    private var mTwoPaneFindController: InNoteFindController? = null
    private var mMatchOffsets: String? = null
    private var mSearchMatchIndexedContent: String? = null
    private val mSearchMatchCharacterLocations = SparseIntArray()
    internal var mSearchMatchLocationIndex: MatchOffsetHighlighter.LocationIndex? = null
    private var mChecklistTyping: ChecklistTyping? = null

    // A remote update of the open note arrived while the history sheet was showing a revision in the editor.
    private var mHasRemoteUpdateDuringHistory = false

    // The editor holds a history revision rather than the note, from the sheet's show until Cancel, Restore, a
    // dismiss, the timeout or closeHistory. Unlike the sheet's dialog, it stays set while the host is stopped and
    // the dialog hidden.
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

    // The change being merged with the editor's text, until finishMerge. Changed with mSaveLock held.
    @Volatile
    private var mMerge: Merge? = null

    // Set once finishMerge has made the bucket's newest copy right, so that an update read before it isn't used.
    @Volatile
    private var mHasStoredMerge = false

    // Set while the open note changed elsewhere, its editor has edits of its own and hasn't shown the stored note yet.
    // The new note with this key has those edits, and later ones go there too instead of over the stored note. Needs
    // mSaveLock.
    private var mKeptEditsKey: String? = null

    // Set on resume until the stored note is read: it may have changed while the editor heard of no changes.
    private var mIsCheckingStoredNote = false

    // Changes with each save of the editor, so a read can tell whether one happened meanwhile. Needs mSaveLock.
    private var mSaveCount = 0
    private var mWidgetSaveCount = 0

    // The version of the newest SaveCopy. Anything that makes a copy older than the editor raises it, and a save of
    // an older copy stores nothing. Only the main thread changes it.
    @Volatile
    private var mSaveVersion = 0

    private var mResetCountAtLoad = 0

    private var mError: LinearLayout? = null
    private var mNoteMarkdownFragment: NoteMarkdownFragment? = null
    private var mPreferences: SharedPreferences? = null
    private var mCss: String? = null
    private var mMarkdown: WebView? = null
    private var mFindViewport: PreviewFindViewport? = null
    private var mScrollKeeper: ScrollPositionKeeper? = null
    private var mScrollBeforeHistory: Int? = null
    // Where the pane's preview goes once an update has rendered it again.
    private var mPreviewScrollOverUpdate: Int? = null
    private var mMarkdownRenderJob: Job? = null
    private var mLastRenderedMarkdownInput: MarkdownRenderInput? = null
    private var mInFlightMarkdownInput: MarkdownRenderInput? = null
    private var mIsMarkdownDirty = true
    private var mIsUpdatingHistoryPreview = false
    private val mHistoryMarkdownHandler = Handler(Looper.getMainLooper())
    private val mHistoryMarkdownRunnable = Runnable {
        if (isAdded && view != null) {
            updateMarkdownView()
        }
    }
    private var mIsPaused = false

    // Set from onStop() until the editor starts again.
    private var mIsStopped = false
    private var mIsKeyboardVisible = false
    private var mKeyboardState = NoteEditorKeyboardState(false)
    private var mIsFromWidget = false

    private var viewModel: NoteEditorViewModel? = null
    private var historyViewModel: HistoryBottomSheetViewModel? = null

    // The system rebuilt the history sheet with this editor, and its versions have to be loaded again.
    private var mIsReloadingHistory = false
    private val mHistoryReloadRunnable = Runnable { requestRevisionsOfRebuiltSheet() }

    private var mNoteEditorStreams: NoteEditorStreams? = null
    private var mTextVersion: Long = 0L
    private var mLinksDirty = false
    @Volatile
    private var mHasActiveView = false

    @VisibleForTesting
    internal var mLinkifyDispatcher: CoroutineDispatcher = Dispatchers.Default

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
                // Behind the Preview tab the editor gets no onPause(), so this can run on a stopped screen.
                historyBottomSheet.dismissAllowingStateLoss()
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
                                BrowserUtils.launchBrowserOrShowError(requireContext(), mLinkUrl!!)
                            } catch (e: Exception) {
                                BrowserUtils.showDialogErrorException(requireContext(), linkText)
                                e.printStackTrace()
                            }
                        } else {
                            val uri = Uri.parse(mLinkUrl!!)
                            val i = Intent(Intent.ACTION_VIEW)
                            i.data = uri
                            try {
                                startActivity(i)
                            } catch (_: ActivityNotFoundException) {
                                BrowserUtils.showDialogErrorException(requireContext(), mLinkUrl!!)
                            }
                        }

                        mode.finish() // Action picked, so close the CAB
                    }

                    true
                }
                R.id.menu_copy -> {
                    if (mLinkText != null && activity != null) {
                        if (BrowserUtils.copyToClipboard(requireContext(), mLinkText)) {
                            snackbarAnchorView()?.let {
                                Snackbar.make(it, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
                            }
                        } else {
                            snackbarAnchorView()?.let {
                                Snackbar.make(it, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
                            }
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
    private var mPublishGiveUpRunnable: Runnable? = null
    private var mHideActionOnSuccess = false

    // The published tag to put back if no confirmation comes, or null when the request changed nothing.
    private var mPublishRestoreValue: Boolean? = null

    // Resets note publish status if Simperium never returned the new publish status
    private val mPublishTimeoutRunnable = Runnable {
        if (!isAdded) return@Runnable

        requireActivity().runOnUiThread {
            val note = mNote ?: return@runOnUiThread
            if (note.simperiumKey != mPublishNoteKey) {
                return@runOnUiThread
            }

            mPublishRestoreValue?.let {
                note.isPublished = it
                // Into the newest copy, as this one may be older than a pin from the list. Before Retry reads it.
                holdingSaveLocks {
                    try {
                        mNotesBucket.getNewestOf(note).apply { isPublished = it }.save()
                    } catch (_: BucketObjectMissingException) {
                        // Gone, so there is nothing to put back.
                    }
                }
            }

            updatePublishedState(false)
        }
    }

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

        mNoteEditorStreams = NoteEditorStreams(
            notesRepository,
            lifecycleScope,
            defaultDispatcher = mLinkifyDispatcher
        )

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

        mAutoSaveHandler = Handler(Looper.getMainLooper())
        mPublishTimeoutHandler = Handler(Looper.getMainLooper())
        mHistoryTimeoutHandler = Handler(Looper.getMainLooper())

        mMatchHighlighter = TextHighlighter(
            requireActivity(),
            R.attr.editorSearchHighlightForegroundColor,
            R.attr.editorSearchHighlightBackgroundColor
        )
        mActiveMatchHighlighter = TextHighlighter(
            requireActivity(),
            R.attr.colorOnPrimary,
            R.attr.colorPrimary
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
                if (isOpenWithoutPasscode()) return null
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
                val textView = view as TextView
                val rawTitle = cursor?.getString(cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)).orEmpty()
                if (rawTitle.isBlank()) {
                    val untitledContext = context ?: mActivity
                    val untitled = SpannableString(untitledContext.getString(R.string.new_note_list))
                    untitled.setSpan(
                        TextAppearanceSpan(untitledContext, R.style.UntitledNoteAppearance),
                        0,
                        untitled.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    textView.text = untitled
                } else {
                    textView.text = rawTitle
                }
            }

            override fun convertToString(cursor: Cursor?): CharSequence {
                val rawTitle = cursor?.getString(cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)).orEmpty()
                return rawTitle.ifBlank {
                    (context ?: mActivity).getString(R.string.new_note_list)
                }
            }

            override fun newView(context: Context?, cursor: Cursor?, parent: ViewGroup?): View? {
                return mActivity.layoutInflater.inflate(R.layout.autocomplete_list_item, null)
            }

            override fun runQueryOnBackgroundThread(filter: CharSequence?): Cursor? {
                if (filter == null || isOpenWithoutPasscode()) {
                    return null
                }

                val currentContext = context ?: return null
                val sortOrder = SortOrder.fromPreference(
                    PrefUtils.getIntPref(currentContext, PrefUtils.PREF_SORT_ORDER)
                )
                val result = mNoteEditorStreams?.interlinkSuggestions(
                    filter.toString(),
                    sortOrder,
                    mNote?.simperiumKey,
                )

                if (result !is NoteQueryResult.Notes) {
                    return null
                }

                val cursor: Cursor = result.cursor
                val viewContext = context
                if (viewContext == null || !mHasActiveView) {
                    cursor.close()
                    return null
                }

                val heightAutocomplete = DisplayUtils.dpToPx(viewContext, cursor.count * 48)
                val heightDisplay = DisplayUtils.getDisplayPixelSize(viewContext).y
                val heightDropdown = minOf(heightDisplay / 4, heightAutocomplete)

                mActivity.runOnUiThread {
                    if (mHasActiveView) {
                        mContentEditText?.dropDownHeight = heightDropdown
                    }
                }
                return cursor
            }
        }

        WidgetUtils.updateNoteWidgets(requireActivity().applicationContext)
    }

    // A share opens the editor without the passcode, so until it resumes behind the lock it suggests no other notes.
    private fun isOpenWithoutPasscode(): Boolean {
        val appLock = AppLockManager.getInstance().getAppLock() ?: return false
        val isResumedWithoutPasscode = (activity as? NoteEditorActivity)?.isResumedWithoutPasscode == true
        return appLock.isPasswordLocked() && (isResumedWithoutPasscode || appLock.isUnlockPending())
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        // NoteEditorActivity has a find bar of its own. Elsewhere the editor brings one, which stays through a fold.
        val layout = if (requireActivity() is NoteEditorActivity) {
            R.layout.fragment_note_editor
        } else {
            R.layout.fragment_note_editor_with_find
        }
        val rootView = inflater.inflate(layout, container, false)
        mRootView = rootView
        mScrollView = rootView.findViewById(R.id.note_editor)
        val contentEditText: SimplenoteEditText = rootView.findViewById(R.id.note_content)
        mContentEditText = contentEditText
        mHasActiveView = true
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
            mTypingState = NoteEditorTypingState.from(savedInstanceState)
            mKeyboardState = NoteEditorKeyboardState(mTypingState?.isKeyboardDismissed == true)
        } else {
            takeOverTyping(arguments?.getString(ARG_ITEM_ID), arguments?.getBundle(ARG_TYPING_STATE))
        }
        contentEditText.addOnSelectionChangedListener(this)
        contentEditText.setOnCheckboxToggledListener(this)
        contentEditText.setOnChecklistErrorListener { error ->
            mCrashLogging.sendReport(error, emptyMap(), null)
        }
        contentEditText.setOnUndoRedoStateChangedListener { _, _ -> activity?.prepareToolbarMenuAgain() }
        contentEditText.movementMethod = SimplenoteMovementMethod.getInstance()
        contentEditText.onFocusChangeListener = this
        contentEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, PrefUtils.getFontSize(requireContext()).toFloat())
        contentEditText.setDropDownBackgroundResource(R.drawable.bg_list_popup)
        contentEditText.setAdapter(mLinkAutocompleteAdapter!!)
        val tagInput: TagsMultiAutoCompleteTextView = rootView.findViewById(R.id.tag_input)
        mTagInput = tagInput
        tagInput.setBucketTag(mTagsBucket)
        tagInput.doAfterTextChanged { if (tagInput.hasFocus() && !it.isNullOrEmpty()) endListPick() }
        tagInput.setDropDownBackgroundResource(R.drawable.bg_list_popup)
        tagInput.setTokenizer(SpaceTokenizer())
        tagInput.setAdapter(mTagAutocompleteAdapter!!)
        tagInput.onFocusChangeListener = this
        mTagChips = rootView.findViewById(R.id.tag_chips)
        mTagPadding = rootView.findViewById(R.id.tag_padding)
        mHighlighter = MatchOffsetHighlighter(mMatchHighlighter!!, contentEditText)
        mPlaceholderView = rootView.findViewById(R.id.placeholder)
        // Beside the list, showing a note does not move the focus into its text.
        if (DisplayUtils.isTwoPane(requireActivity())) {
            rootView.findViewById<View>(R.id.editor_content).isFocusableInTouchMode = true
        }
        rootView.findViewById<InNoteFindBarView>(R.id.search_match_bar)?.let { findBar ->
            val controller = InNoteFindController(findBar)
            controller.editTarget = this
            controller.previewTarget = this
            controller.onOpenedByUserChanged = { (activity as? NotesActivity)?.setFindBarClosesOnBack(it) }
            controller.restoreState(savedInstanceState)
            mTwoPaneFindController = controller
        }
        trackKeyboardVisibility()

        if (DisplayUtils.isTwoPane(requireActivity()) && mNote == null) {
            showPlaceholderView(true)
            requireActivity().invalidateOptionsMenu()

            if (BrowserUtils.isWebViewInstalled(requireContext())) {
                (rootView.findViewById<View>(R.id.stub_webview) as ViewStub).inflate()
                mMarkdown = mRootView!!.findViewById(R.id.markdown)
                mMarkdown!!.turnOffLocalAccess()
                mMarkdown!!.syncTextZoom(resources.configuration.fontScale)
                // The editor under the preview is as tall as its text, which would still scroll the preview away.
                mFindViewport = PreviewFindViewport(
                    mMarkdown!!,
                    mScrollView!!,
                    ::saveScrollPosition,
                    listOf(rootView.findViewById(R.id.editor_content)),
                    onTouched = { mScrollKeeper?.cancel() }
                )
                mMarkdown!!.webViewClient = object : PreviewWebViewClient(requireActivity()) {
                    override fun onPageFinished(view: WebView, url: String) {
                        super.onPageFinished(view, url)
                        if (mMarkdown!!.visibility == View.VISIBLE) {
                            Handler(Looper.getMainLooper()).postDelayed(
                                {
                                    // The editor scrolls to no saved position in a text too long to edit, and so
                                    // has not started to save this page's. A note being read is not this page's.
                                    if (!mIsLoadingNote && mNote?.simperiumKey != null) {
                                        scrollKeeper()?.listen()
                                    }

                                    // A find scrolls to its match, which the saved position would undo.
                                    if (mNote != null && mNote!!.simperiumKey != null &&
                                        mFindViewport?.isOn != true
                                    ) {
                                        // A WebView measured to the text's height asks for no other when
                                        // its page is longer, which would cut the page off there.
                                        mMarkdown?.requestLayout()
                                        val position = mPreviewScrollOverUpdate
                                            ?: mPreferences!!.getInt(mNote!!.simperiumKey, 0)
                                        mPreviewScrollOverUpdate = null
                                        scrollKeeper()?.restore(
                                            position,
                                            waitsForContent = true
                                        )
                                    }
                                },
                                requireContext().resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
                            )
                            mTwoPaneFindController?.onPreviewContentLoaded()
                        }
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
        } else if (DisplayUtils.isTwoPane(requireActivity()) && savedInstanceState != null) {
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

        // No lifecycle state: the toolbar keeps the items while something else covers the paused editor.
        requireActivity().addMenuProvider(menuProvider, viewLifecycleOwner)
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
                Toast.makeText(requireContext(), noteEditorEvent.messageRes, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mMarkdown?.syncTextZoom(newConfig.fontScale)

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
        } else {
            showActiveFindMatchAfterLayout()
        }

        hideToolbarForLandscapeEditing()
    }

    /** Lines wrap anew in a window of another width, which can leave a typed find's match out of view. */
    private fun showActiveFindMatchAfterLayout() {
        // While the note is typed in, its matches stay, and the view belongs to the cursor.
        if (!hasFindMatches() || mContentEditText?.hasFocus() == true) {
            return
        }
        val root = mRootView ?: return
        // The pane can be removed before this is drawn, and a detached view has another observer.
        val observer = root.viewTreeObserver
        observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                (if (observer.isAlive) observer else root.viewTreeObserver).removeOnPreDrawListener(this)
                val host = activity
                if (host is NoteEditorActivity) {
                    host.showActiveFindMatch()
                } else {
                    mTwoPaneFindController?.scrollToActiveMatch()
                }
                return true
            }
        })
    }

    private fun getFirstSearchMatchLocation(): Int {
        val editorActivity = activity
        if (editorActivity is NoteEditorActivity) {
            val byteLocation = editorActivity.getCurrentSearchMatchIndexLocation()
            return getSearchMatchCharacterLocation(byteLocation)
        }

        // The pane's find bar can be past the first match, e.g. when the device turns.
        val byteLocation = mTwoPaneFindController?.findCurrentStaticMatchByteOffset()
            ?: MatchOffsetHighlighter.getFirstMatchByteLocation(mMatchOffsets)
        return getSearchMatchCharacterLocation(byteLocation)
    }

    private fun getSearchMatchCharacterLocation(byteLocation: Int): Int {
        val cachedIndex = mSearchMatchCharacterLocations.indexOfKey(byteLocation)
        if (cachedIndex >= 0) {
            return mSearchMatchCharacterLocations.valueAt(cachedIndex)
        }

        val locationIndex = getSearchMatchLocationIndex()
        val characterLocation = locationIndex?.getCharacterLocation(byteLocation) ?: 0
        mSearchMatchCharacterLocations.put(byteLocation, characterLocation)
        return characterLocation
    }

    private fun getSearchMatchLocationIndex(): MatchOffsetHighlighter.LocationIndex? {
        mSearchMatchLocationIndex?.let { return it }

        val content = mContentEditText?.text ?: return null
        val indexedContent = getSearchMatchIndexedContent() ?: return null

        val highlighterIndex = mHighlighter?.locationIndex
        val locationIndex = if (highlighterIndex != null && highlighterIndex.matchesContentLength(content.length)) {
            highlighterIndex
        } else {
            MatchOffsetHighlighter.LocationIndex.build(content, indexedContent)
        }
        mSearchMatchLocationIndex = locationIndex
        return locationIndex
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
        clearSearchMatchLocationCache()
    }

    private fun clearSearchMatchLocationCache() {
        mSearchMatchIndexedContent = null
        mSearchMatchCharacterLocations.clear()
        mSearchMatchLocationIndex = null
        mHighlighter?.clearLocationIndex()
    }

    /** An update passes where the text was, and only a load goes to the saved position. */
    private fun setScroll(keptScroll: Int? = null) {
        // A saved position is one in the whole text, which only the Preview shows.
        if (isTextTooLongToEdit && !isTabletMarkdownVisible()) {
            mScrollKeeper?.cancel()
            mScrollView?.scrollTo(0, 0)
            return
        }

        // If a note was loaded with search matches, scroll to the first match in the editor
        if (mMatchOffsets != null && !isTextTooLongToEdit) {
            if (!isAdded) {
                return
            }
            scrollKeeper()?.listen()

            // Get the character location of the first search match
            val matchLocation = getFirstSearchMatchLocation()
            if (matchLocation == 0) {
                return
            }

            val scrollView = mScrollView ?: return
            mScrollKeeper?.cancel()
            mContentEditText!!.scrollViewportToOffset(scrollView, matchLocation, true)
        } else if (mNote != null && mNote!!.simperiumKey != null) {
            val keeper = scrollKeeper() ?: return
            keeper.listen()
            // A find with matches in a note just loaded scrolls to its own, and the saved position would undo that.
            val position = keptScroll
                ?: if (hasFindMatches()) null else mPreferences!!.getInt(mNote!!.simperiumKey, 0)
            if (position != null) {
                keeper.restore(position, waitsForContent = false)
            } else {
                keeper.cancel()
            }
        }
    }

    private fun saveScrollPosition(scrollY: Int) {
        // The notice over a text too long to edit has no place of its own, and would replace the Preview's.
        if (mNote != null && !(isTextTooLongToEdit && !isTabletMarkdownVisible())) {
            mPreferences!!.edit().putInt(mNote!!.simperiumKey, scrollY).apply()
        }
    }

    private fun scrollKeeper(): ScrollPositionKeeper? {
        val scrollView = mScrollView ?: return null
        return mScrollKeeper ?: ScrollPositionKeeper(
            scrollView,
            { mContentEditText?.scrollViewportTo(scrollView, it) },
            // While a find scrolls the preview itself, this stays at the top.
            { mFindViewport?.isOn == true },
            ::saveScrollPosition
        ).also { mScrollKeeper = it }
    }

    fun removeScrollListener() {
        mScrollKeeper?.stop()
    }

    fun scrollToMatch(location: Int) {
        val scrollView = mScrollView ?: return
        if (isAdded && view != null && mMatchOffsets != null) {
            val characterLocation = getSearchMatchCharacterLocation(location)
            mContentEditText!!.scrollViewportToOffset(scrollView, characterLocation, true)
        }
    }

    // The Preview tab hides the editor without resuming it, while the menu there acts on the editor's note.
    private fun isBehindPreviewTab(): Boolean = (activity as? NoteEditorActivity)?.isEditorBehindPreview() == true

    private fun startHearingOfChanges() {
        mNoteEditorStreams!!.startChangeCollection(this)
        mNotesBucket.addOnBeforeUpdateObjectListener(this)
        // These stay until the editor goes: a merge can finish after the editor has stopped hearing of changes.
        mNotesBucket.addOnNetworkChangeListener(this)
        mNotesBucket.addOnSyncObjectListener(this)
        AppLog.add(Type.SYNC, "Added note bucket listener (NoteEditorFragment)")
    }

    private fun stopHearingOfChanges() {
        mNoteEditorStreams!!.stopChangeCollection()
        mNotesBucket.removeOnBeforeUpdateObjectListener(this)
        AppLog.add(Type.SYNC, "Removed note bucket listener (NoteEditorFragment)")
    }

    override fun onStart() {
        super.onStart()
        mIsStopped = false
        if (isBehindPreviewTab()) {
            startHearingOfChanges()
        }

        resumePublishRequest()
    }

    // What onResume() does for the Edit tab. Behind the Preview tab the editor gets no further than onStart().
    internal fun catchUpBehindPreview() {
        if (isAdded && isBehindPreviewTab()) {
            refreshSettingsChangedElsewhere()
            showNoteChangedWhileAway()
            reloadHistoryOfRebuiltSheet()
        }
    }

    override fun onStop() {
        super.onStop()
        mIsStopped = true

        // As onPause does for the Edit tab: a confirmation can go unheard from here on, and the timeout would then
        // reverse the publish or unpublish.
        mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)

        // A paused editor can still be typed in, in multi-window. Once stopped, it writes only saved text into changes.
        if (mContentEditText?.plainTextContent != mSyncedEditorContent) {
            saveNote()
        }
        updateWidgetsAfterSaves()

        // A change merged without this editor would be lost under a save that isn't stored yet, so until then
        // onNoteSaved() is left to end it.
        if (isBehindPreviewTab() && mNotesBucket.getUnstored(mNote?.simperiumKey) == null) {
            stopHearingOfChanges()
        }
    }

    override fun onResume() {
        super.onResume()
        checkWebView()
        mIsPaused = false
        startHearingOfChanges()
        refreshSettingsChangedElsewhere()
        mTagInput!!.setOnTagAddedListener(this)
        showNoteChangedWhileAway()
        resumePublishRequest()
        reloadHistoryOfRebuiltSheet()

        val contentEditText = mContentEditText
        if (contentEditText != null) {
            contentEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, PrefUtils.getFontSize(requireContext()).toFloat())

            if (mKeyboardState.shouldShowKeyboardOnResume(contentEditText.hasFocus())) {
                showSoftKeyboard()
            }
        }

        mMarkdown?.syncTextZoom(resources.configuration.fontScale)
        if (mIsMarkdownEnabled && isTabletMarkdownVisible()) {
            loadMarkdownData()
        }
    }

    private fun refreshSettingsChangedElsewhere() {
        val openNote = mNote ?: return
        if (mIsLoadingNote) {
            return
        }

        val note = readSettingsChangedElsewhere(openNote)
        updateSheets()
        refreshLongLineNotice()

        if (note.isMarkdownEnabled != mIsMarkdownEnabled) {
            mIsMarkdownEnabled = note.isMarkdownEnabled
            showMarkdownActionOrTabs()
        }

        if (note.isDeleted != openNote.isDeleted ||
            note.getSystemTags().toString() != openNote.getSystemTags().toString()
        ) {
            requireActivity().invalidateOptionsMenu()
        }

        // The save on pause can have read the new tags already, without showing them.
        showTagsKeepingTypedTag(note)
    }

    // New chips clear the tag field, which can hold a half-typed tag.
    private fun showTagsKeepingTypedTag(note: Note) {
        if (viewModel!!.isShowingTagsOf(note)) {
            return
        }

        val typedTag = mTagInput!!.text.toString()
        viewModel!!.update(note)
        // Setting text that has a space in it adds what stands before the space as a tag.
        mTagInput!!.setText(typedTag.trimStart())
        mTagInput!!.setSelection(mTagInput!!.length())
    }

    // The Collaborators and Edit Tags screens save tags through their own copy of the note, and a rename started in
    // Edit Tags can still be running while the editor is open. Adding or removing a tag here saves the whole list, so
    // it has to start from the newest one. That save writes the whole note, so its other settings, e.g. a pin set in
    // a second editor that a link opened for this note, have to be the newest too. This reads on the main thread, as
    // onPause() does, so that no tag can be added before the list is current. Returns the note to change.
    private fun readSettingsChangedElsewhere(note: Note): Note = synchronized(mSaveLock) {
        val storedNote = try {
            mNotesBucket.getNewestOf(note)
        } catch (exception: BucketObjectMissingException) {
            return note
        }

        // An older stored note means the editor's own last save is still being stored. A date in the future is not
        // the editor's own: it came from a device whose clock runs ahead. Nor is other content or a newer version,
        // which a device that was offline can date earlier.
        val isOwnSavePending = storedNote.content == note.content &&
            storedNote.version <= note.version &&
            storedNote.modificationDate.before(note.modificationDate) &&
            !note.modificationDate.after(Calendar.getInstance())
        if (isOwnSavePending) {
            return note
        }

        // Content that the editor doesn't show yet stays in the note. The editor shows it when it refreshes.
        mNote = storedNote
        storedNote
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

        val saveCountBeforeRead = synchronized(mSaveLock) {
            mIsCheckingStoredNote = true
            mSaveCount
        }
        val key = openNote.simperiumKey
        mNoteEditorStreams!!.loadNoteOrWhetherGone(key) { storedNote, isGone ->
            // Held until the note is shown, so that no save makes the read an old one in between.
            synchronized(mSaveLock) {
                mIsCheckingStoredNote = false
                when {
                    // A logout empties the bucket, and what was read belongs to the account that left.
                    mNotesBucket.resetCount != mResetCountAtLoad -> Unit
                    // A save, a change heard of or another note in the pane meanwhile: the read may predate it.
                    mSaveCount != saveCountBeforeRead || mNote !== openNote -> showNoteChangedWhileAway()
                    isGone || mNotesBucket.hasDeleted(key) -> closeDeletedNote(key)
                    storedNote != null && isWrittenAfterDeletion(storedNote) -> closeDeletedNote(key)
                    // A note that is stored but too long to read is left as it is.
                    storedNote != null -> showStoredNoteChangedWhileAway(storedNote)
                }
            }
        }
    }

    // Every save of a note deleted for good fails silently, so its editor keeps what was typed in it and closes. In
    // the two-pane view, the note list moves the pane instead.
    fun closeDeletedNote(noteKey: String) {
        val hostActivity = activity as? NoteEditorActivity ?: return

        // A logout empties the bucket too, and the note's text belongs to the account that left.
        if (hostActivity.isFinishing || mIsLoadingNote || mNote?.simperiumKey != noteKey ||
            mNotesBucket.resetCount != mResetCountAtLoad
        ) {
            return
        }

        leaveRemovedNote(isDeletedForGood = true)
        hostActivity.close()
    }

    private fun showStoredNoteChangedWhileAway(storedNote: Note) {
        val contentEditText = mContentEditText ?: return

        if (!isResumed && !isBehindPreviewTab()) {
            // This read goes unshown, so a save must go on counting the editor as not having what changed elsewhere.
            mIsCheckingStoredNote = true
            return
        }

        if (mIsLoadingNote || mNote?.simperiumKey != storedNote.simperiumKey) {
            return
        }

        if (storedNote.content == mSyncedStoredContent && !areEditsKeptElsewhere()) {
            return
        }

        // This read can predate a change that is still being merged, and shown now it would pass for typing.
        // finishMerge() shows the note instead.
        mMerge?.takeIf { it.note.simperiumKey == storedNote.simperiumKey }?.let {
            it.isUpdateWaiting = true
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
            keepEditsChangedElsewhere(storedNote, editorContent, mIsMarkdownEnabled)
        }
    }

    // The timeout stops while the editor is paused or stopped, and an answer can go unheard then. One that reached
    // the stored note is reported. Otherwise the wait starts over, but ends without putting anything back: the server
    // may have acted on the request already.
    private fun resumePublishRequest() {
        val note = mNote ?: return
        val waiting = mPublishingSnackbar ?: return
        if (note.simperiumKey != mPublishNoteKey) {
            return
        }

        val storedNote = try {
            mNotesBucket.getNewestOf(note)
        } catch (exception: BucketObjectMissingException) {
            note
        }
        val systemTags = storedNote.getSystemTags()
        val isTagged = (0 until systemTags.length()).any { systemTags.optString(it) == Note.PUBLISHED_TAG }

        // The tag is what was asked for, and the server answers by giving the note a link or taking it away.
        if (isTagged == storedNote.publishedUrl.isNotEmpty()) {
            mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)
            // The editor's copy can predate the answer.
            note.isPublished = isTagged
            note.setProperty(Note.PUBLISH_URL_PROPERTY, storedNote.getProperty(Note.PUBLISH_URL_PROPERTY))
            updatePublishedState(true)
            return
        }

        // The wait starts over, so an earlier one must not end it.
        mPublishGiveUpRunnable?.let { mPublishTimeoutHandler?.removeCallbacks(it) }
        mPublishGiveUpRunnable = Runnable {
            // A later request has a snackbar of its own.
            if (isAdded && !mIsStopped && mPublishingSnackbar === waiting) {
                waiting.dismiss()
                mPublishingSnackbar = null
                mPublishNoteKey = null
                mHideActionOnSuccess = false
            }
        }.also { mPublishTimeoutHandler?.postDelayed(it, PUBLISH_TIMEOUT) }
    }

    private fun checkWebView() {
        // When a WebView is installed and mMarkdown is null on a large landscape device, a WebView
        // was not installed when the fragment was created.  So, recreate the activity to refresh
        // the editor view.
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown == null &&
            DisplayUtils.isTwoPane(requireContext())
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
                    // Showing the keyboard would give the content the focus back, maybe with another note in it.
                    if (activity != null && mContentEditText?.hasFocus() == true) {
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

        // Switching to the Preview tab pauses the editor too, but it goes on hearing of changes there.
        if (!isBehindPreviewTab()) {
            mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)
        }

        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryReloadRunnable)

        mHighlighter!!.stop()
        saveNote()
        saveTypedWhileReading()
        AppLog.add(Type.SCREEN, "Paused (NoteEditorFragment)")
    }

    // The widgets last read the note when the editor opened, a new one while it was empty. Not on each save, which
    // typing makes often.
    private fun updateWidgetsAfterSaves() {
        val saveCount = synchronized(mSaveLock) { mSaveCount }
        if (saveCount != mWidgetSaveCount) {
            mWidgetSaveCount = saveCount
            // A save is stored in the background, maybe after this editor is destroyed.
            val context = requireContext().applicationContext
            mNotesBucket.whenAllStored { WidgetUtils.updateNoteWidgets(context) }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mNoteRead?.cancel()
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        mMarkdownRenderJob?.cancel()
        mMarkdownRenderJob = null
        mInFlightMarkdownInput = null
        mLastRenderedMarkdownInput = null
        mIsMarkdownDirty = true
        mHasActiveView = false
        clearSearchMatchLocationCache()
        cancelLinkifyJob()
        // The link's action bar belongs to the activity, which can stay when this editor goes.
        mActionMode?.finish()
        mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
        mContentEditText?.setOnUndoRedoStateChangedListener(null)
        removeWindowFocusListener()
        removeKeyboardStateFocusListener()
        mTwoPaneFindController?.destroy()
        mTwoPaneFindController = null
        (activity as? NotesActivity)?.setFindBarClosesOnBack(false)
        mFindHighlights.clear()
        mScrollKeeper?.stop()
        mScrollKeeper = null
        mFindViewport?.destroy()
        mFindViewport = null
        mScrollView = null
        mLongLineNote = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRemoving) {
            dismissSheetsWithoutEditor()
        }
        mNoteEditorStreams!!.stopChangeCollection()
        mNotesBucket.removeOnBeforeUpdateObjectListener(this)
        if (mMerge == null) {
            stopHearingOfMerges()
        }
        AppLog.add(Type.SYNC, "Removed note bucket listener (NoteEditorFragment)")
        AppLog.add(Type.SCREEN, "Destroyed (NoteEditorFragment)")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        val noteKey = mReadingNoteKey ?: mNote?.simperiumKey
        if (DisplayUtils.isTwoPane(requireActivity()) && noteKey != null) {
            outState.putString(STATE_NOTE_ID, noteKey)
        }
        mTwoPaneFindController?.saveState(outState)

        currentTypingState()?.writeTo(outState)

        outState.putBoolean(STATE_HISTORY_PREVIEW_ACTIVE, mIsHistoryPreviewActive)
        outState.putBoolean(STATE_REMOTE_UPDATE_DURING_HISTORY, mHasRemoteUpdateDuringHistory)
        outState.putString(STATE_SHARE_SHEET_NOTE_KEY, mShareSheetNoteKey)
    }

    // DODROID-884: the EditText no longer saves its cursor and focus itself.
    private fun currentTypingState(): NoteEditorTypingState? {
        // Until the note is shown, the editor has no cursor of its own.
        mTypingState?.let { return it }

        val contentEditText = mContentEditText ?: return null
        val text = contentEditText.text.toString()
        val start = contentEditText.selectionStart
        val end = contentEditText.selectionEnd
        if (start < 0 || end < 0) {
            return null
        }

        return NoteEditorTypingState(
            mNote?.simperiumKey,
            contentEditText.hasFocus(),
            mKeyboardState.isDismissed,
            NoteEditorTypingState.Position(text, start),
            NoteEditorTypingState.Position(text, end),
        )
    }

    /** What the editor of another layout needs to go on with the typing here, or null if nobody types in the note. */
    fun typingState(): Bundle? {
        // The cursor in a version that History shows isn't one in the note.
        if (isPlaceholderVisible() || isBehindPreviewTab() || isTabletMarkdownVisible() || isHistoryPreviewActive()) {
            return null
        }
        return currentTypingState()?.takeIf { it.hasFocus }?.let { state -> Bundle().also(state::writeTo) }
    }

    /** Goes on with the typing that [typingState] of another editor returned, once the note is shown. */
    fun takeOverTyping(noteID: String?, bundle: Bundle?) {
        val typingState = bundle?.let(NoteEditorTypingState::from)?.takeIf { it.noteKey == noteID } ?: return
        mTypingState = typingState
        mKeyboardState = NoteEditorKeyboardState(typingState.isKeyboardDismissed)
    }

    /** Runs [action], which takes the focus, and gives it back to the note if the user was typing there. */
    internal fun keepTypingDuring(action: () -> Unit) {
        val contentEditText = mContentEditText?.takeIf { it.hasFocus() } ?: return action()
        val start = contentEditText.selectionStart
        val end = contentEditText.selectionEnd
        val wantsKeyboard = mKeyboardState.shouldShowKeyboardOnResume(true)

        action()

        if (contentEditText.requestFocus()) {
            contentEditText.setSelection(start, end)
            // An editor that isn't resumed yet does this in onResume().
            if (wantsKeyboard && isResumed) {
                showSoftKeyboard()
            }
        }
    }

    // Needs the text with its checkboxes, as the cursor was saved in that, and fields that can take the focus.
    private fun restoreTyping() {
        // Another note's typing waits, as that note can still be loading.
        val typingState = mTypingState?.takeIf { it.isFor(mNote?.simperiumKey) } ?: return
        mTypingState = null
        // There is no cursor to go on from in a text too long to edit.
        if (isTextTooLongToEdit) {
            return
        }

        val contentEditText = mContentEditText!!
        // The user may have gone on to another field while the note loaded.
        val takesFocus = typingState.hasFocus && requireActivity().currentFocus !is EditText &&
            contentEditText.requestFocus()

        // After the focus, which can move the cursor.
        val (start, end) = typingState.selectionIn(contentEditText.text.toString())
        contentEditText.setSelection(start, end)

        // An editor that isn't resumed yet does this in onResume().
        if (takesFocus && isResumed && mKeyboardState.shouldShowKeyboardOnResume(true)) {
            showSoftKeyboard()
        }
    }

    // The pager hides the menu of the page it is not showing, and a provider has to honour that itself.
    private var isPageMenuVisible = true

    private val isMenuShown: Boolean
        get() = isAdded && !isHidden && isPageMenuVisible && activity !is NoteEditorActivity

    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        isPageMenuVisible = menuVisible
        activity?.invalidateOptionsMenu()
    }

    private val menuProvider = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            if (!isMenuShown) {
                return
            }

            // NotesActivity's two-pane menu already holds the editor items. NoteEditorActivity owns the unified
            // menu itself so Edit and Preview share a single menu.
            if (!mIsFromWidget && activity is NotesActivity && DisplayUtils.isTwoPane(requireActivity()) &&
                mNoteMarkdownFragment == null
            ) {
                return
            }

            menuInflater.inflate(R.menu.note_editor, menu)
            MenuCompat.setGroupDividerEnabled(menu, true)
        }

        override fun onPrepareMenu(menu: Menu) {
            if (!isMenuShown) {
                return
            }

            prepareEditorMenu(menu, isPreviewMode = mMarkdown != null && mMarkdown!!.visibility == View.VISIBLE)
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean {
            if (!isMenuShown) {
                return false
            }

            return handleEditorMenuItemSelected(item)
        }
    }

    internal fun handleEditorMenuItemSelected(item: MenuItem): Boolean {
        endListPick()
        val anchorView = snackbarAnchorView()
        return when (item.itemId) {
            R.id.menu_undo -> {
                undo()
                true
            }
            R.id.menu_redo -> {
                redo()
                true
            }
            R.id.menu_checklist -> {
                insertChecklist()
                true
            }
            R.id.menu_find_in_note -> {
                openInNoteFind()
                true
            }
            R.id.menu_copy -> {
                // A menu opened before the pane lost its note can still offer the item.
                copyPublishedLink()
                true
            }
            R.id.menu_copy_internal -> {
                val note = mNote ?: return true
                val isPreview = (activity as? NoteEditorActivity)?.isPreviewTabSelected() == true
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                    AnalyticsTracker.CATEGORY_LINK,
                    if (isPreview) "internote_link_copied_markdown" else "internote_link_copied_editor"
                )
                val noteLink = SimplenoteLinkify.getNoteLinkWithTitle(note.title, note.simperiumKey)
                if (BrowserUtils.copyToClipboard(requireContext(), noteLink)) {
                    HapticFeedbackUtils.performConfirm(anchorView)
                    anchorView?.let { Snackbar.make(it, R.string.link_copied, Snackbar.LENGTH_SHORT).show() }
                } else {
                    HapticFeedbackUtils.performReject(anchorView)
                    anchorView?.let { Snackbar.make(it, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show() }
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
                HapticFeedbackUtils.performConfirm(anchorView)
                setMarkdown(!item.isChecked)
                true
            }
            R.id.menu_pin -> {
                HapticFeedbackUtils.performConfirm(anchorView)
                // The pin is saved with the whole note, which has to have the editor's text by then.
                saveNote()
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
                // The menu can predate a restore made elsewhere.
                val note = mNote?.let { readSettingsChangedElsewhere(it) }
                if (note?.isDeleted == false) {
                    requireActivity().invalidateOptionsMenu()
                } else {
                    NoteUtils.showDialogDeletePermanently(requireActivity(), note)
                }
                true
            }
            R.id.menu_trash -> {
                if (!isAdded) {
                    return false
                }

                HapticFeedbackUtils.performConfirm(anchorView)
                deleteNote(isTrashing = item.title?.toString() != getString(R.string.restore))
                true
            }
            android.R.id.home -> {
                AppLog.add(Type.ACTION, "Tapped back arrow in app bar (NoteEditorFragment)")
                if (!isAdded) {
                    return false
                }

                closeEditor()
                true
            }
            else -> false
        }
    }

    internal fun snackbarAnchorView(hostActivity: Activity? = activity): View? {
        return hostActivity?.findViewById<View>(R.id.note_editor_root) ?: mRootView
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

    internal fun prepareEditorMenu(
        menu: Menu,
        isPreviewMode: Boolean,
        context: Context = requireActivity(),
        isSyncStatusChipVisible: Boolean = false
    ) {
        DrawableUtils.tintMenuWithAttribute(context, menu, R.attr.toolbarIconColor)

        // Every menu with the editor items has all of them, so a missing info item means there are none to prepare.
        val infoItem = menu.findItem(R.id.menu_info)
        if (infoItem != null) {
            val pinItem = menu.findItem(R.id.menu_pin)
            val shareItem = menu.findItem(R.id.menu_share)
            val historyItem = menu.findItem(R.id.menu_history)
            val publishItem = menu.findItem(R.id.menu_publish)
            val copyLinkItem = menu.findItem(R.id.menu_copy)
            val markdownItem = menu.findItem(R.id.menu_markdown)
            val deleteItem = menu.findItem(R.id.menu_delete)
            val trashItem = menu.findItem(R.id.menu_trash)
            val checklistItem = menu.findItem(R.id.menu_checklist)
            val undoItem = menu.findItem(R.id.menu_undo)
            val redoItem = menu.findItem(R.id.menu_redo)
            val findInNoteItem = menu.findItem(R.id.menu_find_in_note)
            mChecklistMenuItem = checklistItem
            mInformationMenuItem = infoItem

            val isPreview = isPreviewMode || (mMarkdown != null && mMarkdown!!.visibility == View.VISIBLE)
            val note = mNote

            val isEditable = !isPreview && note != null && !note.isDeleted
            val canUndo = isEditable && mContentEditText?.canUndo == true
            val canRedo = isEditable && mContentEditText?.canRedo == true
            val hideUndoRedoForSyncChip = isSyncStatusChipVisible &&
                !DisplayUtils.isLargeScreen(context) &&
                (!isEditable || (!canUndo && !canRedo))

            if (hideUndoRedoForSyncChip) {
                undoItem?.isVisible = false
                redoItem?.isVisible = false
            } else if (activity is NoteEditorActivity) {
                undoItem?.isVisible = true
                redoItem?.isVisible = true
            }

            // A narrow toolbar has no room for both buttons beside the sync chip's label.
            if (activity is NoteEditorActivity) {
                val isCrowded = isSyncStatusChipVisible &&
                    context.resources.configuration.screenWidthDp < MIN_WIDTH_DP_FOR_CHIP_AND_UNDO_REDO
                val showAsAction = if (isCrowded) MenuItem.SHOW_AS_ACTION_NEVER else MenuItem.SHOW_AS_ACTION_ALWAYS
                undoItem?.setShowAsAction(showAsAction)
                redoItem?.setShowAsAction(showAsAction)
            }

            undoItem?.let {
                it.isEnabled = canUndo
                DrawableUtils.setMenuItemAlpha(it, if (canUndo) 1.0 else 0.3)
            }
            redoItem?.let {
                it.isEnabled = canRedo
                DrawableUtils.setMenuItemAlpha(it, if (canRedo) 1.0 else 0.3)
            }

            if (note != null) {
                findInNoteItem?.isEnabled = isPreview || !isTextTooLongToEdit
                infoItem.isVisible = true
                infoItem.isEnabled = true
                DrawableUtils.setMenuItemAlpha(infoItem, 1.0) // 1.0 is 100% opacity.

                pinItem.isChecked = note.isPinned
                publishItem.isChecked = note.isPublished
                markdownItem.isChecked = note.isMarkdownEnabled
                trashItem.isEnabled = !mIsLoadingNote

                // Disable note-level actions when note is in Trash.
                if (note.isDeleted) {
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
                    checklistItem.isEnabled = !isPreview && !isTextTooLongToEdit
                    DrawableUtils.setMenuItemAlpha(checklistItem, if (checklistItem.isEnabled) 1.0 else 0.3)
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
            } else {
                deleteItem.isVisible = false
                trashItem.isEnabled = false
                checklistItem.isEnabled = !isPreview
                DrawableUtils.setMenuItemAlpha(checklistItem, if (isPreview) 0.3 else 1.0)
            }
        }
    }
    // Keyboard shortcuts call this, shareNote() and showHistory() past the menu, so each refuses what its item does.
    private val isNoteTrashed: Boolean
        get() = mNote?.isDeleted == true

    fun undo() {
        mContentEditText?.onTextContextMenuItem(android.R.id.undo)
    }

    fun redo() {
        mContentEditText?.onTextContextMenuItem(android.R.id.redo)
    }

    fun insertChecklist() {
        if (isNoteTrashed || isTextTooLongToEdit || mMarkdown?.visibility == View.VISIBLE) {
            return
        }

        DrawableUtils.startAnimatedVectorDrawable(mChecklistMenuItem?.icon)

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
        mIsMarkdownDirty = true
        mHasTypedSinceShown = true
        clearSearchMatches()
        refreshMarkdownPreview()

        // Save note (using delay) after toggling a checkbox
        scheduleAutosave()
    }

    /** Saves the editor's text after AUTOSAVE_DELAY_MILLIS. A copy still waiting to be stored is out of date now. */
    @MainThread
    private fun scheduleAutosave() {
        mSaveVersion++
        mAutoSaveHandler?.let { handler ->
            handler.removeCallbacks(mAutoSaveRunnable)
            handler.postDelayed(mAutoSaveRunnable, AUTOSAVE_DELAY_MILLIS)
        }
    }

    // [isTrashing] is what the menu said: the note can have been trashed or restored elsewhere since.
    private fun deleteNote(isTrashing: Boolean) {
        // Flush pending edits before the trash write moves to the IO dispatcher, so the
        // onPause save that follows finish() has nothing left to race it with.
        saveNote()
        NoteUtils.deleteNote(mNote, activity, isTrashing)
        closeEditor()
    }

    private fun closeEditor() {
        val hostActivity = requireActivity()
        if (hostActivity is NoteEditorActivity) {
            hostActivity.close()
        } else {
            hostActivity.finish()
        }
    }

    fun clearMarkdown() {
        mFindViewport?.exit(keepPosition = false)
        mMarkdownRenderJob?.cancel()
        mMarkdownRenderJob = null
        mInFlightMarkdownInput = null
        mLastRenderedMarkdownInput = null
        mIsMarkdownDirty = true
        mMarkdown?.loadDataWithBaseURL("file:///android_asset/", mCss + "", "text/html", "utf-8", null)
    }

    fun hideMarkdown() {
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        mMarkdownRenderJob?.cancel()
        mMarkdownRenderJob = null
        mInFlightMarkdownInput = null
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown != null) {
            mMarkdown!!.visibility = View.INVISIBLE
        } else {
            mError!!.visibility = View.INVISIBLE
        }
        mPreviewScrollOverUpdate = null
        mScrollKeeper?.cancel()
        mTwoPaneFindController?.setPreviewMode(false)
    }

    fun showMarkdown() {
        if (BrowserUtils.isWebViewInstalled(requireContext()) && mMarkdown != null) {
            mMarkdown!!.visibility = View.VISIBLE
            loadMarkdownData()
        } else {
            mError!!.visibility = View.VISIBLE
        }
        mTwoPaneFindController?.setPreviewMode(true)

        Handler(Looper.getMainLooper()).postDelayed(
            mInvalidateOptionsMenuRunnable,
            resources.getInteger(R.integer.time_animation).toLong()
        )
    }

    fun shareNote() {
        if (mNote != null && !isNoteTrashed) {
            mContentEditText?.clearFocus()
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
        if (mIsLoadingNote || isNoteTrashed) {
            return
        }

        if (mNote != null && hasOlderVersions(mNote!!)) {
            mContentEditText?.clearFocus()
            mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
            mHistoryTimeoutHandler?.postDelayed(mHistoryTimeoutRunnable, HISTORY_TIMEOUT)
            showHistorySheet()
        } else {
            activity?.let { Toast.makeText(it, R.string.error_history, Toast.LENGTH_LONG).show() }
        }
    }

    // The open note can predate the sync of its own last save, which the bucket knows about.
    private fun hasOlderVersions(note: Note): Boolean = note.version > 1 || try {
        mNotesBucket.getKeyVersion(note.simperiumKey) > 1
    } catch (exception: GhostMissingException) {
        false
    }

    fun showInfo() {
        mInformationMenuItem?.icon?.let { DrawableUtils.startAnimatedVectorDrawable(it) }
        showInfoFromToolbar()
    }

    fun showInfoFromToolbar() {
        if (mNote != null) {
            mContentEditText?.clearFocus()
            saveNote()
            showInfoSheet()
        }
    }

    private fun setMarkdown(isChecked: Boolean) {
        mIsMarkdownEnabled = isChecked
        if (!isChecked) {
            mIsPreviewEnabled = false
        }
        mIsMarkdownDirty = true
        // Saved first: turning Markdown off on Preview resumes the editor, which reads the note's setting back.
        saveNote(newMarkdownEnabled = isChecked)
        showMarkdownActionOrTabs()

        // Set preference so that next new note will have markdown enabled.
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val editor = prefs.edit()
        editor.putBoolean(PrefUtils.PREF_MARKDOWN_ENABLED, isChecked)
        editor.apply()
    }

    private fun setMarkdownEnabled(enabled: Boolean) {
        mIsMarkdownEnabled = enabled

        if (mIsMarkdownEnabled && isTabletMarkdownVisible()) {
            loadMarkdownData()
        }
    }

    private fun showMarkdownActionOrTabs() {
        val hostActivity = activity

        if (hostActivity is NoteEditorActivity) {
            hostActivity.setMarkdownEnabled(mIsMarkdownEnabled)

            if (mIsMarkdownEnabled && mNoteMarkdownFragment == null) {
                // Get markdown fragment and update content only when preview is visible
                val noteMarkdownFragment = hostActivity.getNoteMarkdownFragment()
                mNoteMarkdownFragment = noteMarkdownFragment
                if (hostActivity.isPreviewTabSelected()) {
                    mIsMarkdownDirty = false
                    noteMarkdownFragment.updateMarkdown(mContentEditText!!.previewTextContent)
                } else {
                    noteMarkdownFragment.markPreviewDirty()
                }
            }
        } else if (hostActivity is NotesActivity) {
            setMarkdownEnabled(mIsMarkdownEnabled)
            if (mIsMarkdownEnabled) {
                hostActivity.invalidateOptionsMenu()
            } else {
                hostActivity.setMarkdownShowing(false)
            }
        }
    }

    private fun isTabletMarkdownVisible(): Boolean = mMarkdown?.visibility == View.VISIBLE

    private fun loadMarkdownData() {
        if (!isAdded || view == null || !isTabletMarkdownVisible()) {
            return
        }
        val markdown = mMarkdown ?: return
        val css = mCss ?: return
        val contentEditText = mContentEditText ?: return
        val sourceText = contentEditText.previewTextContent
        val fontSize = NoteMarkdownFragment.clampFontSize(PrefUtils.getFontSize(requireContext()))
        val input = MarkdownRenderInput(css, sourceText, fontSize)

        if (input == mLastRenderedMarkdownInput && mMarkdownRenderJob?.isActive != true) {
            return
        }
        if (input == mInFlightMarkdownInput && mMarkdownRenderJob?.isActive == true) {
            return
        }

        mMarkdownRenderJob?.cancel()
        mInFlightMarkdownInput = input
        mMarkdownRenderJob = viewLifecycleOwner.lifecycleScope.launch {
            val formattedContent = withContext(markdownDispatcher) {
                NoteMarkdownFragment.getMarkdownFormattedContent(css, sourceText, fontSize)
            }
            if (!isActive || mInFlightMarkdownInput != input) {
                return@launch
            }
            mInFlightMarkdownInput = null
            if (view == null || mMarkdown !== markdown || !isTabletMarkdownVisible()) {
                return@launch
            }
            mLastRenderedMarkdownInput = input
            // A new page starts at full height, and the find run on it anew takes it from there.
            mFindViewport?.exit()
            markdown.loadDataWithBaseURL(null, formattedContent, "text/html", "utf-8", null)
        }
    }

    fun setNote(noteID: String?, matchOffsets: String?) {
        mAutoSaveHandler?.removeCallbacks(mAutoSaveRunnable)
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        cancelLinkifyJob()

        val endedHistoryPreview = isLeavingNoteOfSheets(noteID) && closeSheetsBeforeNoteChange()

        showPlaceholderView(false)
        // The editor's own edits were saved when History opened, and since then it held a revision and maybe an
        // update it never applied. Saving now could write that older copy over the stored note.
        if (!endedHistoryPreview) {
            saveNote()
        }
        setMatchOffsets(matchOffsets)
        mTypingState = mTypingState?.takeIf { it.isFor(noteID) }
        if (mNote != null && mNote?.simperiumKey != noteID) {
            mTwoPaneFindController?.onNoteLeft()
        }
        // A note opened from a note list search shows that search's matches, not those of a query left open.
        if (!matchOffsets.isNullOrBlank()) {
            mTwoPaneFindController?.dropQuery()
        }
        if (mTwoPaneFindController?.isInteractiveQueryActive() != true) {
            if (matchOffsets != null) {
                mTwoPaneFindController?.resetStaticMatchOffsets(matchOffsets, scrollToCurrent = false)
            } else {
                mTwoPaneFindController?.onStaticMatchesCleared()
            }
        }
        loadNote(noteID)
    }

    // The repository also reads a row that has no synced copy. If the open note had one, another device has deleted it
    // and a late save wrote the row again: taking that read would send it as a new note.
    private fun isWrittenAfterDeletion(read: Note): Boolean {
        val held = mNote?.takeIf { it.simperiumKey == read.simperiumKey } ?: return false
        return held.syncedVersion > 0 && read.syncedVersion == 0 && !mNotesBucket.containsKey(read.simperiumKey)
    }

    // Holds the lock so that no save runs between the note and the editor's text.
    private fun updateNote(updatedNote: Note): Unit = synchronized(mSaveLock) {
        if (isWrittenAfterDeletion(updatedNote)) {
            return
        }

        // A change is still being merged, without what was typed since the merge read the editor. finishMerge runs
        // this once it has stored that.
        mMerge?.takeIf { it.note.simperiumKey == updatedNote.simperiumKey }?.let {
            it.isUpdateWaiting = true
            return
        }

        // finishMerge can have saved since the update was read.
        val note = if (mHasStoredMerge) {
            try {
                mNotesBucket.getNewestOf(updatedNote)
            } catch (exception: BucketObjectMissingException) {
                updatedNote
            }
        } else {
            updatedNote
        }

        if (areEditsKeptElsewhere() && !isHistoryPreviewActive()) {
            // The update doesn't have the editor's edits: keep the newest ones before it replaces them.
            keepEditsChangedElsewhere(note, mContentEditText!!.plainTextContent, mIsMarkdownEnabled)
            return
        }

        mNote = note

        if (isHistoryPreviewActive()) {
            // The editor shows a history revision, which must not be saved as the note. The sheet takes the
            // update as its newest version, and the editor gets it when the sheet closes without a restore.
            mHasRemoteUpdateDuringHistory = true
            findHistoryBottomSheet()?.onNoteUpdated(note)
            return
        }

        val typed = mContentEditText!!.plainTextContent
        val hasUnsavedTyping = mSyncedEditorContent != null && typed != mSyncedEditorContent
        if (hasUnsavedTyping) {
            val content = editorTextOn(note.content, typed)
            if (content == null) {
                keepEditsChangedElsewhere(note, typed, mIsMarkdownEnabled)
                return
            }

            note.content = content
        }

        // A stopped editor with nothing typed has nothing to save, and a later change can be stored by now.
        refreshContent(true, saveUpdate = hasUnsavedTyping || !mIsStopped)
    }

    /**
     * The editor's text as it goes on top of [newest]: all of it if the note is as the editor last knew it, otherwise
     * what was typed since goes on top of the changes. Returns null if that doesn't fit.
     */
    private fun editorTextOn(newest: String, editorContent: String): String? {
        val base = mSyncedEditorContent
        return when {
            base == null -> editorContent
            // Nothing typed: the editor's form of the text, e.g. of a checkbox, mustn't replace the note's.
            editorContent == base -> newest
            newest == mSyncedStoredContent -> editorContent
            else -> carryEdits(base, editorContent, newest)
        }
    }

    // A sheet that went without telling the editor, e.g. one its host dismissed, no longer holds the preview.
    internal fun isHistoryPreviewActive(): Boolean = mIsHistoryPreviewActive && findHistoryBottomSheet()?.isAdded == true

    // Shows the stored note after a remote update was held back while the history sheet was showing, or while the
    // editor's edits are in a new note. Returns false if there was neither.
    private fun refreshRemoteUpdateHeldDuringHistory(): Boolean {
        if (!mHasRemoteUpdateDuringHistory && !areEditsKeptElsewhere()) {
            return false
        }

        mHasRemoteUpdateDuringHistory = false
        // The pane moved to the placeholder: there is no note left to show.
        val note = mNote ?: return true

        // Simperium stored the update before reporting it, and the note may have been saved again since, e.g. by
        // another editor. Show the newest save and save nothing, so the held copy cannot overwrite newer content.
        try {
            mNote = mNotesBucket.getNewestOf(note)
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
            val hadTyped = mHasTypedSinceShown
            showInEditor(note.content)
            mScrollBeforeHistory?.let { mRootView?.post { setScroll(it) } }
            // An editor rebuilt under the sheet has only recorded the revision as its text. Left like that, the
            // note would pass for a local edit, and the next save could write it over newer stored text.
            recordSyncedContent(contentEditText.plainTextContent, note.content)
            mHasTypedSinceShown = hadTyped
            markLinksDirty()
        }
        mScrollBeforeHistory = null
        mIsMarkdownDirty = true
        updateMarkdownView()
    }

    // An editor that was rebuilt has no note yet. Its sheets were rebuilt too, and stay for the note they are about.
    private fun isLeavingNoteOfSheets(nextNoteKey: String?): Boolean =
        listOfNotNull(
            mNote?.simperiumKey,
            mShareSheetNoteKey,
            historyViewModel?.noteKey,
            findInfoBottomSheet()?.shownNoteKey,
        ).any { it != nextNoteKey }

    /**
     * Closes the history, share and info sheets before the pane shows another note or none. Each sheet was opened
     * for the note the pane showed then, and must not describe, restore into, publish or share a different one.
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
        findInfoBottomSheet()?.takeIf { it.isAdded }?.dismissAllowingStateLoss()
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

    fun isShowingNote(): Boolean = mNote != null && !isPlaceholderVisible()

    private fun endListPick() {
        (activity as? NotesActivity)?.endListPick()
    }

    // True while the user is typing in this editor: its content or tag field has the focus.
    fun isEditing(): Boolean {
        if (!isShowingNote()) {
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
        leaveRemovedNote(isDeletedForGood = false)
    }

    private fun leaveRemovedNote(isDeletedForGood: Boolean) {
        val note = mNote ?: return
        mAutoSaveHandler?.removeCallbacks(mAutoSaveRunnable)
        val endedHistoryPreview = closeSheetsBeforeNoteChange()

        // A delete made here can still be on its way to the store.
        val isStillStored = !isDeletedForGood && try {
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
            if (areEditsKeptElsewhere()) {
                storeKeptEdits(note, content, mIsMarkdownEnabled)
            } else {
                mNotesBucket.saveAsNewNote(note, content)
            }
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
        endHistoryPreview()
        historyBottomSheet.dismissAllowingStateLoss()
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        stopReloadingHistory()
    }

    // This editor goes and the activity stays. Nothing would answer a sheet left open over the next screen.
    private fun dismissSheetsWithoutEditor() {
        listOf(HistoryBottomSheetDialog.TAG, InfoBottomSheetDialog.TAG, ShareBottomSheetDialog.TAG).forEach { tag ->
            (parentFragmentManager.findFragmentByTag(tag) as? BottomSheetDialogBase)?.dismissAllowingStateLoss()
        }
    }

    /** Whether the note's text is too long to lay out, so that only its start shows and it can't be edited. */
    internal val isTextTooLongToEdit: Boolean
        get() = mContentEditText?.heldText != null

    // A text too long to lay out is only held by the editor. Its start shows instead, under ways to get all of it.
    private fun showInEditor(content: String) {
        val contentEditText = mContentEditText!!
        val hadFocus = contentEditText.hasFocus()
        contentEditText.setNoteText(content)
        val heldText = contentEditText.heldText
        // What the screen shows now, which is all that decides what has to change.
        val wasHeld = mLongLineNote?.visibility == View.VISIBLE
        if (heldText == null && !wasHeld) {
            return
        }

        val root = mRootView!!
        val textVisibility = if (heldText == null) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.note_content_scroll).visibility = textVisibility
        // requestFocus() doesn't look at a parent's visibility: only its own keeps the editor from taking the focus.
        contentEditText.visibility = textVisibility
        if (heldText == null) {
            mLongLineNote?.visibility = View.GONE
        } else {
            if (hadFocus) {
                DisplayUtils.hideKeyboard(root)
            }
            val longLineNote = mLongLineNote
                ?: (root.findViewById<ViewStub>(R.id.stub_long_line).inflate() as ComposeView).also { mLongLineNote = it }
            longLineNote.visibility = View.VISIBLE
            showStartOfHeldText(longLineNote, heldText)
        }

        if (wasHeld != (heldText != null)) {
            activity?.invalidateOptionsMenu()
            notifyEditorContentChangedForFind()
        }
    }

    // What the notice offers is as the note was when it was shown, and it can have been trashed or restored since.
    private fun refreshLongLineNotice() {
        val heldText = mContentEditText?.heldText ?: return
        mLongLineNote?.let { showStartOfHeldText(it, heldText) }
    }

    private fun showStartOfHeldText(longLineNote: ComposeView, heldText: String) {
        val start = LongLines.startOf(heldText)
        val canShare = !isNoteTrashed
        longLineNote.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        longLineNote.setContent {
            SimplenoteTheme {
                LongLineNote(start, onCopy = ::copyHeldText, onShare = if (canShare) ::shareNote else null)
            }
        }
    }

    private fun copyHeldText() {
        val heldText = mContentEditText?.heldText ?: return
        val anchorView = snackbarAnchorView() ?: return
        // The clipboard goes through another process, which has a limit on what it takes at once.
        if (BrowserUtils.copyToClipboard(requireContext(), heldText)) {
            HapticFeedbackUtils.performConfirm(anchorView)
            Snackbar.make(anchorView, R.string.note_copied, Snackbar.LENGTH_SHORT).show()
        } else {
            HapticFeedbackUtils.performReject(anchorView)
            Snackbar.make(anchorView, R.string.note_copy_too_large, Snackbar.LENGTH_LONG).show()
        }
    }

    // Holds the lock so that a save in the background is either before the new text or sees that its copy is older.
    private fun refreshContent(isNoteUpdate: Boolean, saveUpdate: Boolean = true): Unit = synchronized(mSaveLock) {
        if (mNote != null) {
            mIsMarkdownDirty = true
            // For leaveRemovedNote: a change from elsewhere doesn't undo that the user typed in this note, unless a
            // new note already has that text.
            val keepsTyping = isNoteUpdate && mHasTypedSinceShown && !areEditsKeptElsewhere()
            val contentEditText = mContentEditText!!
            val shownBefore = contentEditText.text.toString()
            val cursorBefore = contentEditText.selectionEnd
            val displayContent = if (!isNoteUpdate && mIsHistoryPreviewActive && isHistoryOfOpenNote()) {
                historyViewModel?.currentPreviewContent() ?: mNote!!.content
            } else {
                mNote!!.content
            }
            clearSearchMatchLocationCache()
            val keptScroll = if (isNoteUpdate) mScrollBeforeHistory ?: mScrollView?.scrollY else null
            mPreviewScrollOverUpdate = keptScroll?.takeIf { isTabletMarkdownVisible() }
            showInEditor(displayContent)
            markLinksDirty()
            // Set the scroll position after the note's content has been rendered
            mRootView!!.post { setScroll(keptScroll) }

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
                if (DisplayUtils.isTwoPane(requireContext())) {
                    (activity as? NotesActivity)?.setCurrentNote(mNote)
                }

                // Update overflow popup menu.
                requireActivity().invalidateOptionsMenu()
                findInfoBottomSheet()?.update(mNote!!)
            }

            afterTextChanged(contentEditText.text)
            contentEditText.processChecklistsOutsideUndoHistory()
            // After the checkboxes are shown, so that both texts have each as one character. Also without the focus,
            // which the find bar can hold and then give back.
            if (isNoteUpdate) {
                val cursor = newCursorLocation(contentEditText.text.toString(), shownBefore, cursorBefore)
                contentEditText.setSelection(cursor.coerceIn(0, contentEditText.length()))
            }
            recordSyncedContent(contentEditText.plainTextContent, mNote!!.content)
            mKeptEditsKey = null
            if (isNoteUpdate) {
                showTagsKeepingTypedTag(mNote!!)
            } else {
                viewModel!!.update(mNote!!)
            }
            mHasTypedSinceShown = keepsTyping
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
        if (mNote == null || !isAdded || TextUtils.isEmpty(tag)) {
            return
        }

        changeTags { viewModel!!.addTag(tag!!, it) }
    }

    // Holds the lock from reading the note until it is saved whole, so that no autosave stores newer text in between.
    private fun changeTags(change: (Note) -> Unit): Unit = synchronized(mSaveLock) {
        val note = mNote ?: return
        change(readSettingsChangedElsewhere(note))
    }

    override fun beforeTextChanged(charSequence: CharSequence, i: Int, i2: Int, i3: Int) {
        // Unused
    }

    override fun afterTextChanged(editable: Editable) {
        if (mIsUpdatingHistoryPreview) {
            return
        }
        mChecklistTyping?.afterTextChanged(editable)
        setTitleSpan(editable)
    }

    override fun onTextChanged(charSequence: CharSequence, start: Int, before: Int, count: Int) {
        if (mIsUpdatingHistoryPreview) {
            return
        }
        mIsMarkdownDirty = true
        mHasTypedSinceShown = true
        markLinksDirty()
        // Without the focus it is the editor that changes its text.
        if (mContentEditText?.hasFocus() == true) {
            endListPick()
        }

        // When text changes, start timer that will fire after AUTOSAVE_DELAY_MILLIS passes
        scheduleAutosave()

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
        } else {
            clearSearchMatchLocationCache()
        }

        if (isInteractiveFindActive()) {
            notifyEditorContentChangedForFind()
            return
        }

        (activity as? NoteEditorActivity)?.onSearchMatchesCleared()
        mTwoPaneFindController?.onStaticMatchesCleared()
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
        val copy = copyForSave()
        var isStoredTextChanged = false
        mNoteEditorStreams!!.saveNote({ isStoredTextChanged = copy != null && storeCopy(copy) }) {
            val hostActivity = activity
            if (hostActivity != null && !hostActivity.isFinishing) {
                // A note opened from a new search since then has its own matches.
                if (isStoredTextChanged && mMatchOffsets === copy?.matchOffsets) {
                    clearSearchMatches()
                }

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
            // While the read still counts, so that this is saved as during one.
            saveTypedWhileReading()
            cancelNoteRead()
            val endedHistoryPreview = closeSheetsBeforeNoteChange()
            // As in setNote: the pane may leave the note before the autosave of what changed in it. A checkbox changes
            // at once, and is only reported later.
            if (!endedHistoryPreview && mContentEditText!!.plainTextContent != mSyncedEditorContent) {
                saveNote()
            }
            mNote = null
            mTypingState = null
            showInEditor("")
            cancelLinkifyJob()
            mTwoPaneFindController?.close(returnFocusToEditor = false)
        }

        showPlaceholderView(isVisible)
    }

    // The placeholder only covers the note's fields. In the pane, which stays up without a note, they must not keep or
    // take the focus: what is typed into them then is stored nowhere.
    private fun showPlaceholderView(isShown: Boolean) {
        mPlaceholderView?.visibility = if (isShown) View.VISIBLE else View.GONE

        val editor = mRootView as ViewGroup? ?: return
        val isBlockingFields = isShown && activity is NotesActivity
        editor.descendantFocusability =
            if (isBlockingFields) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS

        if (isBlockingFields && editor.hasFocus()) {
            DisplayUtils.hideKeyboard(mContentEditText)
            editor.clearFocus()
        }
    }

    override fun onFocusChange(v: View, hasFocus: Boolean) {
        if (!hasFocus) {
            // When the tag field looses focus, if it is not empty, the tag is added. The trim matches
            // java.lang.String.trim(), which strips every character up to U+0020.
            val tag = mTagInput!!.text.toString().trim { it <= ' ' }
            if (tag.isNotEmpty()) {
                changeTags { viewModel!!.addTag(tag, it) }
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

        ViewCompat.setOnApplyWindowInsetsListener(mRootView!!) { _, windowInsets ->
            onKeyboardVisibilityReported(windowInsets.isVisible(WindowInsetsCompat.Type.ime()))
            windowInsets
        }
    }

    /** The insets tell the editor itself, except as a pane: NotesActivity's drawer keeps them from its content. */
    internal fun onKeyboardVisibilityReported(isKeyboardVisible: Boolean) {
        val contentEditText = mContentEditText ?: return
        if (isKeyboardVisible == mIsKeyboardVisible) {
            return
        }

        mIsKeyboardVisible = isKeyboardVisible
        mKeyboardState.onKeyboardVisibilityChanged(isKeyboardVisible, isResumed, contentEditText.hasWindowFocus())
        mKeyboardCommitHandler.removeCallbacks(mKeyboardCommitRunnable)
        if (mKeyboardState.hasPendingDismissal) {
            mKeyboardCommitHandler.postDelayed(mKeyboardCommitRunnable, 300)
        }
        hideToolbarForLandscapeEditing()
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

    /**
     * Share bottom sheet callbacks
     */

    private fun registerSheetResultListeners() {
        parentFragmentManager.setFragmentResultListener(ShareBottomSheetDialog.REQUEST_KEY, this) { _, bundle ->
            when (bundle.getString(ShareBottomSheetDialog.RESULT_ACTION)) {
                ShareBottomSheetDialog.ACTION_COPY_LINK ->
                    onShareCopyLinkClicked(bundle.getBoolean(ShareBottomSheetDialog.RESULT_COPIED))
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
                val isDragging = bundle.getBoolean(HistoryBottomSheetDialog.RESULT_IS_DRAGGING, false)
                bundle.getString(HistoryBottomSheetDialog.RESULT_CONTENT)?.let { content ->
                    onHistoryUpdateNote(content, isDragging)
                }
            }
        }
        parentFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_PREVIEW_SETTLED,
            this,
        ) { _, _ ->
            if (isHistoryPreviewActive() && isHistoryOfOpenNote()) {
                onHistoryPreviewSettled()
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

    private fun updateSheets() {
        val note = mNote ?: return
        findInfoBottomSheet()?.update(note)

        if (mShareSheetNoteKey == note.simperiumKey) {
            findShareBottomSheet()?.updatePublishedState(note.isPublished, note.publishedUrl)
        }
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

    fun onWordPressPostClicked() {
        dismissBottomSheet(findShareBottomSheet())

        if (!isShareSheetForOpenNote()) {
            return
        }

        if (!isAdded) return
        if (isOpenWithoutPasscode()) {
            (activity as? NoteEditorActivity)?.askForPasscodeIfResumedWithoutIt()
            return
        }
        val manager = parentFragmentManager

        val ft = manager.beginTransaction()
        val prev = manager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG)
        if (prev != null) {
            ft.remove(prev)
        }
        ft.addToBackStack(null)

        val noteKey = mNote?.simperiumKey
        if (noteKey.isNullOrEmpty()) {
            return
        }

        // Create and show the dialog.
        val wpDialogFragment = WordPressDialogFragment.newInstance(noteKey)
        wpDialogFragment.show(ft, WordPressDialogFragment.DIALOG_TAG)
    }

    fun onShareCollaborateClicked() {
        dismissBottomSheet(findShareBottomSheet())

        if (isShareSheetForOpenNote()) {
            navigateToCollaborators()
        }
    }

    fun onShareCopyLinkClicked(copied: Boolean) {
        if (!isAdded) {
            return
        }
        val anchorView = snackbarAnchorView() ?: return
        val messageRes = if (copied) R.string.link_copied else R.string.link_copied_failure
        Snackbar.make(anchorView, messageRes, Snackbar.LENGTH_SHORT).show()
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
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        // Clear the preview only once the editor shows the note again: until then a sync must not take the revision.
        // A sheet the editor already closed, e.g. before it moved to another note, has no preview to leave.
        if (mIsHistoryPreviewActive) {
            showNoteAfterHistory()
        }
        endHistoryPreview()
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        dismissBottomSheet(findHistoryBottomSheet())
    }

    fun onHistoryRestoreClicked() {
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        if (mIsHistoryPreviewActive && !isHistoryOfOpenNote()) {
            // Close the sheet as Cancel does, so that the revision is not saved into another note.
            onHistoryCancelClicked()
            return
        }

        // The revision belongs to the note the sheet opened for. Once the editor closed the preview, e.g. to show
        // another note, it holds that other note, and saving it would write the revision there.
        val isRevisionShown = mIsHistoryPreviewActive
        mScrollBeforeHistory = null
        endHistoryPreview()
        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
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
            // Saved first: leaving Preview resumes the editor, which would see an unsaved change that it missed.
            saveNote()
            showMarkdownActionOrTabs()
            requireActivity().invalidateOptionsMenu()
        }

        mIsMarkdownDirty = true
        updateMarkdownView()
        // For leaveRemovedNote: the restored text may not reach other devices before the note is deleted on one.
        mHasTypedSinceShown = true
        saveAndSyncNote()
    }

    fun onHistoryDismissed() {
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        // The dialog reports its dismissal later. When the editor closed the preview itself, it already shows the
        // note again, and may have moved to another note or the placeholder since.
        if (mIsHistoryPreviewActive && historyViewModel?.didTapButton != true) {
            showNoteAfterHistory()
        }

        endHistoryPreview()

        dismissBottomSheet(findHistoryBottomSheet())

        mHistoryTimeoutHandler?.removeCallbacks(mHistoryTimeoutRunnable)
        stopReloadingHistory()
    }

    // What the editor shows now is the note's again, which an open find bar has to hear of.
    private fun endHistoryPreview() {
        mIsHistoryPreviewActive = false
        notifyEditorContentChangedForFind()
    }

    fun onHistoryUpdateNote(content: String, isDragging: Boolean = false) {
        // A shorter revision clamps the scroll. Zero can also be an editor just rebuilt, which is left to its load.
        if (mScrollBeforeHistory == null) {
            mScrollBeforeHistory = mScrollView?.scrollY?.takeIf { it > 0 }
        }
        // Looking at a revision isn't typing: suppress TextWatcher side effects and keep title styling.
        mIsUpdatingHistoryPreview = true
        try {
            showInEditor(content)
            mContentEditText?.processChecklistsOutsideUndoHistory()
        } finally {
            mIsUpdatingHistoryPreview = false
        }
        setTitleSpan(mContentEditText?.text)
        mIsMarkdownDirty = true
        if (isDragging) {
            deferHistoryMarkdownUpdate()
        } else {
            mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
            updateMarkdownView()
        }
        markLinksDirty()
        notifyEditorContentChangedForFind()
    }

    private fun deferHistoryMarkdownUpdate() {
        if (!mIsMarkdownEnabled) {
            return
        }
        mMarkdownRenderJob?.cancel()
        mMarkdownRenderJob = null
        mInFlightMarkdownInput = null
        mNoteMarkdownFragment?.markPreviewDirty(cancelInFlight = true)
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        mHistoryMarkdownHandler.postDelayed(mHistoryMarkdownRunnable, HISTORY_MARKDOWN_COALESCE_DELAY_MS)
    }

    private fun onHistoryPreviewSettled() {
        mHistoryMarkdownHandler.removeCallbacks(mHistoryMarkdownRunnable)
        updateMarkdownView()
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

    /**
     * The editor's text and what goes with it, read on the main thread. The live text can change while it is read
     * anywhere else, which crashes the read or returns text the editor never held. [isMarkdownEnabled] is what the
     * editor shows, which is out of date once another editor of the same note changes the setting, so a save keeps the
     * note's setting unless [newMarkdownEnabled] has the one the user just chose here.
     */
    private class SaveCopy(
        val version: Int,
        val noteKey: String,
        val content: String,
        val isMarkdownEnabled: Boolean,
        val newMarkdownEnabled: Boolean?,
        val matchOffsets: String?,
    )

    /** Copies the editor for a save, or returns null if it holds nothing to save. Earlier copies are out of date. */
    @MainThread
    private fun copyForSave(newMarkdownEnabled: Boolean? = null): SaveCopy? =
        if (mIsLoadingNote) null else copyShownNote(newMarkdownEnabled)

    // The note the fields show, also while another one is read.
    @MainThread
    private fun copyShownNote(newMarkdownEnabled: Boolean?): SaveCopy? {
        val note = mNote
        val contentEditText = mContentEditText

        if (note == null || !::mNotesBucket.isInitialized || contentEditText == null || isHistoryPreviewActive()) {
            return null
        }

        mSaveVersion++
        return SaveCopy(
            mSaveVersion,
            note.simperiumKey,
            contentEditText.plainTextContent,
            mIsMarkdownEnabled,
            newMarkdownEnabled,
            mMatchOffsets,
        )
    }

    // NoteSaves too, so that a pin or the trash from the list can't land between this save's read and its store.
    private inline fun <T> holdingSaveLocks(save: () -> T): T = synchronized(mSaveLock) { synchronized(NoteSaves, save) }

    @MainThread
    private fun saveNote() {
        saveNote(newMarkdownEnabled = null)
    }

    @MainThread
    private fun saveNote(newMarkdownEnabled: Boolean?) {
        val copy = copyForSave(newMarkdownEnabled) ?: return

        if (storeCopy(copy)) {
            clearSearchMatches()
        }
    }

    /**
     * Stores [copy] unless the editor has moved on since: a newer copy, text or note is saved by itself. Runs on the
     * main thread or in the background, so it touches no views. Returns whether it changed the note's stored text.
     */
    private fun storeCopy(copy: SaveCopy): Boolean = holdingSaveLocks {
        val held = mNote
        if (copy.version != mSaveVersion || held == null || copy.noteKey != held.simperiumKey) {
            return false
        }

        try {
            val note: Note = mNotesBucket.getNewestOf(held)
            mNote = note
            // A note with Markdown off can still carry the Preview tag. Dropping it on leaving would count as an edit.
            mIsPreviewEnabled = note.isPreviewEnabled && copy.newMarkdownEnabled != false

            val editorContent = copy.content
            // While a change is being merged, the text it was given counts as saved, and as the note's until the
            // bucket has stored the merged one.
            val merge = mMerge?.takeIf { it.note.simperiumKey == copy.noteKey }
            val base = merge?.savedText ?: mSyncedEditorContent
            val theirs = if (merge != null && note.content in merge.unsavedContents) merge.content else note.content
            val hasLocalEdits = editorContent != base
            val changedElsewhere = theirs != mSyncedStoredContent
            // The editor doesn't show what was merged with its text: only what it typed since goes on top.
            val isEditorBehind = mSyncedStoredContent == null && base != null

            // An editor that hears of changes got this one merged with its text. One that was away may have missed it,
            // and one that reads another note shows nothing more, so it has only what a merge took in.
            val hearsOfChanges =
                mNoteEditorStreams!!.isCollectingChanges && !mIsCheckingStoredNote && !mIsLoadingNote
            val carriesOnTop = isEditorBehind && (hearsOfChanges || mIsLoadingNote)
            val overwritesMissedChange = merge == null && !carriesOnTop &&
                changedElsewhere && hasLocalEdits && editorContent != note.content && !hearsOfChanges

            // With no local edits, text that differs from a note changed elsewhere is out of date: keep the stored
            // content, which the editor shows when it next refreshes.
            val isEditorOutOfDate = merge == null && changedElsewhere && !hasLocalEdits
            val content = when {
                merge != null -> carryEdits(merge.savedText, editorContent, theirs)
                isEditorOutOfDate -> note.content
                carriesOnTop -> carryEdits(base, editorContent, note.content)
                else -> editorContent
            }

            if (areEditsKeptElsewhere() || overwritesMissedChange || content == null) {
                keepEditsChangedElsewhere(note, editorContent, copy.isMarkdownEnabled)
                return false
            }
            val isTextChanged = note.content != content
            val isMarkdownEnabled = copy.newMarkdownEnabled ?: note.isMarkdownEnabled

            if (note.hasChanges(content, note.isPinned, isMarkdownEnabled, mIsPreviewEnabled)) {
                note.content = content
                note.modificationDate = Calendar.getInstance()
                note.isMarkdownEnabled = isMarkdownEnabled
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
                merge?.savedText = editorContent
                merge?.unsavedContents = emptySet()
                recordSyncedContent(editorContent, content.takeIf { it == editorContent })
            }

            isTextChanged
        } catch (exception: BucketObjectMissingException) {
            exception.printStackTrace()
            // Deleted for good elsewhere. While another note is read nothing else keeps what was typed in this one.
            val note = mNote
            if (mIsLoadingNote && note != null && mNotesBucket.resetCount == mResetCountAtLoad) {
                storeKeptEdits(note, copy.content, copy.isMarkdownEnabled)
            }
            false
        }
    }

    /**
     * Both the editor and the stored note changed while the editor heard of no changes, e.g. typing in a paused
     * multi-window editor after another device edited the note. Neither side may overwrite the other: the stored
     * note stays, the editor's text becomes a new note with the same tags, and the editor shows the stored note.
     * Until it has, every save of the editor comes here. Runs on the main thread or the save's background thread.
     */
    private fun keepEditsChangedElsewhere(
        storedNote: Note,
        editorContent: String,
        isMarkdownEnabled: Boolean,
        keptContent: String = editorContent,
    ) {
        synchronized(mSaveLock) {
            mNote = storedNote
            storeKeptEdits(storedNote, editorContent, isMarkdownEnabled, keptContent)
        }

        Handler(Looper.getMainLooper()).post { showStoredNoteAfterKeptEdits(editorContent) }
    }

    private fun areEditsKeptElsewhere(): Boolean = synchronized(mSaveLock) { mKeptEditsKey != null }

    /**
     * Stores the editor's edits of [openNote], its text and Markdown setting, in the new note they already have, or in
     * one it makes. Does nothing if that note has them, or if it is gone and there are no newer ones. Needs mSaveLock.
     */
    private fun storeKeptEdits(
        openNote: Note,
        editorContent: String,
        isMarkdownEnabled: Boolean,
        keptContent: String = editorContent,
    ) {
        val keptNote = findKeptEdits()
        val isMarkdownKept = keptNote == null || keptNote.isMarkdownEnabled == isMarkdownEnabled
        if (mKeptEditsKey != null && editorContent == mSyncedEditorContent && isMarkdownKept) {
            return
        }

        val now = Calendar.getInstance()
        val note = keptNote ?: mNotesBucket.newObject().apply {
            creationDate = now
            tags = openNote.tags
        }
        note.content = keptContent
        note.modificationDate = now
        note.isMarkdownEnabled = isMarkdownEnabled
        note.save()
        mKeptEditsKey = note.simperiumKey
        mSaveCount++
        recordSyncedContent(editorContent, mSyncedStoredContent)
    }

    // Null once the new note was deleted, or has text that this editor didn't put there.
    private fun findKeptEdits(): Note? = mKeptEditsKey?.let { key ->
        try {
            // It never was without a synced copy, unless another device deleted it and a late save wrote its row.
            mNotesBucket.getNewest(key)
                .takeIf { it.content == mSyncedEditorContent && !it.isDeleted && !it.isWithoutSyncedCopy }
        } catch (exception: BucketObjectMissingException) {
            null
        }
    }

    private fun showStoredNoteAfterKeptEdits(keptContent: String): Unit = synchronized(mSaveLock) {
        // An open History preview shows the stored note when it closes.
        if (!isAdded || mKeptEditsKey == null || isHistoryPreviewActive()) {
            return
        }

        // Text typed since then is only in the editor. Its autosave keeps it too, and comes here again.
        if (mContentEditText?.plainTextContent != keptContent) {
            return
        }

        refreshContent(isNoteUpdate = true, saveUpdate = false)
        Toast.makeText(requireContext(), R.string.note_edits_saved_as_new_note, Toast.LENGTH_LONG).show()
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
            // The flag is saved with the whole note, which has to have the editor's text by then.
            saveNote()

            // reset publish status in 20 seconds if we don't hear back from Simperium. Armed
            // before the write launches so the onPause disarm and the remote-confirm cancel
            // always run after the arm, as they did around the legacy synchronous save.
            val wasPublished = isTaggedPublished(mNote!!)
            mPublishRestoreValue = wasPublished.takeIf { it != isPublished }
            // Only the latest request's timeout runs.
            mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)
            mPublishTimeoutHandler?.postDelayed(mPublishTimeoutRunnable, PUBLISH_TIMEOUT)
            mPublishNoteKey = mNote!!.simperiumKey

            mNoteEditorStreams!!.setPublished(mNote!!.simperiumKey, isPublished) { refreshed ->
                // The pane may show another note by the time the publish is stored.
                if (refreshed != null && refreshed.simperiumKey == mNote?.simperiumKey) {
                    mNote = refreshed

                    // An unchanged note is not sent, so no confirmation comes for a state it already has.
                    if (wasPublished == isPublished && refreshed.isPublished == isPublished) {
                        mPublishTimeoutHandler?.removeCallbacks(mPublishTimeoutRunnable)
                        // Undo would take back something this request did not do.
                        mHideActionOnSuccess = true
                        updatePublishedState(true)
                    }
                }
            }

            AnalyticsTracker.track(
                if (isPublished) EDITOR_NOTE_PUBLISHED else EDITOR_NOTE_UNPUBLISHED,
                CATEGORY_NOTE,
                "publish_note_button"
            )
        }
    }

    // The menu and the share sheet may be behind the stored note, e.g. after a change made on another device.
    private fun isTaggedPublished(note: Note): Boolean {
        val newest = try {
            mNotesBucket.getNewest(note.simperiumKey)
        } catch (exception: BucketObjectMissingException) {
            note
        }

        return newest.hasSystemTag(Note.PUBLISHED_TAG)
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

        val anchorView = snackbarAnchorView()
        val resultSnackbar = anchorView?.let { anchor ->
            if (isSuccess && isAdded) {
                if (note.isPublished) {
                    if (mHideActionOnSuccess) {
                        Snackbar.make(anchor, R.string.publish_successful, Snackbar.LENGTH_LONG)
                    } else {
                        Snackbar.make(anchor, R.string.publish_successful, Snackbar.LENGTH_LONG)
                            .setAction(R.string.undo) { actOnPublishedNote(publishNoteKey) { unpublishNote() } }
                    }
                } else {
                    if (mHideActionOnSuccess) {
                        Snackbar.make(anchor, R.string.unpublish_successful, Snackbar.LENGTH_LONG)
                    } else {
                        Snackbar.make(anchor, R.string.unpublish_successful, Snackbar.LENGTH_LONG)
                            .setAction(R.string.undo) { actOnPublishedNote(publishNoteKey) { publishNote() } }
                    }
                }
            } else {
                if (note.isPublished) {
                    Snackbar.make(anchor, R.string.unpublish_error, Snackbar.LENGTH_LONG)
                        .setAction(R.string.retry) { actOnPublishedNote(publishNoteKey) { unpublishNote() } }
                } else {
                    Snackbar.make(anchor, R.string.publish_error, Snackbar.LENGTH_LONG)
                        .setAction(R.string.retry) { actOnPublishedNote(publishNoteKey) { publishNote() } }
                }
            }
        }
        mPublishResultSnackbar = resultSnackbar
        resultSnackbar?.show()

        mHideActionOnSuccess = false
        requireActivity().invalidateOptionsMenu()
    }

    private fun copyPublishedLink() {
        if (!isAdded) {
            return
        }
        val anchorView = snackbarAnchorView() ?: return
        // Unpublished while the menu was open: there is no link, and the clipboard is left alone.
        val url = mNote?.publishedUrl?.takeIf { it.isNotEmpty() } ?: return
        if (BrowserUtils.copyToClipboard(requireContext(), url)) {
            HapticFeedbackUtils.performConfirm(anchorView)
            Snackbar.make(anchorView, R.string.link_copied, Snackbar.LENGTH_SHORT).show()
        } else {
            HapticFeedbackUtils.performReject(anchorView)
            Snackbar.make(anchorView, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show()
        }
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
            snackbarAnchorView()?.let { anchorView ->
                val publishingSnackbar = Snackbar.make(anchorView, R.string.publishing, Snackbar.LENGTH_INDEFINITE)
                mPublishingSnackbar = publishingSnackbar
                publishingSnackbar.show()
            }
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
            snackbarAnchorView()?.let { anchorView ->
                val publishingSnackbar = Snackbar.make(anchorView, R.string.unpublishing, Snackbar.LENGTH_INDEFINITE)
                mPublishingSnackbar = publishingSnackbar
                publishingSnackbar.show()
            }
        }

        setPublishedNote(false)
    }

    private fun showShare(text: String?) {
        val intent = ShareCompat.IntentBuilder(requireActivity()).setType("text/plain")
        // An Intent to share can carry its text twice and holds about a megabyte, so such a note goes as a file.
        if (text != null && LongLines.isTooLongToLayOut(text)) {
            try {
                intent.setStream(SharedNoteFile.write(requireContext(), text))
            } catch (exception: IOException) {
                Toast.makeText(requireContext(), R.string.note_share_failed, Toast.LENGTH_LONG).show()
                return
            }
        } else {
            intent.setText(text)
        }
        startActivity(intent.createChooserIntent())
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
            // Restore writes to the stored note, so the editor shows that note first.
            mContentEditText?.let { showStoredNoteAfterKeptEdits(it.plainTextContent) }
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

        if (!mIsReloadingHistory || note == null || mIsLoadingNote || !canReloadHistory()) {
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

    // Behind the Preview tab the editor gets no further than onStart(), and its History sheet still needs it.
    private fun canReloadHistory(): Boolean = isResumed || (!mIsStopped && isBehindPreviewTab())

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
            } else if (canReloadHistory()) {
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
        updateSheets()
        updatePublishedState(true)
    }

    override fun onNoteSaved(note: Note) {
        // Behind the Preview tab a paused editor is still needed, until it is stopped and its saves are stored.
        val isDoneHearing = if (isBehindPreviewTab()) {
            mIsStopped && mNotesBucket.getUnstored(note.simperiumKey) == null
        } else {
            mIsPaused
        }
        if (isDoneHearing) {
            stopHearingOfChanges()
        }

        AppLog.add(
            Type.SYNC,
            "Saved note callback in NoteEditorFragment (ID: " + note.simperiumKey +
                " / Title: " + note.title +
                " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                " / Words: " + NoteUtils.getWordCount(note.content) + ")"
        )
    }

    /**
     * Simperium is about to merge a change from another device into [note], on a thread of its own, and waits here for
     * the main thread to read the editor's text. The main thread never waits for that thread.
     * That thread goes on after a logout too, and BackgroundWrites discards what it then stores.
     */
    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        val openNote = getNote() ?: return
        // The !! keeps the NullPointerException the Java String.equals() call threw on a missing key.
        if (openNote.simperiumKey!! != note!!.simperiumKey) {
            return
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            addEditorTextTo(note)
        } else {
            val storedProperties = JSONObject(note.diffableValue.toString())
            val ghost = note.syncedGhost
            note.isMerged = false
            runOnMainAndWait {
                synchronized(mSaveLock) {
                    val unstored = if (::mNotesBucket.isInitialized) {
                        mNotesBucket.getUnstored(note.simperiumKey)?.content
                    } else {
                        null
                    }
                    mMerge = addEditorTextTo(note)?.let {
                        note.isTextFromEditor = true
                        Merge(note, it, note.content, storedProperties, unstored, ghost)
                    }
                }
            }
        }
    }

    // On the thread that stored a change from another device. See finishMerge.
    override fun onNetworkChange(bucket: Bucket<Note>?, type: Bucket.ChangeType?, key: String?) {
        if (type != Bucket.ChangeType.MODIFY) {
            return
        }

        val merge = mMerge
        if (merge == null) {
            if (key == mNote?.simperiumKey) {
                mHasStoredMerge = false
            }
        } else if (key == merge.note.simperiumKey) {
            runOnMainAndWait { finishMerge(merge) }
        }
    }

    /**
     * Simperium is done with a change from another device. It stores nothing of one that it can't apply, such as one
     * that came twice, and then only this ends the merge. On the thread that called [onBeforeUpdateObject].
     */
    override fun onSyncObject(bucket: Bucket<Note>?, key: String?) {
        val merge = mMerge ?: return
        if (key == merge.note.simperiumKey) {
            runOnMainAndWait { finishMerge(merge) }
        }
    }

    private fun stopHearingOfMerges() {
        mNotesBucket.removeOnNetworkChangeListener(this)
        mNotesBucket.removeOnSyncObjectListener(this)
    }

    private fun runOnMainAndWait(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            val task = FutureTask(action, Unit)
            Handler(Looper.getMainLooper()).post(task)
            task.get()
        }
    }

    override fun onNoteDeletedRemotely(key: String) = closeDeletedNote(key)

    /**
     * A change from another device that the editor's text went into. [note] is what the bucket merges it into,
     * [content] the text put there for [editorContent], [storedProperties] the note as it was stored before that,
     * [unstoredContent] that of a save still waiting then, and [ghost] the server's copy before the change.
     */
    private class Merge(
        val note: Note,
        val editorContent: String,
        val content: String,
        val storedProperties: JSONObject,
        unstoredContent: String?,
        val ghost: Ghost?,
    ) {
        // The contents the merge read, until a save replaces them.
        var unsavedContents = setOfNotNull(storedProperties.optString(Note.CONTENT_PROPERTY), unstoredContent)

        // The editor text that the stored note has: what the merge read, or what was saved since.
        var savedText = editorContent
        var isUpdateWaiting = false
    }

    @MainThread
    private fun finishMerge(merge: Merge): Unit = synchronized(mSaveLock) {
        if (mMerge !== merge) {
            return
        }

        mMerge = null
        // The bucket gives the note a new copy of the server's when it applies the change, and none if it can't.
        if (merge.note.syncedGhost !== merge.ghost) {
            storeWhatTheMergeMissed(merge)
        }

        val note = mNote
        if (!isAdded) {
            stopHearingOfMerges()
        } else if (merge.isUpdateWaiting && note != null && note.simperiumKey == merge.note.simperiumKey) {
            updateNote(note)
        }
    }

    /**
     * Stores what the merge couldn't: text typed or saved since it read the editor, a save made before it that would
     * be stored over it, and, if the bucket couldn't merge at all, both sides. Needs mSaveLock.
     */
    private fun storeWhatTheMergeMissed(merge: Merge) {
        // A logout empties the bucket, and the note's text belongs to the account that left.
        if (mNotesBucket.resetCount != mResetCountAtLoad) {
            return
        }

        val key = merge.note.simperiumKey
        val stored = try {
            mNotesBucket.getNewestOf(merge.note)
        } catch (exception: BucketObjectMissingException) {
            return
        }
        // Also while another note is read, as long as the fields still show this one.
        val isOpen = isAdded && mNote?.simperiumKey == key && !isHistoryPreviewActive() && !areEditsKeptElsewhere()
        val typed = if (isOpen) mContentEditText!!.plainTextContent else merge.savedText

        // Read before the note takes anything more, which sets it.
        val isMerged = merge.note.isMerged
        val base = merge.note.mergedAgainst ?: merge.ghost
        val note = if (isMerged) withSettingsSetSince(merge, stored) else withRemoteChange(merge, base, stored)
        // Null if what was typed doesn't fit, and then it goes to a new note.
        val content = if (isMerged) {
            // The bucket merges character by character, which can put words into the middle of other words. For a
            // merge that ends here its text isn't used: the two sides are merged again, or the note takes the other's.
            val theirs = merge.note.syncedGhost.content
            val merged = carryEdits(base.content, merge.content, theirs)
            note.content = theirs
            merged?.let { carryEdits(merge.editorContent, typed, it) }
        } else {
            note.content.takeIf { it == typed }
        }
        content?.let { note.content = it }

        // Even if nothing differs, which sends nothing. A save made before the merge can still be on its way to be
        // stored over it, and the queue can take such a save for stored once the editor's text is in the note.
        note.save()
        mSaveCount++

        val kept = if (content == null) textForNewNote(merge, typed, note) else typed
        if (!isOpen) {
            if (content == null) {
                mNotesBucket.saveAsNewNote(note, kept)
            }
            return
        }

        mNote = note
        mHasStoredMerge = true
        if (content == null) {
            keepEditsChangedElsewhere(note, typed, mIsMarkdownEnabled, kept)
        } else {
            recordSyncedContent(typed, content.takeIf { it == typed })
        }
    }

    // The editor's text on top of what went into the merge, which can have unsynced text that the editor didn't show.
    // Where the two don't fit, that text gets a new note of its own.
    private fun textForNewNote(merge: Merge, typed: String, note: Note): String {
        val own = carryEdits(merge.editorContent, typed, merge.content)
        if (own == null && merge.content != note.content) {
            mNotesBucket.saveAsNewNote(note, merge.content)
        }
        return own ?: typed
    }

    // The bucket couldn't merge and left the note without the change. Saving it as it is would undo the change on
    // every device, so the note takes what the change did.
    private fun withRemoteChange(merge: Merge, base: Ghost?, stored: Note): Note {
        val before = base?.diffableValue ?: JSONObject()
        val after = merge.note.syncedGhost?.diffableValue ?: return stored
        putChanges(stored, before, after)
        return stored
    }

    // A tag, pin or the like that was set here since the merge read the note stays. The text is carried separately.
    private fun withSettingsSetSince(merge: Merge, stored: Note): Note {
        val content = merge.note.content
        putChanges(merge.note, merge.storedProperties, stored.diffableValue)
        merge.note.content = content
        return merge.note
    }

    /** Gives [note] each property that differs between [before] and [after], as [after] has it. */
    private fun putChanges(note: Note, before: JSONObject, after: JSONObject) {
        // Read back, because a number can have another type before and after it was stored.
        val from = JSONObject(before.toString())
        val to = JSONObject(after.toString())
        val properties = JSONObject(note.diffableValue.toString())
        for (name in (from.keys().asSequence() + to.keys().asSequence()).toSet()) {
            val old = from.opt(name)
            val new = to.opt(name)
            if (old?.toString() == new?.toString()) {
                continue
            }

            // Tags and system tags change entry by entry, so that one added on the other side stays.
            val current = properties.opt(name)
            val isList = old is JSONArray && new is JSONArray && current is JSONArray
            properties.put(name, if (isList) withEntryChanges(current, old, new) else new)
        }
        mNotesBucket.schema.update(note, properties)
    }

    // Returns the editor's text if it went into [note].
    @MainThread
    private fun addEditorTextTo(note: Note): String? {
        // The pane may have left the note since the check above. While it reads another one, the fields still show this
        // one, and what is typed in them is saved: the change has to go on top of their text, or a save undoes it.
        if (mNote?.simperiumKey != note.simperiumKey) {
            return null
        }

        // While the history sheet is showing, the editor holds a revision, not the note. Local edits were
        // saved before the sheet opened, so the incoming note keeps its content.
        if (isHistoryPreviewActive()) {
            return null
        }

        synchronized(mSaveLock) {
            // This text belongs to the new note that has the editor's edits.
            if (areEditsKeptElsewhere()) {
                return null
            }

            val editorContent = mContentEditText!!.plainTextContent
            // A stopped editor can be an older one of this note, under one that a link opened, and must not replace
            // what is typed there. Its text only goes in while it is a save of the note that isn't stored, so not in
            // [note].
            val unstored = if (::mNotesBucket.isInitialized) mNotesBucket.getUnstored(note.simperiumKey) else null
            if (mIsStopped && unstored?.content != editorContent) {
                return null
            }

            // A save waiting to be stored is newer than [note]. Either can have changes that the editor doesn't show
            // yet, which its text must not replace.
            val content = editorTextOn((unstored ?: note).content, editorContent)
            if (content == null) {
                keepEditsChangedElsewhere(unstored ?: note, editorContent, mIsMarkdownEnabled)
                return null
            }

            // The merged note gets this text, so a copy waiting to be stored could only overwrite the change.
            scheduleAutosave()
            note.content = content
            return editorContent
        }
    }

    private fun loadNote(noteID: String?) {
        if (isLeavingNoteOfSheets(noteID)) {
            closeSheetsBeforeNoteChange()
        }

        mNoteRead?.cancel()
        mReadingNoteKey = noteID
        mContentEditText!!.removeTextChangedListener(this)
        mIsLoadingNote = true
        if (!mIsHistoryPreviewActive) {
            mHasRemoteUpdateDuringHistory = false
        }

        mNoteRead = mNoteEditorStreams!!.loadNote(noteID!!) { note -> onNoteLoaded(note) }
    }

    // For a pane that is cleared: the note being read is not wanted, and the fields are again as between two reads.
    private fun cancelNoteRead() {
        mNoteRead?.cancel()
        mReadingNoteKey = null
        if (mIsLoadingNote) {
            mIsLoadingNote = false
            mContentEditText!!.addTextChangedListener(this)
        }
    }

    // Until a read ends the fields show the note the pane is leaving, and other saves skip what is typed in them.
    private fun saveTypedWhileReading(): Boolean {
        if (!mIsLoadingNote || mContentEditText!!.plainTextContent == mSyncedEditorContent) {
            return false
        }

        val copy = copyShownNote(newMarkdownEnabled = null) ?: return false
        storeCopy(copy)
        return true
    }

    private fun onNoteLoaded(readNote: Note?) {
        val hostActivity = activity
        if (hostActivity == null || hostActivity.isFinishing) {
            return
        }
        mReadingNoteKey = null

        // The note being left can be the one read again, and then what was just saved to it is newer than the read.
        val isTypedSaved = saveTypedWhileReading()
        val note = if (isTypedSaved && readNote?.simperiumKey == mNote?.simperiumKey) mNote else readNote
        if (note == null) {
            mTypingState = null
        }

        if (note != null) {
            mNote = note
            mResetCountAtLoad = mNotesBucket.resetCount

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

        // A search's matches are places in the whole text.
        if (isTextTooLongToEdit && mMatchOffsets != null) {
            clearSearchMatches()
        }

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
            restoreTyping()
        }

        if (mNote != null && mNote!!.content.isEmpty()) {
            // Show soft keyboard
            mContentEditText!!.requestFocus()

            Handler(Looper.getMainLooper()).postDelayed({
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
        (activity as? NoteEditorActivity)?.onEditorNoteLoadedForFind()
        mTwoPaneFindController?.onNoteLoaded()
        mIsLoadingNote = false

        updateSheets()
        reloadHistoryOfRebuiltSheet()

        // A change stored after this note was read and before the editor heard of changes is reported by nothing.
        // Until it hears of them, onResume() or onStart() is still to come, and reads the note again.
        if (mNoteEditorStreams!!.isCollectingChanges) {
            showNoteChangedWhileAway()
        }
    }

    private fun onNoteMissing(hostActivity: Activity) {
        Toast.makeText(hostActivity, R.string.open_note_error, Toast.LENGTH_SHORT).show()

        if (hostActivity is NotesActivity) {
            mIsLoadingNote = false
            mContentEditText!!.addTextChangedListener(this)
            setPlaceholderVisible(true)
        } else {
            closeEditor()
        }
    }

    private fun markLinksDirty() {
        mTextVersion++
        mLinksDirty = true
    }

    private fun cancelLinkifyJob() {
        mNoteEditorStreams?.cancelLinkify()
        mTextVersion++
        mLinksDirty = false
    }

    private fun linkifyEditorContent() {
        val hostActivity = activity
        if (hostActivity == null || hostActivity.isFinishing) {
            return
        }

        if (!mLinksDirty || !PrefUtils.isDetectLinksEnabled(hostActivity)) {
            return
        }

        val editable = mContentEditText?.text ?: return
        val streams = mNoteEditorStreams ?: return
        val textSnapshot = editable.toString()
        val capturedVersion = mTextVersion
        val capturedNoteKey = currentNoteKey()
        mLinksDirty = false

        streams.computeLinks(textSnapshot, Linkify.ALL) { matches ->
            applyComputedLinks(capturedVersion, capturedNoteKey, matches)
        }
    }

    private fun applyComputedLinks(
        capturedVersion: Long,
        capturedNoteKey: String?,
        matches: List<SimplenoteLinkify.LinkMatch>,
    ) {
        val hostActivity = activity
        if (!mHasActiveView || hostActivity == null || hostActivity.isFinishing) {
            return
        }
        if (capturedVersion != mTextVersion || capturedNoteKey != currentNoteKey()) {
            return
        }
        val editable = mContentEditText?.text ?: return
        SimplenoteLinkify.applyLinkDiff(editable, matches)
    }

    internal fun refreshMarkdownPreview() {
        if (!isAdded || mIsLoadingNote || !mIsMarkdownEnabled || mContentEditText == null) {
            return
        }
        updateMarkdownView()
    }

    // Show tabs if markdown is enabled globally, for current note, and not tablet landscape
    private fun updateMarkdownView() {
        if (!mIsMarkdownEnabled) {
            return
        }

        val hostActivity = activity
        if (hostActivity is NotesActivity) {
            // This fragment lives in NotesActivity, so load markdown in this fragment's WebView when visible.
            if (isTabletMarkdownVisible()) {
                loadMarkdownData()
            }
        } else if (hostActivity is NoteEditorActivity) {
            // This fragment lives in the NoteEditorActivity's ViewPager.
            if (mNoteMarkdownFragment == null) {
                mNoteMarkdownFragment = hostActivity.getNoteMarkdownFragment()
                hostActivity.showTabs()
            }
            if (hostActivity.isPreviewTabSelected()) {
                // Load markdown in the sibling NoteMarkdownFragment's WebView.
                if (mIsMarkdownDirty || mNoteMarkdownFragment!!.needsRefresh()) {
                    mIsMarkdownDirty = false
                    mNoteMarkdownFragment!!.updateMarkdown(mContentEditText!!.previewTextContent)
                }
            } else {
                mNoteMarkdownFragment!!.markPreviewDirty()
            }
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
                val tagName = (view as Chip).text.toString()
                changeTags { viewModel!!.removeTag(tagName, it) }
            }
            mTagChips!!.addView(chip)
        }
    }

    fun openInNoteFind(): Boolean {
        val hostActivity = activity
        if (hostActivity is NoteEditorActivity) {
            hostActivity.openInNoteFind()
            return true
        }
        val controller = mTwoPaneFindController ?: return false
        // Of a text too long to edit, only the Preview has anything to find.
        if (!isShowingNote() || isTextTooLongToEdit && !isTabletMarkdownVisible()) {
            return false
        }
        controller.setPreviewMode(isTabletMarkdownVisible())
        controller.open(focusInput = true)
        return true
    }

    fun closeInNoteFind(): Boolean {
        val controller = mTwoPaneFindController ?: return false
        if (!controller.isBarOpen()) {
            return false
        }
        // Only from inside the pane: Escape in the list, e.g. in its search box, must not move the focus into the note.
        controller.close(returnFocusToEditor = !isTabletMarkdownVisible() && view?.hasFocus() == true)
        return true
    }

    fun isInNoteFindOpen(): Boolean = mTwoPaneFindController?.isBarOpen() == true

    private fun isInteractiveFindActive(): Boolean {
        val hostActivity = activity
        if (hostActivity is NoteEditorActivity) {
            return hostActivity.isInteractiveFindActive()
        }
        return mTwoPaneFindController?.isInteractiveQueryActive() == true
    }

    private fun hasFindMatches(): Boolean {
        val hostActivity = activity
        if (hostActivity is NoteEditorActivity) {
            return hostActivity.hasFindMatches()
        }
        return mTwoPaneFindController?.hasTextMatches() == true
    }

    private fun notifyEditorContentChangedForFind() {
        val hostActivity = activity
        if (hostActivity is NoteEditorActivity) {
            hostActivity.onEditorContentChangedForFind()
        } else {
            mTwoPaneFindController?.onEditorContentChanged()
        }
    }

    // While another note is read, the editor still has the one being left, which says nothing of the next. And a
    // version that History shows is gone with its sheet.
    override val isTextSearchable: Boolean
        get() = mReadingNoteKey != null || isHistoryPreviewActive() || !isTextTooLongToEdit

    override fun getEditableText(): CharSequence? = mContentEditText?.text

    override fun applyInteractiveFindHighlights(matches: List<IntRange>, activeIndex: Int) {
        val editable = mContentEditText?.text ?: return
        val matchFactory = mMatchHighlighter ?: return
        mFindHighlights.show(editable, matches, activeIndex, matchFactory, mActiveMatchHighlighter ?: matchFactory)
    }

    override fun clearInteractiveFindHighlights() {
        mFindHighlights.clear()
    }

    override fun scrollToCharacterOffset(offset: Int) {
        val scrollView = mScrollView ?: return
        val contentEditText = mContentEditText ?: return
        if (!isAdded || view == null) {
            return
        }
        val clamped = offset.coerceIn(0, contentEditText.length())
        contentEditText.scrollViewportToOffset(scrollView, clamped, true)
    }

    override fun scrollToStaticMatchByteOffset(byteOffset: Int) {
        scrollToMatch(byteOffset)
    }

    override fun clearStaticSearchMatches() {
        if (mMatchOffsets != null) {
            setMatchOffsets(null)
            mHighlighter?.removeMatches()
            arguments?.remove(ARG_MATCH_OFFSETS)
            activity?.intent?.removeExtra(ARG_MATCH_OFFSETS)
        }
    }

    override fun focusEditorContent() {
        mContentEditText?.requestFocus()
    }

    override fun findAllInPreview(query: String, onResults: (activeOrdinal: Int, total: Int) -> Unit) {
        val markdown = mMarkdown ?: run {
            onResults(0, 0)
            return
        }
        markdown.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            // Between notes the last one's page can still answer, and its position is not the next one's to save.
            val viewport = mFindViewport?.takeIf { mLastRenderedMarkdownInput != null }
            if (isDoneCounting && viewport?.onFindResult(activeMatchOrdinal, numberOfMatches) != false) {
                onResults(activeMatchOrdinal, numberOfMatches)
            }
        }
        mFindViewport?.onSearch()
        markdown.findAllAsync(query)
    }

    override fun findNextInPreview(forward: Boolean) {
        mMarkdown?.findNext(forward)
    }

    override fun clearPreviewFindMatches() {
        mMarkdown?.setFindListener(null)
        mMarkdown?.clearMatches()
        mFindViewport?.exit()
    }

    companion object {
        const val ARG_IS_FROM_WIDGET = "is_from_widget"
        const val ARG_ITEM_ID = "item_id"
        const val ARG_NEW_NOTE = "new_note"
        const val ARG_MATCH_OFFSETS = "match_offsets"
        const val ARG_MARKDOWN_ENABLED = "markdown_enabled"
        const val ARG_PREVIEW_ENABLED = "preview_enabled"
        const val ARG_TYPING_STATE = "typing_state"

        private const val STATE_NOTE_ID = "state_note_id"
        private const val STATE_HISTORY_PREVIEW_ACTIVE = "state_history_preview_active"
        private const val STATE_REMOTE_UPDATE_DURING_HISTORY = "state_remote_update_during_history"
        private const val STATE_SHARE_SHEET_NOTE_KEY = "state_share_sheet_note_key"
        private const val AUTOSAVE_DELAY_MILLIS = 2000L
        private const val MIN_WIDTH_DP_FOR_CHIP_AND_UNDO_REDO = 480
        private const val MAX_REVISIONS = 30
        private const val PUBLISH_TIMEOUT = 20000L
        private const val HISTORY_TIMEOUT = 10000L
        private const val HISTORY_RELOAD_DELAY = 500L
        internal const val HISTORY_MARKDOWN_COALESCE_DELAY_MS = 150L
    }
}
