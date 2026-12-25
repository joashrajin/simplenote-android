package com.automattic.simplenote

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.Toolbar
import androidx.core.os.BundleCompat
import androidx.core.view.MenuCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentPagerAdapter
import androidx.fragment.app.FragmentStatePagerAdapter.BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteSyncState
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SyncConnectionState
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.utils.ActivityTransitions
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DisplayUtils.disableScreenshotsIfLocked
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.MatchOffsetHighlighter.Companion.MATCH_INDEX_COUNT
import com.automattic.simplenote.utils.MatchOffsetHighlighter.Companion.MATCH_INDEX_START
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SystemBarUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.RobotoMediumTextView
import com.google.android.material.tabs.TabLayout
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodeUnlockActivity
import java.util.Arrays
import java.util.Calendar
import java.util.LinkedHashSet
import java.util.LinkedList
import javax.inject.Inject

@AndroidEntryPoint
class NoteEditorActivity : ThemedAppCompatActivity() {
    private var mButtonPrevious: ImageButton? = null
    private var mButtonNext: ImageButton? = null
    private var mNote: Note? = null
    private var mNoteEditorFragment: NoteEditorFragment? = null
    private var mNoteEditorFragmentPagerAdapter: NoteEditorFragmentPagerAdapter? = null
    private var mViewPager: NoteEditorViewPager? = null
    private var mSearchMatchBar: RelativeLayout? = null
    private var mNumberPosition: RobotoMediumTextView? = null
    private var mNumberTotal: RobotoMediumTextView? = null
    private var mNoteId: String? = null

    // Set on resume, when the lock has had its say. The exemption can end or move while this stays resumed.
    var isResumedWithoutPasscode = false
        private set

    // Until the next resume, a second tap on a link would stack another note and passcode screen.
    var isAskingForPasscode = false
        private set
    val currentNoteId: String?
        get() = mNoteId ?: intent?.getStringExtra(NoteEditorFragment.ARG_ITEM_ID)
    private var mTabLayout: TabLayout? = null
    private var isMarkdownEnabled = false
    private var isPreviewEnabled = false
    private var isSearchMatch = false

    // Set once the page is the loaded note's, or one the user chose.
    private var mIsPageSettled = false
    private var mIsSelectingPage = false
    private var mSearchMatchIndexes: IntArray? = null
    private var mSearchMatchIndex = 0

    // The editor cleared its search highlights. The launch intent can still hold the search offsets, since the
    // system rebuilds the activity from the intent it was started with after the process is killed.
    private var mSearchMatchesCleared = false

    @Inject lateinit var notesRepository: NotesRepository
    @Inject lateinit var syncStatusRepository: SyncStatusRepository

    @Inject lateinit var mSimperium: Simperium

    // The account the editor opened with, read on its first resume. Null when there was none.
    private var mAccountEmail: String? = null
    private var mIsAccountEmailKnown = false
    private var mNoteEditorStreams: NoteEditorStreams? = null
    private var mSyncStatusChip: View? = null
    private var mSyncStatusIcon: ImageView? = null
    private var mSyncStatusText: TextView? = null
    private var mWasNotSynced = false
    private var mHideSyncedChipJob: Job? = null

    /** Set while the note has had changes that the server has not confirmed. */
    private var mIsAwaitingServer = false
    private var mSyncTimeWhenUnsent: Calendar? = null
    private var mUnconfirmedChipJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val isWidgetClickDropped = WidgetUtils.dropUnreadableWidgetClicks(intent)
        super.onCreate(savedInstanceState)
        mIsAccountEmailKnown = savedInstanceState?.getBoolean(STATE_ACCOUNT_EMAIL_KNOWN) ?: false
        mIsPageSettled = savedInstanceState?.getBoolean(STATE_PAGE_SETTLED) ?: false
        mAccountEmail = savedInstanceState?.getString(STATE_ACCOUNT_EMAIL)

        if (isWidgetClickDropped && !intent.hasExtra(NoteEditorFragment.ARG_ITEM_ID)) {
            // The note to open was lost with the click.
            openNoteList()
            return
        }

        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(this@NoteEditorActivity))
        AppLog.add(Type.SCREEN, "Created (NoteEditorActivity)")
        setContentView(R.layout.activity_note_editor)

        // No title, please.
        title = ""

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        if (supportActionBar != null) {
            supportActionBar!!.setDisplayHomeAsUpEnabled(true)
            // Add a custom handler for back button click
            toolbar.setNavigationOnClickListener {
                AppLog.add(Type.ACTION, "Tapped back button in navigation bar (NoteEditorActivity)")
                onBackPressedDispatcher.onBackPressed()
            }
        }

        mNoteEditorFragment = NoteEditorFragment()
        val noteMarkdownFragment: NoteMarkdownFragment

        mNoteEditorFragmentPagerAdapter =
            NoteEditorFragmentPagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT)
        mViewPager = findViewById(R.id.pager)
        mTabLayout = findViewById(R.id.tabs)

        val intent = intent
        mNoteId = intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID)

        configureSyncStatusChip()

        mNoteEditorStreams = NoteEditorStreams(notesRepository, lifecycleScope)

        // Registered on every create, not only the first: a recreated editor must still save the
        // preview setting, hide the keyboard and keep isPreviewEnabled in step with the tabs.
        mViewPager!!.addOnPageChangeListener(
            object : ViewPager.OnPageChangeListener {
                override fun onPageSelected(position: Int) {
                    isPreviewEnabled = position == INDEX_TAB_PREVIEW

                    if (position == INDEX_TAB_PREVIEW) {
                        DisplayUtils.hideKeyboard(mViewPager)
                        refreshMarkdownPreview()
                    }

                    if (!mIsSelectingPage) {
                        mIsPageSettled = true
                    }

                    if (mNoteId != null && !mIsSelectingPage) {
                        mNoteEditorStreams!!.setPreviewEnabled(
                            mNoteId!!,
                            position == INDEX_TAB_PREVIEW
                        ) { note ->
                            if (note != null) {
                                mNote = note
                                if (isPreviewTabSelected()) {
                                    refreshMarkdownPreview()
                                }
                            }
                        }
                    }

                    invalidateOptionsMenu()
                }

                override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                }

                override fun onPageScrollStateChanged(state: Int) {
                }
            }
        )

        if (savedInstanceState == null) {
            val arguments = fragmentArguments(intent)
            mNoteEditorFragment!!.arguments = arguments
            noteMarkdownFragment = NoteMarkdownFragment()
            noteMarkdownFragment.arguments = arguments

            mNoteEditorFragmentPagerAdapter!!.addFragment(
                mNoteEditorFragment,
                getString(R.string.tab_edit)
            )
            mNoteEditorFragmentPagerAdapter!!.addFragment(
                noteMarkdownFragment,
                getString(R.string.tab_preview)
            )
            mViewPager!!.isPagingEnabled = false

            isMarkdownEnabled = intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false)
            isPreviewEnabled = intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)
        } else {
            mSearchMatchesCleared = savedInstanceState.getBoolean(STATE_MATCHES_CLEARED, false)
            if (mSearchMatchesCleared) {
                // Drop the offsets again, as the editor did before the process was killed, so an editor made here
                // from the intent does not highlight them either.
                intent.removeExtra(NoteEditorFragment.ARG_MATCH_OFFSETS)
            }

            // Keep the editor the fragment manager restored. It is the one the pager shows, so
            // search navigation and keyboard shortcuts have to reach it, not a new instance that
            // is never attached. Fall back to a new instance, set up as on a first launch, only
            // when nothing was restored.
            val restoredEditorFragment = supportFragmentManager.getFragment(savedInstanceState, STATE_TAB_EDIT)

            if (restoredEditorFragment is NoteEditorFragment) {
                mNoteEditorFragment = restoredEditorFragment
            } else {
                mNoteEditorFragment!!.arguments = fragmentArguments(intent)
            }

            mNoteEditorFragmentPagerAdapter!!.addFragment(
                mNoteEditorFragment,
                getString(R.string.tab_edit)
            )
            mNoteEditorFragmentPagerAdapter!!.addFragment(
                supportFragmentManager.getFragment(savedInstanceState, STATE_TAB_PREVIEW)
                    ?: NoteMarkdownFragment().apply { arguments = fragmentArguments(intent) },
                getString(R.string.tab_preview)
            )

            isMarkdownEnabled = savedInstanceState.getBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED)
            isPreviewEnabled = savedInstanceState.getBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED)
            mSearchMatchIndex = savedInstanceState.getInt(STATE_MATCHES_INDEX, 0)
            mSearchMatchIndexes = savedInstanceState.getIntArray(STATE_MATCHES_LOCATIONS)
        }

        if (intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS) && !mSearchMatchesCleared) {
            isSearchMatch = setUpSearchMatchBar(intent)
        }

        mViewPager!!.adapter = mNoteEditorFragmentPagerAdapter
        mTabLayout!!.setupWithViewPager(mViewPager)

        // Show tabs if markdown is enabled for the current note.
        if (isMarkdownEnabled) {
            showTabs()

            // A rebuilt pager returns to its saved page anyway, but only after the editor has started.
            if (isPreviewEnabled && (savedInstanceState != null || !isSearchMatch)) {
                selectPageWithoutSaving(INDEX_TAB_PREVIEW)
            } else if (isSearchMatch) {
                // The search match bar keeps the pager on Edit, so saved state and the large-landscape
                // hand-off must carry Edit too.
                isPreviewEnabled = false
            }
        }

        if (mNoteId != null) {
            mNoteEditorStreams!!.loadNote(mNoteId!!) { note ->
                if (note != null) {
                    mNote = note
                    showPageOfNote(note)
                    invalidateOptionsMenu()
                    if (isPreviewTabSelected()) {
                        refreshMarkdownPreview()
                    }
                }
            }
        }

        if (intent.hasExtra(KEY_WIDGET_CLICK) && intent.extras != null &&
            BundleCompat.getSerializable(intent.extras!!, KEY_WIDGET_CLICK, Stat::class.java) ==
            NOTE_WIDGET_NOTE_TAPPED
        ) {
            AnalyticsTracker.track(
                NOTE_WIDGET_NOTE_TAPPED,
                CATEGORY_WIDGET,
                "note_widget_note_tapped"
            )
        }

        if (intent.hasExtra(KEY_LIST_WIDGET_CLICK) && intent.extras != null &&
            BundleCompat.getSerializable(intent.extras!!, KEY_LIST_WIDGET_CLICK, Stat::class.java) ==
            NOTE_LIST_WIDGET_NOTE_TAPPED
        ) {
            AnalyticsTracker.track(
                NOTE_LIST_WIDGET_NOTE_TAPPED,
                CATEGORY_WIDGET,
                "note_list_widget_note_tapped"
            )
        }

        // Edge-to-edge comes from ThemedAppCompatActivity; wire this screen's insets. The root is the
        // coordinator so a side navigation bar insets the app bar as well as the content, and the
        // content is the pager's parent so the search match bar below the pager is inset too.
        SystemBarUtils.applyInsets(
            findViewById(R.id.note_editor_root),
            toolbar,
            findViewById(R.id.main_parent_view)
        )
        // The full-screen dialog is added beside the editor. Before API 30 each sibling gets the insets the
        // previous one returned, and the editor content takes the navigation bar, so hand each child the same.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, windowInsets ->
            val content = view as ViewGroup
            for (i in 0 until content.childCount) {
                ViewCompat.dispatchApplyWindowInsets(content.getChildAt(i), windowInsets)
            }
            WindowInsetsCompat.CONSUMED
        }

        mReturnToNoteListOnBack.isEnabled = isTaskRoot || isOpenedFromWidget()
        onBackPressedDispatcher.addCallback(this, mReturnToNoteListOnBack)
    }

    private fun configureSyncStatusChip() {
        mSyncStatusChip = findViewById(R.id.editor_sync_status_chip)
        mSyncStatusIcon = findViewById(R.id.editor_sync_status_icon)
        mSyncStatusText = findViewById(R.id.editor_sync_status_text)

        mSyncStatusChip?.setOnClickListener {
            val fragment = mNoteEditorFragment
            if (fragment != null && fragment.isAdded) {
                fragment.showInfoFromToolbar()
            } else {
                mNote?.let { note ->
                    if (supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG) == null) {
                        InfoBottomSheetDialog().show(supportFragmentManager, note)
                    }
                }
            }
        }

        val noteId = mNoteId
        val noteSyncFlow = if (noteId != null) {
            syncStatusRepository.observeNoteSyncState(noteId)
        } else {
            syncStatusRepository.syncState.map { state ->
                NoteSyncState(
                    noteKey = "",
                    isSynced = state.unsyncedNoteKeys.isEmpty(),
                    lastSyncTime = null,
                    isOnline = state.isOnline,
                    isSyncing = state.connectionState == SyncConnectionState.SYNCING,
                    isSyncExpected = state.isSyncExpected,
                )
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                noteSyncFlow.collectLatest { state ->
                    renderSyncStatusChip(state)
                    // The note list holds Simperium's one status listener, so look again while saying "Syncing".
                    if (state.isOnline && state.isSyncing) {
                        while (!isLoginRejected()) delay(LOGIN_CHECK_MILLIS)
                        renderSyncStatusChip(state)
                    }
                }
            }
        }
    }

    private fun renderSyncStatusChip(state: NoteSyncState) {
        val chip = mSyncStatusChip ?: return
        if (!state.isSyncExpected) {
            mHideSyncedChipJob?.cancel()
            mUnconfirmedChipJob?.cancel()
            mWasNotSynced = false
            mIsAwaitingServer = false
            setSyncStatusChipVisibility(View.GONE)
            return
        }
        if (!state.isSynced) {
            mIsAwaitingServer = true
            mSyncTimeWhenUnsent = state.lastSyncTime
        }
        // A change leaves the queue whether the server takes it or refuses it. A new sync time can say it was taken.
        val isConfirmed = state.lastSyncTime != null && state.lastSyncTime != mSyncTimeWhenUnsent
        if (isConfirmed || !state.isSynced || !state.isOnline) mUnconfirmedChipJob?.cancel()
        // Nothing is sent without an accepted login, and a logout empties the queue unsent.
        val isHeld = isLoginRejected()

        when {
            !state.isOnline -> {
                mHideSyncedChipJob?.cancel()
                mWasNotSynced = true
                applyChipStyle(
                    label = getString(R.string.sync_chip_offline),
                    iconRes = R.drawable.ic_cloud_off_16dp,
                    bgColor = ThemeUtils.getColorFromAttribute(this, R.attr.syncOfflineSurfaceColor),
                    textColor = ThemeUtils.getColorFromAttribute(this, R.attr.syncOfflineOnSurfaceColor),
                    iconColor = ThemeUtils.getColorFromAttribute(this, R.attr.syncOfflineIconColor),
                )
                setSyncStatusChipVisibility(View.VISIBLE)
            }
            isHeld -> {
                mHideSyncedChipJob?.cancel()
                mUnconfirmedChipJob?.cancel()
                mWasNotSynced = false
                mIsAwaitingServer = false
                when {
                    !state.isSynced -> showPendingChip()
                    mNoteId == null -> setSyncStatusChipVisibility(View.GONE)
                    // A change refused before the login was is not queued, and only the stored note tells.
                    else -> mUnconfirmedChipJob = lifecycleScope.launch { settleUnqueued(state.noteKey, 0L) }
                }
            }
            state.isSyncing -> {
                mHideSyncedChipJob?.cancel()
                mWasNotSynced = true
                applyChipStyle(
                    label = getString(R.string.sync_chip_syncing),
                    iconRes = R.drawable.ic_sync_16dp,
                    bgColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorSecondaryContainer),
                    textColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSurface),
                    iconColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSecondaryContainer),
                )
                setSyncStatusChipVisibility(View.VISIBLE)
            }
            !state.isSynced -> {
                // Just edited: leave the chip as it is until the change has waited a while.
            }
            // Nothing is queued, but only the stored note can say whether the server has its last change.
            mNoteId != null -> {
                if (mUnconfirmedChipJob?.isActive != true) {
                    val wait = if (mIsAwaitingServer && !isConfirmed) CONFIRMATION_WAIT_MILLIS else 0L
                    mUnconfirmedChipJob = lifecycleScope.launch { settleUnqueued(state.noteKey, wait) }
                }
            }
            else -> {
                mIsAwaitingServer = false
                showSyncedOrHideChip()
            }
        }
    }

    private fun isLoginRejected() = mSimperium.user.status == User.Status.NOT_AUTHORIZED

    /**
     * A refused change leaves the queue like a taken one, and only leaves the stored note differing from the server's
     * copy. The sync time of a taken one can follow its leaving the queue by a moment, so that case waits first.
     */
    private suspend fun settleUnqueued(noteKey: String, waitMillis: Long) {
        delay(waitMillis)
        val note = notesRepository.getStoredNote(noteKey)

        when {
            note == null -> {
                mWasNotSynced = false
                mIsAwaitingServer = false
                setSyncStatusChipVisibility(View.GONE)
            }
            note.differsFromServer() -> showPendingChip()
            else -> {
                mIsAwaitingServer = false
                showSyncedOrHideChip()
            }
        }
    }

    private fun showSyncedOrHideChip() {
        when {
            mWasNotSynced -> showSyncedChip()
            // Leave the "Synced" chip up while its auto-hide timer runs.
            mHideSyncedChipJob?.isActive != true -> setSyncStatusChipVisibility(View.GONE)
        }
    }

    private fun showSyncedChip() {
        mHideSyncedChipJob?.cancel()
        mWasNotSynced = false
        applyChipStyle(
            label = getString(R.string.sync_chip_synced),
            iconRes = R.drawable.ic_cloud_done_16dp,
            bgColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorSurfaceContainerHigh),
            textColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSurfaceVariant),
            iconColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSurfaceVariant),
        )
        setSyncStatusChipVisibility(View.VISIBLE)
        mHideSyncedChipJob = lifecycleScope.launch {
            delay(SYNCED_CHIP_DISPLAY_MILLIS)
            setSyncStatusChipVisibility(View.GONE)
        }
    }

    private fun showPendingChip() {
        mHideSyncedChipJob?.cancel()
        applyChipStyle(
            label = getString(R.string.sync_status_pending),
            iconRes = R.drawable.ic_cloud_off_16dp,
            bgColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorSurfaceContainerHigh),
            textColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSurface),
            iconColor = ThemeUtils.getColorFromAttribute(this, R.attr.colorOnSurfaceVariant),
        )
        setSyncStatusChipVisibility(View.VISIBLE)
    }

    private fun setSyncStatusChipVisibility(visibility: Int) {
        val chip = mSyncStatusChip ?: return
        if (chip.visibility != visibility) {
            chip.visibility = visibility
            prepareToolbarMenuAgain()
        }
    }

    private fun applyChipStyle(
        label: String,
        iconRes: Int,
        bgColor: Int,
        textColor: Int,
        iconColor: Int,
    ) {
        mSyncStatusChip?.backgroundTintList = ColorStateList.valueOf(bgColor)
        mSyncStatusChip?.contentDescription = getString(R.string.sync_chip_content_description, label)
        mSyncStatusText?.text = label
        mSyncStatusText?.setTextColor(textColor)
        mSyncStatusIcon?.setImageResource(iconRes)
        mSyncStatusIcon?.imageTintList = ColorStateList.valueOf(iconColor)
    }

    // For an editor that goes back to the note list and not to whatever is below it, see close(). Otherwise the default
    // back behaviour applies.
    private val mReturnToNoteListOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            AppLog.add(Type.ACTION, "Returned to note list instead of home (NoteEditorActivity)")
            close()
        }
    }

    private fun isOpenedFromWidget() =
        intent.hasExtra(KEY_WIDGET_CLICK) || intent.hasExtra(KEY_LIST_WIDGET_CLICK)

    /**
     * Leaves the editor, on Back or once its note is trashed or gone. An editor opened from a widget can sit on editors
     * that note links left in the task, so it goes to the note list, which closes them. So does one with nothing below.
     */
    fun close() {
        if (isFinishing) {
            return
        }

        // Stopped, it has another screen over it, which going to the note list would close too.
        if ((isTaskRoot || isOpenedFromWidget()) && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            val intent = IntentUtils.maybeAliasedIntent(applicationContext)
            intent.flags = when {
                // The running note list, with its tag, search and scroll position.
                isNoteListAtTaskRoot() -> Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                isTaskRoot -> Intent.FLAG_ACTIVITY_CLEAR_TOP
                else -> Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
        }

        finish()
    }

    private fun openNoteList() {
        val intent = IntentUtils.maybeAliasedIntent(applicationContext)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        startActivity(intent)

        finish()
    }

    override fun onPause() {
        super.onPause()

        if (AppLockManager.getInstance().isAppLockFeatureEnabled()) {
            AppLockManager.getInstance().getAppLock()!!.clearExemption(taskId)
        }

        AppLog.add(Type.SCREEN, "Paused (NoteEditorActivity)")
    }

    override fun onStart() {
        super.onStart()

        // Not in the editor's own onStart(): Markdown turned off elsewhere switches pages, and the pager can't do
        // that while a fragment transaction is starting its pages.
        mNoteEditorFragment?.catchUpBehindPreview()
    }

    override fun onRestart() {
        super.onRestart()

        // The Edit tab refreshes itself when it resumes, which it doesn't while Preview shows.
        val noteId = mNoteId
        if (noteId != null && mViewPager?.currentItem == INDEX_TAB_PREVIEW) {
            mNoteEditorStreams!!.loadNote(noteId) { note -> refreshPreviewChangedElsewhere(note) }
        }
    }

    // A link can open the note a second time, and that editor can change it before Back returns to this one.
    private fun refreshPreviewChangedElsewhere(note: Note?) {
        if (mViewPager!!.currentItem != INDEX_TAB_PREVIEW) {
            return
        }

        if (note == null) {
            // Deleted for good meanwhile.
            mNoteId?.let { mNoteEditorFragment!!.closeDeletedNote(it) }
            return
        }

        val hasNewContent = note.content != mNote?.content
        mNote = note
        if (!note.isMarkdownEnabled) {
            setMarkdownEnabled(false)
            mViewPager!!.currentItem = INDEX_TAB_EDIT
        } else if (hasNewContent && !isShowingHistoryRevision()) {
            getNoteMarkdownFragment().updateMarkdown(note.content)
        }
    }

    /**
     * Asks for the passcode over a screen this shared note's editor has just started. Asked from here: the lock's own
     * resume check would open it in the app's other task, if there is one.
     */
    fun askForPasscodeIfResumedWithoutIt() {
        val appLock = AppLockManager.getInstance().getAppLock()
        if (!isResumedWithoutPasscode || appLock?.isPasswordLocked() != true) {
            return
        }
        appLock.forcePasswordLock()
        // The share left no grace period, and the resume after the unlock needs one.
        appLock.setOneTimeTimeout(AbstractAppLock.DEFAULT_TIMEOUT_S)
        isAskingForPasscode = true
        startActivity(Intent(this, PasscodeUnlockActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        isResumedWithoutPasscode = AppLockManager.getInstance().getAppLock()?.isExempt(this) == true
        isAskingForPasscode = false

        // Opened from a widget or a link, the editor can sit in a task of its own and outlive a logout elsewhere.
        // Its note belongs to the account that logged out, so the note list, which asks for a login, takes its place.
        if (isLoggedOutWhileAccountRequired()) {
            AppLog.add(Type.ACCOUNT, "Closed editor with no logged-in user (NoteEditorActivity)")
            openNoteList()
            return
        }

        // Another account logged in elsewhere meanwhile. The note is the old account's, and a tag added to it would
        // save the whole note into the new account.
        if (isFromAnotherAccount()) {
            AppLog.add(Type.ACCOUNT, "Closed editor opened with another account (NoteEditorActivity)")
            openNoteList()
            return
        }

        disableScreenshotsIfLocked(this)
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(this@NoteEditorActivity))
        AppLog.add(Type.SCREEN, "Resumed (NoteEditorActivity)")
    }

    // A rejected token is still there until the note list logs out, so the editor stays open for that one.
    private fun isLoggedOutWhileAccountRequired(): Boolean {
        val user = mSimperium.user
        return PrefUtils.getBoolPref(this, PrefUtils.PREF_ACCOUNT_REQUIRED, false) &&
            user.status == User.Status.NOT_AUTHORIZED && !user.hasAccessToken()
    }

    // Notes written without an account are kept when one logs in, so an editor opened without one stays open.
    private fun isFromAnotherAccount(): Boolean {
        val user = mSimperium.user
        val currentEmail = if (user.hasAccessToken()) user.email else null

        if (!mIsAccountEmailKnown) {
            mAccountEmail = currentEmail
            mIsAccountEmailKnown = true
            return false
        }

        val openedEmail = mAccountEmail ?: return false
        return currentEmail != null && !currentEmail.equals(openedEmail, ignoreCase = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (mNoteEditorFragmentPagerAdapter!!.count > 0 &&
            mNoteEditorFragmentPagerAdapter!!.getItem(INDEX_TAB_EDIT).isAdded
        ) {
            supportFragmentManager.putFragment(
                outState,
                STATE_TAB_EDIT,
                mNoteEditorFragmentPagerAdapter!!.getItem(INDEX_TAB_EDIT)
            )
        }

        if (mNoteEditorFragmentPagerAdapter!!.count > 1 &&
            mNoteEditorFragmentPagerAdapter!!.getItem(INDEX_TAB_PREVIEW).isAdded
        ) {
            supportFragmentManager.putFragment(
                outState,
                STATE_TAB_PREVIEW,
                mNoteEditorFragmentPagerAdapter!!.getItem(INDEX_TAB_PREVIEW)
            )
        }

        outState.putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdownEnabled)
        outState.putBoolean(STATE_PAGE_SETTLED, mIsPageSettled)
        outState.putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, isPreviewEnabled)
        outState.putInt(STATE_MATCHES_INDEX, mSearchMatchIndex)
        outState.putIntArray(STATE_MATCHES_LOCATIONS, mSearchMatchIndexes)
        outState.putBoolean(STATE_MATCHES_CLEARED, mSearchMatchesCleared)
        outState.putBoolean(STATE_ACCOUNT_EMAIL_KNOWN, mIsAccountEmailKnown)
        outState.putString(STATE_ACCOUNT_EMAIL, mAccountEmail)
        super.onSaveInstanceState(outState)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // Where Undo and Redo go beside the sync chip depends on the width.
        prepareToolbarMenuAgain()

        // Relaunch shortcut dialog when window is maximized or restored (Chrome OS).
        if (supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG) != null) {
            ShortcutDialogFragment.showShortcuts(this@NoteEditorActivity, isPreviewTabSelected())
        }

        // If changing to large screen landscape, we finish the activity to go back to
        // NotesActivity with the note selected in the multipane layout.
        if (DisplayUtils.isLargeScreen(this) &&
            newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE && mNoteId != null
        ) {
            val resultIntent = Intent()
            resultIntent.putExtra(Simplenote.SELECTED_NOTE_ID, mNoteId)
            resultIntent.putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, isPreviewEnabled)
            resultIntent.putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdownEnabled)
            resultIntent.putExtra(
                ShortcutDialogFragment.DIALOG_VISIBLE,
                supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG) != null
            )
            val typingState = mNoteEditorFragment?.typingState()
            resultIntent.putExtra(NoteEditorFragment.ARG_TYPING_STATE, typingState)
            setResult(Activity.RESULT_OK, resultIntent)
            if (callingActivity == null) {
                openInTwoPaneNoteList(typingState)
            }
            finish()
            ActivityTransitions.overrideClose(this, 0, 0)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.note_editor, menu)
        MenuCompat.setGroupDividerEnabled(menu, true)
        return super.onCreateOptionsMenu(menu)
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val isPreview = isPreviewTabSelected() || (isMarkdownEnabled && mViewPager?.currentItem == INDEX_TAB_PREVIEW)
        val isSyncChipVisible = mSyncStatusChip?.visibility == View.VISIBLE
        mNoteEditorFragment?.prepareEditorMenu(menu, isPreview, this, isSyncChipVisible)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (mNoteEditorFragment?.handleEditorMenuItemSelected(item) == true) {
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    // Nobody receives the result of an editor that a link or a widget opened. The editor a link was followed from can
    // still be below this one, and would hand over its own note next, so the note list has to clear it. A note list at
    // the bottom of the task comes back with its tag and search. A task without one is replaced.
    private fun openInTwoPaneNoteList(typingState: Bundle?) {
        val intent = IntentUtils.maybeAliasedIntent(applicationContext)
        intent.putExtra(NotesActivity.KEY_OPEN_NOTE_ID, mNoteId)
        intent.putExtra(NoteEditorFragment.ARG_TYPING_STATE, typingState)
        if (isNoteListAtTaskRoot()) {
            intent.putExtra(NotesActivity.KEY_KEEP_NOTE_LIST, true)
            intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        } else {
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
    }

    private fun isNoteListAtTaskRoot(): Boolean {
        val tasks = getSystemService(ActivityManager::class.java).appTasks.map { it.taskInfo }
        // RecentTaskInfo.taskId needs API 29.
        @Suppress("DEPRECATION")
        val root = tasks.firstOrNull { it.id == taskId }?.baseActivity?.className ?: return false
        return root == NotesActivity::class.java.name || root == IntentUtils.getMainActivityClassName(this)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_C -> {
                if (event.isShiftPressed && event.isCtrlPressed) {
                    if (!isPreviewTabSelected()) {
                        if (mNoteEditorFragment != null) {
                            mNoteEditorFragment!!.insertChecklist()
                        }
                    } else {
                        Toast.makeText(
                            this@NoteEditorActivity,
                            R.string.item_action_toggle_checklist_edit_error,
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_COMMA -> {
                if (event.isCtrlPressed) {
                    ShortcutDialogFragment.showShortcuts(this@NoteEditorActivity, isPreviewTabSelected())
                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_H -> {
                if (event.isCtrlPressed) {
                    mNoteEditorFragment?.showHistory()
                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_I -> {
                if (event.isCtrlPressed) {
                    mNoteEditorFragment?.showInfo()
                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_P -> {
                if (event.isShiftPressed && event.isCtrlPressed) {
                    if (mNote != null && mNote!!.isMarkdownEnabled) {
                        togglePreview()
                    } else {
                        Toast.makeText(
                            this@NoteEditorActivity,
                            R.string.item_action_toggle_preview_enable_error,
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_S -> {
                if (event.isCtrlPressed) {
                    mNoteEditorFragment?.shareNote()
                    return true
                } else {
                    return super.onKeyUp(keyCode, event)
                }
            }
            else -> return super.onKeyUp(keyCode, event)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data?.add(ShortcutDialogFragment.buildKeyboardShortcutGroup(this, true, isPreviewTabSelected()))
    }

    fun getNoteMarkdownFragment(): NoteMarkdownFragment {
        return mNoteEditorFragmentPagerAdapter!!.getItem(1) as NoteMarkdownFragment
    }

    internal fun refreshMarkdownPreview() {
        mNoteEditorFragment?.refreshMarkdownPreview()
    }

    fun hideTabs() {
        mTabLayout!!.visibility = View.GONE
        mViewPager!!.isPagingEnabled = false
    }

    fun isPreviewTabSelected(): Boolean {
        return mNote != null && mNote!!.isMarkdownEnabled && mViewPager != null &&
            mViewPager!!.currentItem == INDEX_TAB_PREVIEW
    }

    fun isEditorBehindPreview(): Boolean = mViewPager?.currentItem == INDEX_TAB_PREVIEW

    fun isShowingHistoryRevision(): Boolean = mNoteEditorFragment?.isHistoryPreviewActive() == true

    fun showTabs() {
        mTabLayout!!.visibility = View.VISIBLE
        mViewPager!!.isPagingEnabled = true
    }

    // Keeps the saved flag in step with the tabs, so a restored editor shows the tabs the note has now.
    fun setMarkdownEnabled(enabled: Boolean) {
        isMarkdownEnabled = enabled
        mNote?.isMarkdownEnabled = enabled
        if (enabled) {
            showTabs()
        } else {
            val wasPreviewing = isPreviewEnabled || mViewPager?.currentItem == INDEX_TAB_PREVIEW
            val wasOnPreviewTab = mViewPager?.currentItem == INDEX_TAB_PREVIEW
            isPreviewEnabled = false
            mNote?.isPreviewEnabled = false
            if (wasOnPreviewTab) {
                mViewPager?.setCurrentItem(INDEX_TAB_EDIT, false)
            } else if (wasPreviewing && mNoteId != null) {
                mNoteEditorStreams?.setPreviewEnabled(mNoteId!!, false) { note ->
                    if (note != null) {
                        mNote = note
                    }
                }
            }
            hideTabs()
        }
        invalidateOptionsMenu()
    }

    /**
     * The editor cleared its search highlights, after typing, a ticked checkbox or a save that changed the content.
     * The bar has no matches left to step through, so it hides and stays hidden when the activity is restored.
     */
    fun onSearchMatchesCleared() {
        mSearchMatchesCleared = true

        if (!DisplayUtils.isLargeScreenLandscape(this)) {
            setSearchMatchBarVisible(false)
        }
    }

    fun setSearchMatchBarVisible(isVisible: Boolean) {
        if (mSearchMatchBar != null) {
            mSearchMatchBar!!.visibility = if (isVisible) View.VISIBLE else View.GONE
        }
    }

    /** The location of the current search match, or 0 when the search offsets held no match. */
    fun getCurrentSearchMatchIndexLocation(): Int {
        return mSearchMatchIndexes?.getOrNull(mSearchMatchIndex) ?: 0
    }

    /** What the editor and preview fragments are given on a first launch, read from [intent]. */
    private fun fragmentArguments(intent: Intent): Bundle {
        val arguments = Bundle()
        arguments.putString(NoteEditorFragment.ARG_ITEM_ID, mNoteId)
        arguments.putBoolean(
            NoteEditorFragment.ARG_IS_FROM_WIDGET,
            intent.getBooleanExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false)
        )
        arguments.putBoolean(
            NoteEditorFragment.ARG_NEW_NOTE,
            intent.getBooleanExtra(NoteEditorFragment.ARG_NEW_NOTE, false)
        )
        if (intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS)) {
            arguments.putString(
                NoteEditorFragment.ARG_MATCH_OFFSETS,
                intent.getStringExtra(NoteEditorFragment.ARG_MATCH_OFFSETS)
            )
        }
        arguments.putBundle(
            NoteEditorFragment.ARG_TYPING_STATE,
            intent.getBundleExtra(NoteEditorFragment.ARG_TYPING_STATE)
        )
        // Read once. A theme restart copies the extras into a new intent.
        intent.removeExtra(NoteEditorFragment.ARG_TYPING_STATE)
        return arguments
    }

    /** Shows the bar that steps through the search matches, and returns false when there are none to step through. */
    private fun setUpSearchMatchBar(intent: Intent): Boolean {
        if (mSearchMatchIndexes == null) {
            val matchOffsets = intent.getStringExtra(NoteEditorFragment.ARG_MATCH_OFFSETS)
            val matches: Array<String> =
                matchOffsets?.split("\\s+".toRegex())?.dropLastWhile { it.isEmpty() }?.toTypedArray()
                    ?: arrayOf()
            var matchesStart = arrayOfNulls<String>(matches.size / MATCH_INDEX_COUNT)

            // Get "start" item from matches.  The format is four space-separated integers that
            // represent the location of the match: "column token start length" ex: "1 3 3 7"
            var i = MATCH_INDEX_START
            var j = 0
            // Malformed offsets can leave a partial group at the end, which has no start to read.
            while (i < matches.size && j < matchesStart.size) {
                matchesStart[j] = matches[i]
                i += MATCH_INDEX_COUNT
                j++
            }

            // Remove duplicate items with linked hash set and linked list since full-text search
            // may return the same position more than once when parsing both title and content.
            matchesStart = LinkedHashSet(LinkedList(Arrays.asList(*matchesStart))).toTypedArray()
            mSearchMatchIndexes = IntArray(matchesStart.size)

            // Convert matches string array to integer array.
            for (k in matchesStart.indices) {
                mSearchMatchIndexes!![k] = Integer.parseInt(matchesStart[k])
            }
        }

        if (mSearchMatchIndexes!!.isEmpty()) {
            return false
        }

        mSearchMatchBar = findViewById(R.id.search_match_bar)
        mNumberPosition = findViewById(R.id.text_position)
        mNumberTotal = findViewById(R.id.text_total)
        mButtonPrevious = findViewById(R.id.button_previous)
        mButtonNext = findViewById(R.id.button_next)

        mButtonPrevious!!.setOnClickListener {
            if (mSearchMatchIndex > 0) {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.SEARCH_MATCH_TAPPED,
                    AnalyticsTracker.CATEGORY_SEARCH,
                    "search_match_tapped_previous"
                )
                mSearchMatchIndex--
                mNoteEditorFragment!!.scrollToMatch(mSearchMatchIndexes!![mSearchMatchIndex])
                Handler(Looper.getMainLooper()).postDelayed(
                    { updateSearchMatchBarStatus() },
                    resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
                )
            }
        }
        mButtonPrevious!!.setOnLongClickListener { v ->
            if (v.isHapticFeedbackEnabled) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }

            Toast.makeText(this@NoteEditorActivity, getString(R.string.previous), Toast.LENGTH_SHORT).show()
            true
        }

        mButtonNext!!.setOnClickListener {
            if (mSearchMatchIndex < mSearchMatchIndexes!!.size - 1) {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.SEARCH_MATCH_TAPPED,
                    AnalyticsTracker.CATEGORY_SEARCH,
                    "search_match_tapped_next"
                )
                mSearchMatchIndex++
                mNoteEditorFragment!!.scrollToMatch(mSearchMatchIndexes!![mSearchMatchIndex])
                Handler(Looper.getMainLooper()).postDelayed(
                    { updateSearchMatchBarStatus() },
                    resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
                )
            }
        }
        mButtonNext!!.setOnLongClickListener { v ->
            if (v.isHapticFeedbackEnabled) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }

            Toast.makeText(this@NoteEditorActivity, getString(R.string.next), Toast.LENGTH_SHORT).show()
            true
        }

        mNoteEditorFragment!!.scrollToMatch(mSearchMatchIndexes!![mSearchMatchIndex])
        setSearchMatchBarVisible(true)
        updateSearchMatchBarStatus()
        return true
    }

    // A page the editor selects itself is not the user's choice, so it must not change the note.
    private fun selectPageWithoutSaving(position: Int) {
        mIsSelectingPage = true
        mViewPager!!.currentItem = position
        mIsSelectingPage = false
    }

    // The launch's Markdown and Preview flags can come from an out of date list row.
    private fun showPageOfNote(note: Note) {
        if (note.isMarkdownEnabled != isMarkdownEnabled) {
            isMarkdownEnabled = note.isMarkdownEnabled
            if (isMarkdownEnabled) showTabs() else hideTabs()
        }

        // A page the user chose stays, unless the note has no Preview page.
        if (!mIsPageSettled || !isMarkdownEnabled) {
            // A search match stays on the Edit page, where it is highlighted.
            isPreviewEnabled = isMarkdownEnabled && note.isPreviewEnabled && !isSearchMatch
            selectPageWithoutSaving(if (isPreviewEnabled) INDEX_TAB_PREVIEW else INDEX_TAB_EDIT)
        }
        mIsPageSettled = true
    }

    private fun togglePreview() {
        val position = if (mViewPager!!.currentItem == INDEX_TAB_PREVIEW) INDEX_TAB_EDIT else INDEX_TAB_PREVIEW
        mViewPager!!.currentItem = position
        isPreviewEnabled = position == INDEX_TAB_PREVIEW

        if (mNoteId != null) {
            mNoteEditorStreams!!.setPreviewEnabled(mNoteId!!, position == INDEX_TAB_PREVIEW) { note ->
                if (note != null) {
                    mNote = note
                }
            }
        }
    }

    private fun updateSearchMatchBarStatus() {
        mNumberPosition!!.text = (mSearchMatchIndex + 1).toString()
        mNumberTotal!!.text = mSearchMatchIndexes!!.size.toString()
        mButtonPrevious!!.isEnabled = mSearchMatchIndex > 0
        mButtonNext!!.isEnabled = mSearchMatchIndex < mSearchMatchIndexes!!.size - 1
    }

    private class NoteEditorFragmentPagerAdapter(fm: FragmentManager, behavior: Int) :
        FragmentPagerAdapter(fm, behavior) {
        private val mFragments = ArrayList<Fragment?>()
        private val mTitles = ArrayList<String>()

        override fun getCount(): Int {
            return mFragments.size
        }

        override fun getItem(position: Int): Fragment {
            return mFragments[position]!!
        }

        override fun getItemPosition(`object`: Any): Int {
            return PagerAdapter.POSITION_NONE
        }

        override fun getPageTitle(position: Int): CharSequence {
            return mTitles[position]
        }

        fun addFragment(fragment: Fragment?, title: String) {
            mFragments.add(fragment)
            mTitles.add(title)
            notifyDataSetChanged()
        }
    }

    companion object {
        private const val STATE_TAB_EDIT = "TAB_EDIT"
        private const val STATE_TAB_PREVIEW = "TAB_PREVIEW"
        private const val STATE_MATCHES_INDEX = "MATCHES_INDEX"
        private const val STATE_MATCHES_LOCATIONS = "MATCHES_LOCATIONS"
        private const val STATE_MATCHES_CLEARED = "MATCHES_CLEARED"
        private const val STATE_ACCOUNT_EMAIL_KNOWN = "ACCOUNT_EMAIL_KNOWN"
        private const val STATE_PAGE_SETTLED = "PAGE_SETTLED"
        private const val STATE_ACCOUNT_EMAIL = "ACCOUNT_EMAIL"
        private const val INDEX_TAB_EDIT = 0
        private const val INDEX_TAB_PREVIEW = 1
        private const val SYNCED_CHIP_DISPLAY_MILLIS = 2_000L
        private const val CONFIRMATION_WAIT_MILLIS = 2_000L
        private const val LOGIN_CHECK_MILLIS = 1_000L
    }
}
