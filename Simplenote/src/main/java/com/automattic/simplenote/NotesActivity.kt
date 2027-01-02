package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityOptionsCompat
import androidx.core.os.BundleCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.GravityCompat
import androidx.core.view.MenuCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_NOTE
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_TAG
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_USER
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.EDITOR_NOTE_RESTORED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_NOTES_SEARCHED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_NOTE_CREATED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_NOTE_DELETED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_NOTE_OPENED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_TAG_VIEWED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_TRASH_EMPTIED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.LIST_TRASH_VIEWED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_SIGN_IN_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_SIGN_IN_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.USER_ACCOUNT_CREATED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.USER_SIGNED_IN
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.models.savesToSync
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SyncConnectionState
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.repositories.SyncStatusState
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SearchQueryBuilder.Companion.TAG_PREFIX
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.utils.AccessibilityUtils
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DisplayUtils.disableScreenshotsIfLocked
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.PendingShareStore
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.utils.TagsAdapter.Companion.ALL_NOTES_ID
import com.automattic.simplenote.utils.TagsAdapter.Companion.SETTINGS_ID
import com.automattic.simplenote.utils.TagsAdapter.Companion.TAGS_ID
import com.automattic.simplenote.utils.TagsAdapter.Companion.TRASH_ID
import com.automattic.simplenote.utils.TagsAdapter.Companion.UNTAGGED_NOTES_ID
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.UndoBarController
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.automattic.simplenote.utils.hasStoredLogin
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodeUnlockActivity
import javax.inject.Inject

@AndroidEntryPoint
class NotesActivity :
    ThemedAppCompatActivity(),
    NoteListFragment.Callbacks,
    User.StatusChangeListener,
    Simperium.OnUserCreatedListener,
    UndoBarController.UndoListener,
    NotesActivityStreams.Listener,
    NavigationTagsStream.Listener {
    @Inject
    lateinit var mNotesBucket: Bucket<Note>

    @Inject
    lateinit var mSimperium: Simperium
    private var mHasTappedNoteListWidgetButton = false
    private var mIsSettingsClicked = false
    private var mIsShowingMarkdown = false
    private var mIsTwoPane = false
    private var mIsTabletFullscreen = false
    private var mIsRestoringSearch = false
    private var mLinkedNoteRead: Job? = null
    // What mLinkedNoteRead reads, if a rebuild before it ends has to ask for that note again.
    private var mLinkedNoteBeingRead: String? = null
    private var mPaneNoteBeingRead: String? = null

    // A shared note that is stored but not open yet. Kept apart from mCurrentNote, which the pane's loads write.
    private var mSharedNote: Note? = null
    // With two panes, a note opened or typed into since the last share arrived keeps the pane.
    private var mIsShareSuperseded = false

    // True from the share flow's lock exemption until NoteEditorActivity is launched to clear it.
    // Reset in the same main-thread pass as the launch, so the onStop it causes keeps the exemption.
    private var mIsShareLockExemptionPending = false
    private var mIsNoteListAwaitingUnlock = false

    // Shares whose notes are still being created: a rejected login must not log out before them.
    private var mShareSaves = 0

    private var mMenu: Menu? = null
    // What a menu rebuild just emptied the search box of. Only held for the main loop message that rebuilds.
    private var mEmptiedSearchQuery: String? = null
    private var mUndoBarController: UndoBarController? = null
    private var mFragmentsContainer: View? = null
    private var mSearchView: SearchView? = null
    private var mSearchMenuItem: MenuItem? = null
    private var mNoteListFragment: NoteListFragment? = null
    private var mNoteEditorFragment: NoteEditorFragment? = null
    private var mCurrentNote: Note? = null
    private var mEmptyTrashMenuItem: MenuItem? = null
    private var mLastTrashedNoteCount: Int? = null
    private var mInvalidateOptionsMenuHandler: Handler? = Handler(Looper.getMainLooper())
    private val mInvalidateOptionsMenuRunnable = Runnable { invalidateOptionsMenu() }
    private val mUpdateOptionsMenuRunnable = Runnable { updateOptionsMenu() }

    // Menu drawer
    private var mDrawerLayout: DrawerLayout? = null
    private var mNavigationView: NavigationView? = null
    private var mNavigationMenu: Menu? = null
    private var mDrawerToggle: ActionBarDrawerToggle? = null
    private var mTagsAdapter: TagsAdapter? = null
    private var mSelectedTag: TagsAdapter.TagMenuItem? = null
    private var mRenderedTagSnapshot: List<Pair<String?, String>>? = null

    // Not a lambda in configureNavigationDrawer, which would renumber the classes the baseline profile names there.
    private val renamedTag: (String) -> String? = { getTagsUseCase.renamedTo(it) }

    // Only a fresh start or a new login opens the first note in the two-pane layout, once the list has notes: before
    // the first sync it is empty. A resume or a recreation keeps the note the pane already shows, which an open
    // history sheet would otherwise restore into.
    private var mIsFirstNotePending = false

    // The note of a link that asked for this activity, until onResume() opens it. Kept in the saved state rather than
    // read from the intent again, as the system restores the activity with the intent it was first started with.
    private var mLinkedNoteId: String? = null

    // Where the user was typing before the layout changed, for the editor that opens that note next.
    private var mTypingState: Bundle? = null

    // The pane's note of a screen rebuilt in a window with one pane, until it is opened again.
    private var mPaneNoteToReopen: String? = null

    // Set when the editor that asks for that note was above this activity, whose tag and search then stay.
    private var mKeepsNoteList = false

    // A rejected login waits until the note list is in front and asks once at a time: see onLoginRejected.
    private var mIsResumed = false
    private var mIsLoginScreenOpen = false
    private var mIsRejectedLoginPostponed = false
    private var mIsExportingUnsyncedNotes = false
    private var mIsCheckingUnsyncedNotes = false
    private var mIsLoggingOut = false
    private var mUnsyncedNotesDialog: AlertDialog? = null
    private var mAlreadyLoggedInDialog: AlertDialog? = null
    private var mLoginLinkWarning: AlertDialog? = null

    @Inject
    lateinit var getTagsUseCase: GetTagsUseCase

    @Inject
    lateinit var collaboratorsRepository: CollaboratorsRepository

    @Inject
    lateinit var tagsBucket: Bucket<Tag>

    @Inject
    lateinit var notesRepository: NotesRepository

    @Inject
    lateinit var syncStatusRepository: SyncStatusRepository

    @Inject
    lateinit var pendingShareStore: PendingShareStore

    private var mSyncStatusBanner: View? = null
    private var mSyncStatusBannerHeader: View? = null
    private var mSyncStatusBannerIcon: ImageView? = null
    private var mSyncStatusBannerText: TextView? = null
    private var mSyncStatusBannerChevron: ImageView? = null
    private var mSyncStatusBannerDetails: TextView? = null
    private var mIsSyncBannerExpanded = false
    private var mSyncBannerMessage = 0
    private var mNavigationTagsStream: NavigationTagsStream? = null
    private var mNotesActivityStreams: NotesActivityStreams? = null

    private val mPreferencesLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(StartActivityForResult()) { onPreferencesResult() }
    private val mEditNoteLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(StartActivityForResult()) { result -> onEditNoteResult(result) }
    private val mLoginLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(StartActivityForResult()) { result -> onLoginResult(result) }
    private val mExportUnsyncedLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(StartActivityForResult()) { result -> onExportUnsyncedResult(result) }
    private val mExportForLoginLinkLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(StartActivityForResult()) { result -> onExportForLoginLinkResult(result) }

    override fun onCreate(savedInstanceState: Bundle?) {
        WidgetUtils.dropUnreadableWidgetClicks(intent)
        mIsTwoPane = DisplayUtils.isTwoPane(this)
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    if (f is NoteListFragment || f is NoteEditorFragment) {
                        applyPaneLayoutParams(f, v, DisplayUtils.isTwoPane(this@NotesActivity))
                    }
                }
            },
            false
        )
        super.onCreate(savedInstanceState)

        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(this@NotesActivity))
        AppLog.add(Type.SCREEN, "Created (NotesActivity)")
        setContentView(R.layout.activity_notes)
        tellPaneAboutKeyboard()
        // A rebuilt screen starts out visible. Only here: hiding on a resume would take the focus from a field being
        // typed in.
        if (isUnlockPending()) {
            setNoteListHidden(true)
        }

        mFragmentsContainer = findViewById(R.id.note_fragment_container)

        mNotesActivityStreams = NotesActivityStreams(notesRepository, lifecycleScope)
        mNotesActivityStreams!!.start(lifecycle, this)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        configureSyncStatusBanner()
        showWhileNotesAreNotSaved(findViewById(R.id.not_saved_banner), mNotesBucket) { note ->
            onNoteSelected(note.simperiumKey, null, note.isMarkdownEnabled, note.isPreviewEnabled)
        }
        configureNavigationDrawer(toolbar)
        mIsFirstNotePending = savedInstanceState?.getBoolean(STATE_FIRST_NOTE_PENDING) ?: true
        mIsLoginScreenOpen = savedInstanceState?.getBoolean(STATE_LOGIN_SCREEN_OPEN) ?: false
        mLinkedNoteId = if (savedInstanceState == null) {
            intent.getStringExtra(KEY_OPEN_NOTE_ID)
        } else {
            savedInstanceState.getString(STATE_LINKED_NOTE_ID)
        }
        // Read once. A theme restart copies the extras into a new intent, which would open the note again.
        intent.removeExtra(KEY_OPEN_NOTE_ID)
        mKeepsNoteList = savedInstanceState?.getBoolean(STATE_KEEP_NOTE_LIST) ?: false
        // A note that waits to be opened is saved for any layout. A pane restores the one it showed itself.
        mPaneNoteToReopen = savedInstanceState?.getString(STATE_WAITING_NOTE_ID)
            ?: savedInstanceState?.getString(STATE_PANE_NOTE_ID)?.takeUnless { DisplayUtils.isTwoPane(this) }
        mTypingState = if (savedInstanceState == null) {
            intent.getBundleExtra(NoteEditorFragment.ARG_TYPING_STATE)
        } else {
            savedInstanceState.getBundle(STATE_TYPING_STATE)
                ?.takeIf { mPaneNoteToReopen != null || mLinkedNoteId != null }
        }
        intent.removeExtra(NoteEditorFragment.ARG_TYPING_STATE)
        mNavigationTagsStream = NavigationTagsStream(
            getTagsUseCase,
            lifecycleScope
        )
        mNavigationTagsStream!!.start(
            lifecycle,
            { PrefUtils.getBoolPref(this, PrefUtils.PREF_SORT_TAGS_ALPHA) },
            this
        )

        if (savedInstanceState == null) {
            mNoteListFragment = NoteListFragment()
            val fragmentTransaction = supportFragmentManager.beginTransaction()
            fragmentTransaction.add(R.id.note_fragment_container, mNoteListFragment!!, TAG_NOTE_LIST)
            fragmentTransaction.commit()
        } else {
            mHasTappedNoteListWidgetButton = savedInstanceState.getBoolean(STATE_NOTE_LIST_WIDGET_BUTTON_TAPPED)
            mNoteListFragment = supportFragmentManager.findFragmentByTag(TAG_NOTE_LIST) as NoteListFragment?
        }

        mIsTabletFullscreen = mNoteListFragment!!.isHidden

        val restoredPane = supportFragmentManager.findFragmentByTag(TAG_NOTE_EDITOR) as NoteEditorFragment?
        if (DisplayUtils.isTwoPane(this)) {
            if (restoredPane != null) {
                mNoteEditorFragment = restoredPane
            } else {
                addEditorFragment()
            }
        } else if (restoredPane != null) {
            // The system restores the pane in any layout, but only two panes load a note into it.
            dismissPaneSheets()
            supportFragmentManager.beginTransaction().remove(restoredPane).commitNow()
            mIsTabletFullscreen = false
        }

        // enable ActionBar app icon to behave as action to toggle nav drawer
        val actionBar = supportActionBar
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true)
            actionBar.setHomeButtonEnabled(true)

            // Add loading indicator to show when indexing
            val progressBar = layoutInflater
                .inflate(R.layout.progressbar_toolbar, toolbar, false) as ProgressBar
            actionBar.setDisplayShowCustomEnabled(true)
            actionBar.setCustomView(progressBar)
            setToolbarProgressVisibility(false)
        }

        mUndoBarController = UndoBarController(this)

        // Creates 'Welcome' note
        checkForFirstLaunch()

        if (savedInstanceState == null) {
            checkForSharedContent(intent)
        } else {
            // Handled when it arrived. A theme restart would copy it into a new intent.
            intent.removeExtra(Intent.EXTRA_TEXT)
        }

        mSimperium.setOnUserCreatedListener(this)
        mSimperium.setUserStatusChangeListener(this)
    }

    private fun configureSyncStatusBanner() {
        mSyncStatusBanner = findViewById(R.id.sync_status_banner)
        mSyncStatusBannerHeader = findViewById(R.id.sync_status_banner_header)
        mSyncStatusBannerIcon = findViewById(R.id.sync_status_banner_icon)
        mSyncStatusBannerText = findViewById(R.id.sync_status_banner_text)
        mSyncStatusBannerChevron = findViewById(R.id.sync_status_banner_chevron)
        mSyncStatusBannerDetails = findViewById(R.id.sync_status_banner_details)

        mSyncStatusBannerHeader?.setOnClickListener {
            mIsSyncBannerExpanded = !mIsSyncBannerExpanded
            updateSyncBannerExpansion()
        }

        renderSyncStatusBanner(syncStatusRepository.syncState.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var shown: SyncStatusState? = null
                var shownAt = 0L
                syncStatusRepository.syncState.collectLatest { state ->
                    // Only the count waits. A newer state starts the wait again, which still ends at the same time.
                    val last = shown
                    if (last != null && last.connectionState == state.connectionState &&
                        (last.pendingCount == 0) == (state.pendingCount == 0)
                    ) {
                        delay(shownAt + SYNC_COUNT_INTERVAL_MILLIS - SystemClock.uptimeMillis())
                    }
                    renderSyncStatusBanner(state)
                    shown = state
                    shownAt = SystemClock.uptimeMillis()
                }
            }
        }
    }

    private fun renderSyncStatusBanner(state: SyncStatusState) {
        val banner = mSyncStatusBanner ?: return
        if (!state.shouldShowBanner) {
            mIsSyncBannerExpanded = false
            banner.visibility = View.GONE
            // So that the same words are new, and announced, the next time the banner shows.
            mSyncStatusBannerText?.text = ""
            mSyncStatusBannerDetails?.visibility = View.GONE
            mSyncStatusBannerChevron?.rotation = 0f
            return
        }

        banner.visibility = View.VISIBLE
        val isOffline = state.connectionState == SyncConnectionState.OFFLINE
        val pendingCount = state.pendingCount
        // Nothing is sent without an accepted login, so nothing is syncing and there are no details to give.
        val isHeld = !isOffline && userIsUnauthorized()

        val headerBgAttr = if (isOffline) R.attr.syncOfflineSurfaceColor else R.attr.colorSecondaryContainer
        val detailsBgAttr = if (isOffline) R.attr.syncOfflineDetailsSurfaceColor else R.attr.colorSurfaceContainerLow
        val textColorAttr = if (isOffline) R.attr.syncOfflineOnSurfaceColor else R.attr.colorOnSurface
        val iconColorAttr = if (isOffline) R.attr.syncOfflineIconColor else R.attr.colorOnSecondaryContainer

        val headerBg = ThemeUtils.getColorFromAttribute(this, headerBgAttr)
        val detailsBg = ThemeUtils.getColorFromAttribute(this, detailsBgAttr)
        val textColor = ThemeUtils.getColorFromAttribute(this, textColorAttr)
        val iconColor = ThemeUtils.getColorFromAttribute(this, iconColorAttr)

        mSyncStatusBannerHeader?.setBackgroundColor(headerBg)
        mSyncStatusBannerDetails?.setBackgroundColor(detailsBg)
        mSyncStatusBannerText?.setTextColor(textColor)
        mSyncStatusBannerDetails?.setTextColor(textColor)
        val icon = if (isOffline || isHeld) R.drawable.ic_cloud_off_16dp else R.drawable.ic_sync_16dp
        mSyncStatusBannerIcon?.setImageResource(icon)
        mSyncStatusBannerIcon?.imageTintList = ColorStateList.valueOf(iconColor)
        mSyncStatusBannerChevron?.imageTintList = ColorStateList.valueOf(textColor)

        val message = when {
            isOffline && pendingCount > 0 -> R.plurals.sync_banner_offline_pending
            isOffline -> R.string.sync_banner_offline
            isHeld -> R.string.sync_status_pending
            else -> R.plurals.sync_banner_syncing
        }
        val bannerText = when (message) {
            R.plurals.sync_banner_offline_pending, R.plurals.sync_banner_syncing ->
                resources.getQuantityString(message, pendingCount, pendingCount)
            else -> getString(message)
        }
        mSyncStatusBannerText?.let {
            if (it.text.toString() != bannerText) {
                // A new count alone isn't read out: a large sync would not stop talking.
                it.accessibilityLiveRegion = if (it.text.isNotEmpty() && message == mSyncBannerMessage) {
                    View.ACCESSIBILITY_LIVE_REGION_NONE
                } else {
                    View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                it.text = bannerText
            }
        }
        mSyncBannerMessage = message
        mSyncStatusBannerDetails?.setText(
            if (isOffline) R.string.sync_banner_offline_details else R.string.sync_banner_syncing_details
        )

        if (isHeld) mIsSyncBannerExpanded = false
        mSyncStatusBannerHeader?.isClickable = !isHeld
        mSyncStatusBannerChevron?.visibility = if (isHeld) View.GONE else View.VISIBLE
        updateSyncBannerExpansion()
    }

    private fun updateSyncBannerExpansion() {
        mSyncStatusBannerDetails?.visibility = if (mIsSyncBannerExpanded) View.VISIBLE else View.GONE
        mSyncStatusBannerChevron?.rotation = if (mIsSyncBannerExpanded) 180f else 0f
        mSyncStatusBannerHeader?.let { header ->
            val action = if (mIsSyncBannerExpanded) R.string.sync_banner_collapse else R.string.sync_banner_expand
            ViewCompat.setStateDescription(header, if (header.isClickable) getString(action) else null)
        }
    }

    override fun onNewIntent(intent: Intent) {
        WidgetUtils.dropUnreadableWidgetClicks(intent)
        super.onNewIntent(intent)
        intent.getStringExtra(KEY_OPEN_NOTE_ID)?.let {
            mLinkedNoteId = it
            mTypingState = intent.getBundleExtra(NoteEditorFragment.ARG_TYPING_STATE)
            mKeepsNoteList = intent.getBooleanExtra(KEY_KEEP_NOTE_LIST, false)
        }
        checkForSharedContent(intent)
    }

    override fun onResume() {
        super.onResume()
        mIsResumed = true
        val intent = this.intent

        // The editor can come and go without stopping this screen.
        showNoteListIfUnlocked()

        // Settings takes over Simperium's one status listener and does not give it back.
        mSimperium.setUserStatusChangeListener(this)

        // E.g. a login link for the same account logged in again while the note list was away.
        if (mUnsyncedNotesDialog?.isShowing == true && !isLoginRejected()) {
            mUnsyncedNotesDialog?.dismiss()
        }

        savePendingShares()

        // Ensure user has valid authorization
        if (userAuthenticationIsInvalid()) {
            if (isLoginRejected()) {
                mIsRejectedLoginPostponed = false
                onLoginRejected()
            } else {
                startLoginActivity()
            }

            if (intent.hasExtra(KEY_WIDGET_CLICK) && intent.extras != null &&
                BundleCompat.getSerializable(intent.extras!!, KEY_WIDGET_CLICK, Stat::class.java)
                == NOTE_WIDGET_SIGN_IN_TAPPED
            ) {
                AnalyticsTracker.track(
                    NOTE_WIDGET_SIGN_IN_TAPPED,
                    CATEGORY_WIDGET,
                    "note_widget_sign_in_tapped"
                )
            }

            if (intent.hasExtra(KEY_LIST_WIDGET_CLICK) && intent.extras != null &&
                BundleCompat.getSerializable(intent.extras!!, KEY_LIST_WIDGET_CLICK, Stat::class.java)
                == NOTE_LIST_WIDGET_SIGN_IN_TAPPED
            ) {
                AnalyticsTracker.track(
                    NOTE_LIST_WIDGET_SIGN_IN_TAPPED,
                    CATEGORY_WIDGET,
                    "note_list_widget_sign_in_tapped"
                )
            }
        }

        if (intent.getBooleanExtra(KEY_ALREADY_LOGGED_IN, false)) {
            intent.removeExtra(KEY_ALREADY_LOGGED_IN)
            showAlreadyLoggedInDialog()
        }

        if (intent.hasExtra(KEY_LIST_WIDGET_CLICK) && intent.extras != null) {
            if (BundleCompat.getSerializable(intent.extras!!, KEY_LIST_WIDGET_CLICK, Stat::class.java)
                == NOTE_LIST_WIDGET_TAPPED
            ) {
                AnalyticsTracker.track(
                    NOTE_LIST_WIDGET_TAPPED,
                    CATEGORY_WIDGET,
                    "note_list_widget_tapped"
                )
            } else if (BundleCompat.getSerializable(intent.extras!!, KEY_LIST_WIDGET_CLICK, Stat::class.java)
                == NOTE_LIST_WIDGET_BUTTON_TAPPED && !mHasTappedNoteListWidgetButton &&
                !RestoredNotes.isAwaitingSignIn(this)
            ) {
                mHasTappedNoteListWidgetButton = true
                AnalyticsTracker.track(
                    NOTE_LIST_WIDGET_BUTTON_TAPPED,
                    CATEGORY_WIDGET,
                    "note_list_widget_button_tapped"
                )
                AnalyticsTracker.track(
                    LIST_NOTE_CREATED,
                    CATEGORY_NOTE,
                    "note_list_widget"
                )
                intent.removeExtra(KEY_LIST_WIDGET_CLICK)
                getNoteListFragment().addNote("")
            }
        }

        disableScreenshotsIfLocked(this)

        // The legacy path re-added the note bucket listeners here; the change stream keeps
        // collecting, so lifting the addNote mute at the same point reproduces both the
        // suppression window and its in-resume expiry.
        mNotesActivityStreams!!.unmute()

        selectNewNoteIfNeeded()

        val ft = supportFragmentManager.beginTransaction()
        if (DisplayUtils.isTwoPane(this)) {
            if (mIsTabletFullscreen) {
                ft.hide(mNoteListFragment!!)
            } else {
                ft.show(mNoteListFragment!!)
            }
        } else {
            ft.show(mNoteListFragment!!)
        }
        ft.commitNow()

        val linkedNoteId = mLinkedNoteId
        if (linkedNoteId != null && !userAuthenticationIsInvalid()) {
            mLinkedNoteId = null
            mIsFirstNotePending = false
            SimplenoteLinkify.openNote(this, linkedNoteId, mKeepsNoteList)
            // Set after the call, which drops what an earlier read was for.
            mLinkedNoteBeingRead = linkedNoteId
        }

        // Waits for the passcode like any note selected with one pane. A note from a link has dropped it.
        val paneNoteId = mPaneNoteToReopen
        if (paneNoteId != null && !isUnlockPending() && !userAuthenticationIsInvalid()) {
            mPaneNoteToReopen = null
            openPaneNote(paneNoteId)
        }
    }

    private fun openPaneNote(noteId: String) {
        SimplenoteLinkify.openNote(this, noteId, true)
        // Set after the call, which drops what an earlier read was for.
        mPaneNoteBeingRead = noteId
    }

    private fun showAlreadyLoggedInDialog() {
        // An export result can bring the warning back before the first resume of a recreated list.
        if (mLoginLinkWarning?.isShowing == true) {
            return
        }

        val email = mSimperium.user.email
        val alreadyLoggedInText = HtmlCompat.fromHtml(
            getString(
                R.string.dialog_already_logged_in_message,
                "<b>$email</b>"
            ),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_already_logged_in_title)
            .setMessage(alreadyLoggedInText)
            .setPositiveButton(R.string.log_out, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        mAlreadyLoggedInDialog = dialog

        // The dialog stays open during the check, so that nothing is written behind it that the check would miss.
        var unsyncedNotesCheck: Job? = null
        dialog.setOnDismissListener { unsyncedNotesCheck?.cancel() }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { button ->
            button.isEnabled = false
            unsyncedNotesCheck = PreferencesStreams.hasUnsyncedNotes(
                lifecycleScope,
                notesRepository,
                unsyncedNotesCheck
            ) { hasUnsyncedNotes ->
                if (!dialog.isShowing) {
                    return@hasUnsyncedNotes
                }
                dialog.dismiss()
                if (hasUnsyncedNotes) {
                    showUnsyncedNotesDialog()
                } else {
                    logOutAndFinish()
                }
            }
        }
    }

    private fun showUnsyncedNotesDialog() {
        mAlreadyLoggedInDialog?.dismiss()
        mLoginLinkWarning = MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
            .setTitle(R.string.unsynced_notes)
            .setMessage(R.string.unsynced_notes_message)
            .setPositiveButton(R.string.log_out_anyway) { _, _ -> logOutAndFinish() }
            .setNeutralButton(R.string.export_unsynced_notes) { _, _ ->
                mExportForLoginLinkLauncher.launch(NotesExport.createDocumentIntent(this))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * The server rejected the login token, e.g. after a password change on another device. Logging out empties the
     * store, so it waits until the note list is in front, which leaves no editor open across the logout, and notes
     * that have not synced get the warning Settings gives. Every bucket reports the status and onResume checks it too,
     * so one check and one warning run at a time.
     */
    private fun onLoginRejected() {
        if (!mIsResumed || mIsLoginScreenOpen || mIsRejectedLoginPostponed || mIsExportingUnsyncedNotes ||
            mUnsyncedNotesDialog?.isShowing == true || mIsCheckingUnsyncedNotes || mShareSaves > 0
        ) {
            return
        }

        // The two-pane editor saves its text first, so that the check sees it.
        val paneSavesBeforeCheck = saveEditorPane()
        // A note saved during the check, e.g. a tag or a pin, can land in a row the check has already read.
        val savesBeforeCheck = mNotesBucket.savesToSync

        mIsCheckingUnsyncedNotes = true
        PreferencesStreams.hasUnsyncedNotes(lifecycleScope, notesRepository, null) { hasUnsyncedNotes ->
            mIsCheckingUnsyncedNotes = false
            // Another screen came on top during the check: onResume asks again.
            if (!mIsResumed || !isLoginRejected()) {
                return@hasUnsyncedNotes
            }
            // A share that couldn't be saved as a note would be lost too.
            val hasUnsavedShares = mSimperium.user.hasStoredLogin() && pendingShareStore.all().isNotEmpty()
            if (hasUnsyncedNotes || hasUnsavedShares) {
                showRejectedLoginWarning()
                return@hasUnsyncedNotes
            }

            val isPaneSaved = saveEditorPane() != paneSavesBeforeCheck
            // A write under way is asked for before the saves are counted: once it is over, its save has been. Saves
            // are counted as they are made, however late the bucket stores them. No changes arrive from the server
            // while the login is rejected, so checking again ends.
            if (isPaneSaved || notesRepository.hasUnfinishedWrites() || mNotesBucket.savesToSync != savesBeforeCheck ||
                mNotesBucket.hasUnstoredChanges()
            ) {
                onLoginRejected()
            } else {
                logOutAfterRejectedLogin()
            }
        }
    }

    // Returns the two-pane editor's save count, or null without a two-pane editor.
    private fun saveEditorPane(): Int? = if (DisplayUtils.isTwoPane(this)) {
        mNoteEditorFragment?.saveNoteNow()
    } else {
        null
    }

    private fun showRejectedLoginWarning() {
        mUnsyncedNotesDialog = MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
            .setTitle(R.string.unsynced_notes)
            .setMessage(R.string.unsynced_notes_message)
            .setPositiveButton(R.string.log_out_anyway) { _, _ -> logOutAfterRejectedLogin() }
            .setNeutralButton(R.string.export_unsynced_notes) { _, _ ->
                mExportUnsyncedLauncher.launch(NotesExport.createDocumentIntent(this))
            }
            .setNegativeButton(R.string.cancel) { _, _ -> mIsRejectedLoginPostponed = true }
            .setOnCancelListener { mIsRejectedLoginPostponed = true }
            .show()
    }

    private fun onExportUnsyncedResult(result: ActivityResult) {
        // Without a file, onResume shows the warning again.
        exportUnsyncedNotes(result) { onLoginRejected() }
    }

    // Nothing else brings a login link's warning back, so every outcome of the export shows it again.
    private fun onExportForLoginLinkResult(result: ActivityResult) {
        val showWarningAgain = {
            // A login rejected meanwhile has its own warning.
            if (isLoginRejected()) onLoginRejected() else showUnsyncedNotesDialog()
        }
        if (!exportUnsyncedNotes(result, showWarningAgain)) {
            showWarningAgain()
        }
    }

    /** Returns false when the picker gave no file to write; [onWritten] then does not run. */
    private fun exportUnsyncedNotes(result: ActivityResult, onWritten: () -> Unit): Boolean {
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) {
            return false
        }

        val uri = data.data
        if (uri == null) {
            Toast.makeText(this, R.string.export_message_failure, Toast.LENGTH_SHORT).show()
            return false
        }

        // The warning waits for the file, so that a logout cannot empty the store while the export reads it.
        mIsExportingUnsyncedNotes = true
        val resolver = contentResolver
        val notesRepo = notesRepository
        val cache = cacheDir
        PreferencesStreams.exportNotes(
            lifecycleScope,
            export = { NotesExport.write(resolver, uri, true, notesRepo, cache) },
            onToast = { exportResult ->
                mIsExportingUnsyncedNotes = false
                val message = when (exportResult) {
                    is PreferencesStreams.ExportResult.Success -> R.string.export_message_success
                    PreferencesStreams.ExportResult.Failure -> R.string.export_message_failure
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                onWritten()
            },
        )
        return true
    }

    private fun logOutAfterRejectedLogin() {
        // The login may be accepted again by the time Log out anyway is tapped.
        if (!isLoginRejected()) {
            return
        }

        if (isStoreInUse()) {
            mIsRejectedLoginPostponed = true
            return
        }

        // Without a note, the two-pane editor cannot save the old account's text after the logout.
        showDetailPlaceholder()
        startLoginActivity()
    }

    private fun logOutAndFinish() {
        if (mIsLoggingOut || isStoreInUse()) {
            return
        }
        mIsLoggingOut = true
        AuthUtils.logOut(this) {
            mIsLoggingOut = false
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    // Logout empties the store, so an import that saves to it or an export that reads it has to finish first.
    private fun isStoreInUse(): Boolean {
        val message = when {
            PreferencesStreams.isImportRunning -> R.string.import_in_progress_log_out
            PreferencesStreams.isExportRunning -> R.string.export_in_progress_log_out
            else -> return false
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        return true
    }

    override fun onPause() {
        super.onPause() // Always call the superclass method first
        mIsResumed = false
        // Closed before the share's note is saved: the next screen resumes ahead of onStop. This runs after super,
        // so the lock still counts this pause as exempt.
        if (isFinishing) {
            clearShareLockExemption()
        }
        AppLog.add(Type.SCREEN, "Paused (NotesActivity)")
    }

    override fun onStop() {
        // Leaving (Home, app switch, screen off) before the share's note save lands: the save
        // will not open the editor while stopped, so the exemption would outlive the share.
        if (!isChangingConfigurations) {
            clearShareLockExemption()
        }
        super.onStop()
    }

    // Above the drawer, which consumes the insets. They go on as they would without a listener.
    private fun tellPaneAboutKeyboard() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, windowInsets ->
            mNoteEditorFragment?.onKeyboardVisibilityReported(windowInsets.isVisible(WindowInsetsCompat.Type.ime()))
            ViewCompat.onApplyWindowInsets(view, windowInsets)
        }
    }

    override fun onDestroy() {
        // A share whose note save had not landed loses its callback with this instance (and a
        // recreated instance does not re-run the share), so the editor will never open.
        clearShareLockExemption()
        mInvalidateOptionsMenuHandler?.removeCallbacks(mInvalidateOptionsMenuRunnable)
        mInvalidateOptionsMenuHandler?.removeCallbacks(mUpdateOptionsMenuRunnable)
        // A recreated activity shows the warning again when it resumes.
        mUnsyncedNotesDialog?.dismiss()
        mAlreadyLoggedInDialog?.dismiss()
        mLoginLinkWarning?.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_NOTE_LIST_WIDGET_BUTTON_TAPPED, mHasTappedNoteListWidgetButton)
        outState.putBoolean(STATE_FIRST_NOTE_PENDING, mIsFirstNotePending)
        outState.putBoolean(STATE_LOGIN_SCREEN_OPEN, mIsLoginScreenOpen)
        val linkedNoteId = mLinkedNoteId ?: mLinkedNoteBeingRead
        val paneNoteId = mPaneNoteToReopen ?: mPaneNoteBeingRead
        outState.putString(STATE_LINKED_NOTE_ID, linkedNoteId)
        outState.putBoolean(STATE_KEEP_NOTE_LIST, mKeepsNoteList)
        outState.putString(STATE_WAITING_NOTE_ID, mSharedNote?.simperiumKey ?: paneNoteId)
        outState.putString(
            STATE_PANE_NOTE_ID,
            (mNoteEditorFragment?.readingNoteKey ?: mCurrentNote?.simperiumKey)?.takeIf { mIsTwoPane }
        )
        outState.putBundle(
            STATE_TYPING_STATE,
            if (linkedNoteId != null || paneNoteId != null) mTypingState else mNoteEditorFragment?.typingState()
        )
        super.onSaveInstanceState(outState)
    }

    override fun setTitle(title: CharSequence?) {
        if (supportActionBar != null) {
            supportActionBar!!.setTitle(title)
        }
    }

    private val mCloseFindBarOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            mNoteEditorFragment?.closeInNoteFind()
        }
    }

    /** For the pane's find bar, see [NoteEditorFragment]. */
    fun setFindBarClosesOnBack(isClosedByBack: Boolean) {
        mCloseFindBarOnBack.isEnabled = isClosedByBack
    }

    private val mCloseDrawerOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            mDrawerLayout!!.closeDrawer(GravityCompat.START)
        }
    }

    override fun onActionModeCreated() {
        mDrawerLayout!!.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
    }

    override fun onActionModeDestroyed() {
        if (mSearchMenuItem != null && !mSearchMenuItem!!.isActionViewExpanded) {
            mDrawerLayout!!.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        }
    }

    private fun getIconSelector(): ColorStateList {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked), // checked
            intArrayOf(-android.R.attr.state_checked) // unchecked
        )

        val colors = intArrayOf(
            ThemeUtils.getColorFromAttribute(this@NotesActivity, R.attr.colorAccent),
            ThemeUtils.getColorFromAttribute(this@NotesActivity, R.attr.toolbarIconColor)
        )

        return ColorStateList(states, colors)
    }

    private fun getTextSelector(): ColorStateList {
        val states = arrayOf(
            intArrayOf(-android.R.attr.state_enabled), // disabled
            intArrayOf(android.R.attr.state_checked), // checked
            intArrayOf(-android.R.attr.state_checked) // unchecked
        )

        val colors = intArrayOf(
            resources.getColor(R.color.text_title_disabled, theme),
            ThemeUtils.getColorFromAttribute(this@NotesActivity, R.attr.colorAccent),
            ThemeUtils.getColorFromAttribute(this@NotesActivity, R.attr.colorOnSurface)
        )

        return ColorStateList(states, colors)
    }

    private fun configureNavigationDrawer(toolbar: Toolbar) {
        val iconSelector = getIconSelector()
        val textSelector = getTextSelector()
        mDrawerLayout = findViewById(R.id.drawer_layout)
        val navigationView = findViewById<NavigationView>(R.id.navigation_view)
        mNavigationView = navigationView
        updateNavigationDrawerWidth()
        navigationView.setItemIconTintList(iconSelector)
        navigationView.setItemTextColor(textSelector)
        navigationView.setNavigationItemSelectedListener { item ->
            mDrawerLayout!!.closeDrawer(GravityCompat.START)

            if (item.itemId == SETTINGS_ID) {
                AnalyticsTracker.track(
                    LIST_TAG_VIEWED,
                    CATEGORY_TAG,
                    "selected_tag_in_navigation_drawer",
                    HashMap<String, String>(1).apply {
                        put("tag", "settings")
                    }
                )
                mIsSettingsClicked = true
                false
            } else {
                mSelectedTag = mTagsAdapter!!.getTagFromItem(item)
                filterListBySelectedTag()
                true
            }
        }

        mNavigationMenu = navigationView.menu
        mRenderedTagSnapshot = null
        mNavigationMenu!!.add(GROUP_PRIMARY, ALL_NOTES_ID, Menu.NONE, getString(R.string.all_notes))
            .setIcon(R.drawable.ic_notes_24dp).setCheckable(true)
        mNavigationMenu!!.add(GROUP_PRIMARY, TRASH_ID, Menu.NONE, getString(R.string.trash))
            .setIcon(R.drawable.ic_trash_24dp).setCheckable(true)
        mNavigationMenu!!.add(GROUP_PRIMARY, SETTINGS_ID, Menu.NONE, getString(R.string.settings))
            .setIcon(R.drawable.ic_settings_24dp).setCheckable(false)
        mTagsAdapter = TagsAdapter(this, renamedTag)

        if (mSelectedTag == null) {
            mSelectedTag = mTagsAdapter!!.getDefaultItem()
        }

        mDrawerToggle = object : ActionBarDrawerToggle(
            this,
            mDrawerLayout!!,
            toolbar,
            R.string.open_drawer,
            R.string.close_drawer
        ) {
            override fun onDrawerClosed(view: View) {
                mCloseDrawerOnBack.isEnabled = false
                invalidateOptionsMenu()

                if (mIsSettingsClicked) {
                    val intent = Intent(this@NotesActivity, PreferencesActivity::class.java)
                    mPreferencesLauncher.launch(intent)
                    mIsSettingsClicked = false
                }
            }

            override fun onDrawerOpened(drawerView: View) {
                mCloseDrawerOnBack.isEnabled = true
            }

            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                super.onDrawerSlide(drawerView, 0f)
            }
        }

        mDrawerLayout!!.addDrawerListener(mDrawerToggle!!)
    }

    private fun updateNavigationDrawerWidth() {
        val navigationView = mNavigationView ?: return
        navigationView.layoutParams.width = ThemeUtils.getOptimalDrawerWidth(this)
        navigationView.requestLayout()
    }

    // The New Note button, and the room the list leaves for it. Trash has neither, and nor does a search.
    private fun updateNewNoteButton(isSearching: Boolean) {
        val show = !isSearching && mSelectedTag?.id != TRASH_ID.toLong()
        mNoteListFragment?.setFloatingActionButtonVisible(show)
        mNoteListFragment?.showListPadding(show)
    }

    private fun filterListBySelectedTag() {
        applySelectedTagFilter(trackSelection = true, revealList = true, fromNavSelect = true)
    }

    private fun reconcileSelectedTagAfterResume() {
        applySelectedTagFilter(trackSelection = true, revealList = false, fromNavSelect = false, isRecheck = true)
    }

    // Returns whether the list should open its first note. Asking with notes in the list settles it.
    fun takePendingFirstNote(hasNotes: Boolean): Boolean {
        if (isShareOnItsWay()) {
            return false
        }
        // A note that waits for the unlock goes before the list's first one.
        if (mPaneNoteToReopen != null) {
            return false
        }

        val isPending = mIsFirstNotePending
        if (hasNotes) {
            mIsFirstNotePending = false
        }
        return isPending
    }

    // Keeps the read of a link's note, which opens it when it ends. Another link ends it, and so does a note the
    // user taps, makes or shares, but not one that the list picks by itself, which would drop the link. They also
    // end the wait of a note to reopen.
    fun replaceLinkedNoteRead(read: Job?) {
        mPaneNoteToReopen = null
        mLinkedNoteRead?.cancel()
        mLinkedNoteRead = read
        mLinkedNoteBeingRead = null
        mPaneNoteBeingRead = null
    }

    // A note was opened or typed into. Neither the list being read nor the start's opens its first note over it.
    fun endListPick() {
        mIsFirstNotePending = false
        mNoteListFragment?.endPick()
        if (DisplayUtils.isTwoPane(this)) {
            mSharedNote = null
            mIsShareSuperseded = true
        }
    }

    private fun isShareOnItsWay(): Boolean =
        DisplayUtils.isTwoPane(this) && !mIsShareSuperseded && (mShareSaves > 0 || mSharedNote != null)

    private fun onShareSaveStarted() {
        mShareSaves++
        mIsShareSuperseded = false
        // A first note the list is about to open would go over the shared one.
        mNoteListFragment?.endPick()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isOnPaneNote(event)) {
            endListPick()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun isOnPaneNote(event: MotionEvent): Boolean {
        val editor = mNoteEditorFragment?.takeIf { it.isShowingNote() } ?: return false
        if (!DisplayUtils.isTwoPane(this) ||
            mDrawerLayout?.isDrawerVisible(GravityCompat.START) == true
        ) {
            return false
        }

        val bounds = Rect()
        return editor.view?.getGlobalVisibleRect(bounds) == true && bounds.contains(event.x.toInt(), event.y.toInt())
    }

    private fun refreshSelectedTagAfterChange() {
        applySelectedTagFilter(trackSelection = false, revealList = false, fromNavSelect = false)
    }

    private fun applySelectedTagFilter(
        trackSelection: Boolean,
        revealList: Boolean,
        fromNavSelect: Boolean,
        isRecheck: Boolean = false,
    ) {
        mSelectedTag = mTagsAdapter!!.rebindSelection(mSelectedTag).item
        val selectedMenuItem = mNavigationMenu!!.findItem(mSelectedTag!!.id.toInt())

        if (selectedMenuItem != null) {
            mSelectedTag = mTagsAdapter!!.getTagFromItem(selectedMenuItem)
        } else {
            mSelectedTag = mTagsAdapter!!.getDefaultItem()
        }

        checkEmptyListText(mSearchMenuItem != null && mSearchMenuItem!!.isActionViewExpanded)

        if (revealList && mNoteListFragment!!.isHidden) {
            val fragmentTransaction = supportFragmentManager.beginTransaction()
            fragmentTransaction.show(mNoteListFragment!!)
            fragmentTransaction.commitNowAllowingStateLoss()
        }

        updateNewNoteButton(isSearching = mSearchMenuItem?.isActionViewExpanded == true)

        if (fromNavSelect) {
            getNoteListFragment().refreshListFromNavSelect()
        } else {
            getNoteListFragment().refreshList(isRecheck = isRecheck)
        }

        val properties: Map<String, String>? = when (mSelectedTag!!.id.toInt()) {
            ALL_NOTES_ID -> hashMapOf("tag" to "all_notes")
            TRASH_ID -> hashMapOf("tag" to "trash")
            UNTAGGED_NOTES_ID -> hashMapOf("tag" to "untagged_notes")
            else -> null
        }

        if (trackSelection) {
            AnalyticsTracker.track(
                LIST_TAG_VIEWED,
                CATEGORY_TAG,
                "selected_tag_in_navigation_drawer",
                properties
            )
        }

        setSelectedTagActive()
    }

    private fun checkForFirstLaunch() {
        if (PrefUtils.getBoolPref(this, PrefUtils.PREF_FIRST_LAUNCH, true)) {
            // Create the welcome note
            mNotesActivityStreams!!.createWelcomeNote(getString(R.string.welcome_note))

            // The flags are written before the asynchronous save lands so onResume still sees
            // PREF_ACCOUNT_REQUIRED with the timing the legacy synchronous creation guaranteed.
            val preferences = PreferenceManager.getDefaultSharedPreferences(this)
            val editor = preferences.edit()
            editor.putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            editor.putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
            editor.apply()
        }
    }

    private fun checkForSharedContent(intent: Intent) {
        // Opened again from Recents, the activity gets the intent of a share that was handled when it arrived.
        val isFromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val hasShare = intent.hasExtra(Intent.EXTRA_TEXT) && !isFromRecents
        var text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        // Used once: a theme restart copies the extras into a new intent, which would save the share again.
        intent.removeExtra(Intent.EXTRA_TEXT)
        if (hasShare) {
            // Check share action
            val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()

            // Don't add the 'Note to self' subject or open the note if this was shared from a voice search
            val intentAction = StrUtils.notNullStr(intent.action)
            val isVoiceShare = intentAction == "com.google.android.gm.action.AUTO_SEND"
            if (!TextUtils.isEmpty(text)) {
                if (!TextUtils.isEmpty(subject) && !isVoiceShare) {
                    text = "$subject\n\n$text"
                }

                if (isLoggedOut()) {
                    keepShareUntilLogin(text!!)
                    return
                }

                // The exemption depends only on the intent, and the lock check runs at the
                // resume dispatch this same main-thread pass; it cannot wait for the note.
                if (!DisplayUtils.isTwoPane(this)) {
                    // Disable the lock screen when sharing content and opening NoteEditorActivity
                    // Lock screen activities are enabled again in NoteEditorActivity.onPause()
                    if (AppLockManager.getInstance().isAppLockFeatureEnabled()) {
                        AppLockManager.getInstance().getAppLock()!!.setExemptActivities(
                            arrayOf(
                                "com.automattic.simplenote.NotesActivity",
                                "com.automattic.simplenote.NoteEditorActivity"
                            ),
                            taskId
                        )
                        AppLockManager.getInstance().getAppLock()!!.setOneTimeTimeout(0)
                        mIsShareLockExemptionPending = true
                        // The exemption is for the shared note only: no named note, and none still waiting to open.
                        mLinkedNoteId = null
                        intent.removeExtra(KEY_OPEN_NOTE_ID)
                        mSharedNote = null
                        // No unlock screen comes up, so hide the list until the editor covers it.
                        setNoteListHidden(isPasscodeSet())
                    }
                }

                onShareSaveStarted()
                // Not for a share that waited since a logout, which is older than any link being read.
                replaceLinkedNoteRead(null)
                mNotesActivityStreams!!.createNoteFromShare(text!!, ::onShareSaveFailed) { note ->
                    onSharedNoteCreated(note)
                    onShareSaved()
                }
            }
        }
    }

    private fun onShareSaveFailed() {
        showShareNotSaved()
        // No editor will open, so with a passcode set the screen closes without showing the list.
        if (mIsShareLockExemptionPending && isPasscodeSet()) {
            finish()
        }
        clearShareLockExemption()
        onShareSaved()
    }

    private fun isPasscodeSet(): Boolean = AppLockManager.getInstance().getAppLock()?.isPasswordLocked() == true

    // With the passcode turned off, a leftover pending unlock is never answered.
    private fun isUnlockPending(): Boolean =
        isPasscodeSet() && AppLockManager.getInstance().getAppLock()?.isUnlockPending() == true

    // Started from here: the lock's own resume check would open it in the app's other task, if there is one.
    // onResume shows the list once it is answered.
    private fun showUnlockScreen() {
        val appLock = AppLockManager.getInstance().getAppLock()!!
        appLock.forcePasswordLock()
        // The share left no grace period, and the resume after the unlock needs one.
        appLock.setOneTimeTimeout(AbstractAppLock.DEFAULT_TIMEOUT_S)
        mIsNoteListAwaitingUnlock = true
        startActivity(Intent(this, PasscodeUnlockActivity::class.java))
    }

    private fun showNoteListIfUnlocked() {
        if (mIsShareLockExemptionPending || isFinishing) {
            return
        }
        val isAwaitingUnlock = isUnlockPending()
        if (!isAwaitingUnlock) {
            // Restored notes stay out of sight until their account has signed in.
            setNoteListHidden(RestoredNotes.isAwaitingSignIn(this))
        }
        mIsNoteListAwaitingUnlock = isAwaitingUnlock
    }

    // With several windows the unlock screen can open and close in another one, without a resume here.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity && mIsNoteListAwaitingUnlock) {
            showNoteListIfUnlocked()
            selectNewNoteIfNeeded()
        }
    }

    private fun setNoteListHidden(isHidden: Boolean) {
        mIsNoteListAwaitingUnlock = false
        findViewById<View>(R.id.drawer_layout).visibility = if (isHidden) View.INVISIBLE else View.VISIBLE
    }

    // Logged out, so the login screen comes next, whose logout empties the note store.
    private fun keepShareUntilLogin(text: String) {
        val isKept = pendingShareStore.add(text)
        val message = if (isKept) R.string.share_sign_in_required else R.string.share_error_create_note_failed
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    /** Saves what was shared while logged out in the account that has logged in since. */
    private fun savePendingShares() {
        // Also deletes the expired ones, so it comes first.
        val isNoneWaiting = pendingShareStore.all().isEmpty()
        if (pendingShareStore.takeExpired()) {
            showShareNotSaved()
        }
        if (isNoneWaiting || isLoggedOut()) {
            return
        }

        onShareSaveStarted()
        mNotesActivityStreams!!.createNotesFromPendingShares(pendingShareStore) { notes, hasFailed ->
            repeat(notes.size) { AnalyticsTracker.track(LIST_NOTE_CREATED, CATEGORY_NOTE, "external_share") }
            if (hasFailed) {
                showShareNotSaved()
            }
            // These didn't arrive right now, so they get no lock exemption, and with a passcode set no editor either:
            // it would open on top of the unlock screen.
            val appLock = AppLockManager.getInstance().getAppLock()
            if (notes.isNotEmpty() && appLock?.isPasswordLocked() != true) {
                selectSharedNote(notes.last())
            }
            onShareSaved()
        }
    }

    private fun showShareNotSaved() {
        Toast.makeText(this, R.string.share_error_create_note_failed, Toast.LENGTH_LONG).show()
    }

    private fun onShareSaved() {
        mShareSaves--
        // No shared note is coming after all, so the list gets to open its first one.
        if (DisplayUtils.isTwoPane(this) && mShareSaves == 0 && mSharedNote == null && mIsFirstNotePending) {
            mNoteListFragment?.refreshList()
        }
        if (isLoginRejected()) {
            onLoginRejected()
        }
    }

    private fun onSharedNoteCreated(note: Note) {
        AnalyticsTracker.track(
            LIST_NOTE_CREATED,
            CATEGORY_NOTE,
            "external_share"
        )
        selectSharedNote(note)
    }

    private fun selectSharedNote(note: Note) {
        if (DisplayUtils.isTwoPane(this) && mIsShareSuperseded) {
            return
        }
        setCurrentNote(note)
        mSharedNote = note

        // The legacy creation finished before onResume picked the selection flag up; when the
        // asynchronous save lands after onResume has already run, the selection happens here.
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            selectNewNoteIfNeeded()
        }
    }

    private fun selectNewNoteIfNeeded() {
        // With one pane, a note selected while the passcode is being asked for waits for the unlock. A share's
        // own editor, which skips the lock, does not.
        if (!DisplayUtils.isTwoPane(this) && isUnlockPending() && !mIsShareLockExemptionPending) {
            return
        }
        val note = mSharedNote
        if (note != null) {
            onNoteSelected(
                note.simperiumKey,
                null,
                note.isMarkdownEnabled,
                note.isPreviewEnabled
            )
            mSharedNote = null
            // This opened the share itself, not a note the user chose, so a second share on its way may follow.
            mIsShareSuperseded = false

            if (DisplayUtils.isTwoPane(this)) {
                // Rotated into the tablet's two-pane layout during the save: the note opens in
                // the pane, so NoteEditorActivity.onPause never runs to clear the exemption.
                val isUnlockDue = mIsShareLockExemptionPending && isPasscodeSet()
                clearShareLockExemption()
                if (isUnlockDue) {
                    showUnlockScreen()
                } else {
                    showNoteListIfUnlocked()
                }
            } else {
                mIsShareLockExemptionPending = false
                // Its editor has the note now. Here it would be the pane's note as soon as there is a pane.
                mCurrentNote = null
            }
        }
    }

    /**
     * Fails the share flow's lock exemption closed when NoteEditorActivity will not open to
     * clear it. Mirrors NoteEditorActivity.onPause.
     */
    private fun clearShareLockExemption() {
        if (!mIsShareLockExemptionPending) {
            return
        }
        mIsShareLockExemptionPending = false
        if (AppLockManager.getInstance().isAppLockFeatureEnabled()) {
            AppLockManager.getInstance().getAppLock()!!.clearExemption(taskId)
        }
    }

    @SuppressLint("RestrictedApi")
    private fun updateNavigationDrawerItems(tags: List<Tag>): TagsAdapter.SelectionUpdate {
        mTagsAdapter!!.submitList(tags)
        val selectionUpdate = mTagsAdapter!!.rebindSelection(mSelectedTag)
        mSelectedTag = selectionUpdate.item

        val tagSnapshot = tags.map { it.simperiumKey to it.name }
        if (tagSnapshot == mRenderedTagSnapshot) {
            setSelectedTagActive(rebind = false)
            return selectionUpdate
        }

        val menuBuilder = mNavigationMenu as? MenuBuilder
        menuBuilder?.stopDispatchingItemsChanged()
        try {
            mNavigationMenu!!.removeGroup(GROUP_SECONDARY)
            mNavigationMenu!!.removeGroup(GROUP_TERTIARY)

            val emptyTagsDivider = findViewById<View>(R.id.empty_tags_hint_divider)
            val emptyTagsHint = findViewById<View>(R.id.empty_tags_hint_text)

            val tagsHeader = mNavigationMenu!!.add(GROUP_SECONDARY, TAGS_ID, Menu.NONE, getString(R.string.tags))
                .setActionView(R.layout.drawer_action_edit).setEnabled(false)
            tagsHeader.actionView!!.findViewById<View>(R.id.edit).apply {
                AccessibilityUtils.setButtonRole(this)
                setOnClickListener {
                    startActivity(Intent(this@NotesActivity, TagsActivity::class.java))
                }
            }

            if (mTagsAdapter!!.getCountCustom() > 0) {
                for (i in 0 until mTagsAdapter!!.getCount()) {
                    val item = mTagsAdapter!!.getItem(i)
                    val id = item.id.toInt()

                    if (id >= 0) { // Custom tags have a positive ID.
                        mNavigationMenu!!.add(GROUP_SECONDARY, id, Menu.NONE, item.name).setCheckable(true)
                    }
                }

                mNavigationMenu!!.add(GROUP_TERTIARY, UNTAGGED_NOTES_ID, Menu.NONE, getString(R.string.untagged_notes))
                    .setIcon(R.drawable.ic_untagged_24dp).setCheckable(true)
                emptyTagsDivider.visibility = View.GONE
                emptyTagsHint.visibility = View.GONE
            } else {
                emptyTagsDivider.visibility = View.VISIBLE
                emptyTagsHint.visibility = View.VISIBLE
            }
            setSelectedTagActive(rebind = false)
            mRenderedTagSnapshot = tagSnapshot
        } finally {
            menuBuilder?.startDispatchingItemsChanged()
        }
        return selectionUpdate
    }

    @Suppress("UNUSED_PARAMETER")
    fun createNewNote(view: View?) {
        AnalyticsTracker.track(
            Stat.SEARCH_EMPTY_TAPPED,
            AnalyticsTracker.CATEGORY_SEARCH,
            "search_empty_tapped_new_note"
        )
        val rawQuery = if (isSearchQueryNotNull()) mSearchView!!.query.toString() else ""
        val parsedQuery = SearchQueryBuilder.parse(rawQuery)
        // Only tags there are: a half-typed operator must not make one, and an email would share the note. Read from
        // the bucket itself, so nothing is waited for and the note is made before the tap returns.
        val tags = parsedQuery.tags
            .filterNot { collaboratorsRepository.isValidCollaborator(it) || TagUtils.isTagMissing(tagsBucket, it) }
            .map { TagUtils.getCanonicalFromLexical(tagsBucket, it) ?: it }
        getNoteListFragment().createNewNote(parsedQuery.freeText, "new_note_search", tags)
    }

    private fun isSearchQueryNotNull(): Boolean = mSearchView != null && mSearchView!!.query != null

    private fun setSelectedTagActive(rebind: Boolean = true) {
        if (mSelectedTag == null) {
            mSelectedTag = mTagsAdapter!!.getDefaultItem()
        }

        if (rebind) {
            mSelectedTag = mTagsAdapter!!.rebindSelection(mSelectedTag).item
        }
        val selectedMenuItem = mNavigationMenu!!.findItem(mSelectedTag!!.id.toInt())

        if (selectedMenuItem != null) {
            selectedMenuItem.setChecked(true)
        } else {
            mNavigationMenu!!.findItem(ALL_NOTES_ID).setChecked(true)
        }

        setTitle(mSelectedTag!!.name)
    }

    override fun onNavigationTags(tags: List<Tag>, isInitial: Boolean) {
        val previousName = mSelectedTag?.name
        val selectionUpdate = updateNavigationDrawerItems(tags)
        if (selectionUpdate.isRenamed) {
            mNoteListFragment?.onSelectedTagRenamed(selectionUpdate.item.getFilter(), previousName)
        }
        mNoteListFragment?.onTagsChangedInSearch(tags.map { it.name }, previousName, selectionUpdate.item.getFilter())

        when (selectionUpdate.getFilterRefresh(isInitial)) {
            TagsAdapter.FilterRefresh.INITIAL -> reconcileSelectedTagAfterResume()
            TagsAdapter.FilterRefresh.AUTOMATIC -> refreshSelectedTagAfterChange()
            TagsAdapter.FilterRefresh.NONE -> {}
        }
    }

    val selectedTag: TagsAdapter.TagMenuItem
        get() {
            if (mSelectedTag == null) {
                mSelectedTag = mTagsAdapter!!.getDefaultItem()
            }

            return mSelectedTag!!
        }

    // Set trash action bar button enabled/disabled and icon based on deleted notes or not.
    fun updateTrashMenuItem() {
        if (mEmptyTrashMenuItem == null) {
            return
        }

        // The count is async. Keep the state already shown until it arrives, so list refreshes do
        // not blink the icon grey; onCreateOptionsMenu seeds a new item from the last known count.
        mNotesActivityStreams!!.trashedNoteCount { count ->
            mLastTrashedNoteCount = count
            val emptyTrashMenuItem = mEmptyTrashMenuItem ?: return@trashedNoteCount
            bindEmptyTrashMenuItem(emptyTrashMenuItem, count)
        }
    }

    // An unknown count renders disabled so the menu never shows an enabled action it has not verified.
    private fun bindEmptyTrashMenuItem(emptyTrashMenuItem: MenuItem, count: Int?) {
        if (count == null || count == 0) {
            emptyTrashMenuItem.setIcon(R.drawable.ic_trash_disabled_24dp)
            emptyTrashMenuItem.setEnabled(false)
        } else {
            emptyTrashMenuItem.setIcon(R.drawable.av_trash_empty_24dp)
            emptyTrashMenuItem.setEnabled(true)
        }
    }

    fun updateTrashMenuItem(shouldWaitForAnimation: Boolean) {
        if (shouldWaitForAnimation) {
            Handler(Looper.getMainLooper()).postDelayed(
                { updateTrashMenuItem() },
                resources.getInteger(R.integer.time_animation).toLong()
            )
        } else {
            updateTrashMenuItem()
        }
    }

    private fun addEditorFragment() {
        val fm = supportFragmentManager
        val ft = fm.beginTransaction()
        mNoteEditorFragment = NoteEditorFragment()
        ft.add(R.id.note_fragment_container, mNoteEditorFragment!!, TAG_NOTE_EDITOR)
        ft.commitAllowingStateLoss()
        fm.executePendingTransactions()
    }

    private fun applyPaneLayoutParams(fragment: Fragment, view: View, isTwoPane: Boolean) {
        val params = when {
            isTwoPane && fragment is NoteListFragment ->
                LinearLayout.LayoutParams(
                    DisplayUtils.getTwoPaneListWidthPx(this),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0f
                )
            isTwoPane && fragment is NoteEditorFragment ->
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            fragment is NoteListFragment ->
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0f
                )
            else -> return
        }
        view.layoutParams = params
    }

    private fun updatePaneLayoutParams() {
        val isTwoPane = DisplayUtils.isTwoPane(this)
        mNoteListFragment?.let { list ->
            list.view?.let { applyPaneLayoutParams(list, it, isTwoPane) }
        }
        mNoteEditorFragment?.let { editor ->
            editor.view?.let { applyPaneLayoutParams(editor, it, isTwoPane) }
        }
    }

    private fun userAccountRequired(): Boolean = PrefUtils.getBoolPref(this, PrefUtils.PREF_ACCOUNT_REQUIRED, false)

    /**
     * Checks for a previously valid user that is now not authenticated
     * Also checks if user account is required (added in version 1.5.6)
     *
     * @return true if user has invalid authorization
     */
    private fun userAuthenticationIsInvalid(): Boolean {
        val user = mSimperium.user
        val isNotAuthorized = user.status == User.Status.NOT_AUTHORIZED
        if (user.hasAccessToken() && isNotAuthorized) {
            AppLog.add(Type.ACCOUNT, "Access token not authorized")
            return true
        }
        if (userAccountRequired() && isNotAuthorized) {
            AppLog.add(Type.ACCOUNT, "Access token missing")
            return true
        }
        return false
    }

    // The server turned down a token the user still has. With no token the user is simply logged out.
    private fun isLoginRejected(): Boolean {
        val user = mSimperium.user
        return user.hasAccessToken() && user.status == User.Status.NOT_AUTHORIZED
    }

    /** No login is stored, and the app can't be used without one. */
    private fun isLoggedOut(): Boolean {
        val user = mSimperium.user
        return userAccountRequired() && user.status != User.Status.AUTHORIZED && !user.hasStoredLogin()
    }

    fun userIsUnauthorized(): Boolean = mSimperium.user.status == User.Status.NOT_AUTHORIZED

    fun setCurrentNote(note: Note?) {
        mCurrentNote = note
    }

    fun getNoteListFragment(): NoteListFragment = mNoteListFragment!!

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        val inflater = menuInflater
        inflater.inflate(R.menu.notes_list, menu)
        MenuCompat.setGroupDividerEnabled(menu, true)
        mMenu = menu

        mSearchMenuItem = menu.findItem(R.id.menu_search)
        mSearchView = mSearchMenuItem!!.actionView as SearchView?
        val searchEditFrame = mSearchView!!.findViewById<LinearLayout>(R.id.search_edit_frame)
        (searchEditFrame.layoutParams as LinearLayout.LayoutParams).leftMargin = 0

        updateSearchHint(NoteFilter.AllNotes)

        mSearchView!!.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                if (mSearchMenuItem!!.isActionViewExpanded) {
                    if (newText.isEmpty()) {
                        rememberEmptiedSearchQuery()
                    }
                    getNoteListFragment().searchNotes(newText, false)
                    checkEmptyListText(true)
                }

                return true
            }

            override fun onQueryTextSubmit(queryText: String): Boolean {
                getNoteListFragment().searchNotes(queryText, true)
                if (queryText.isNotBlank()) {
                    getNoteListFragment().addSearchItem(queryText, 0)
                }
                checkEmptyListText(true)
                return true
            }
        })

        mSearchMenuItem!!.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(menuItem: MenuItem): Boolean {
                mDrawerLayout!!.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
                getNoteListFragment().searchNotes("", false)
                updateSearchHint(getNoteListFragment().searchScope)

                if (DisplayUtils.isTwoPane(this@NotesActivity)) {
                    // A rebuilt menu opening the search again leaves the list as the user has it.
                    if (!mIsRestoringSearch) {
                        showHiddenNoteList(menu.findItem(R.id.menu_sidebar))
                    }
                    updateActionsForLargeLandscape(menu)
                }

                checkEmptyListText(true)

                // Hide floating action button and list bottom padding.
                if (mNoteListFragment != null) {
                    mNoteListFragment!!.setFloatingActionButtonVisible(false)
                    mNoteListFragment!!.showListPadding(false)
                }

                AnalyticsTracker.track(
                    LIST_NOTES_SEARCHED,
                    CATEGORY_NOTE,
                    "action_bar_search_tap"
                )
                return true
            }

            override fun onMenuItemActionCollapse(menuItem: MenuItem): Boolean {
                mDrawerLayout!!.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)

                if (DisplayUtils.isTwoPane(this@NotesActivity)) {
                    updateActionsForLargeLandscape(menu)
                }

                updateNewNoteButton(isSearching = false)

                mSearchView!!.setQuery("", false)
                checkEmptyListText(false)
                getNoteListFragment().clearSearch()
                return true
            }
        })

        mSearchMenuItem!!.setOnMenuItemClickListener {
            if (!mSearchMenuItem!!.isActionViewExpanded) {
                // Opening search updates the menu itself. A rebuild would close the search that is just opening.
                emptyDetailPane()
            }
            false
        }

        val deleteItem = menu.findItem(R.id.menu_delete)
        val trashItem = menu.findItem(R.id.menu_trash)

        // Show delete action only when note is in Trash.
        // Change trash action to restore when note is in Trash.
        if (mCurrentNote != null && mCurrentNote!!.isDeleted) {
            deleteItem.setVisible(true)
            trashItem.setTitle(R.string.restore)
        } else {
            deleteItem.setVisible(false)
            trashItem.setTitle(R.string.trash)
        }

        if (DisplayUtils.isTwoPane(this@NotesActivity)) {
            updateActionsForLargeLandscape(menu)
        } else {
            menu.findItem(R.id.menu_search).setVisible(true)
            menu.findItem(R.id.menu_share).setVisible(false)
            menu.findItem(R.id.menu_info).setVisible(false)
            menu.findItem(R.id.menu_undo).setVisible(false)
            menu.findItem(R.id.menu_redo).setVisible(false)
            menu.findItem(R.id.menu_checklist).setVisible(false)
            menu.findItem(R.id.menu_markdown_preview).setVisible(false)
            menu.findItem(R.id.menu_collaborators).setVisible(false)
            menu.findItem(R.id.menu_sidebar).setVisible(false)
            trashItem.setVisible(false)
            menu.findItem(R.id.menu_empty_trash).setVisible(false)
            menu.setGroupVisible(R.id.group_1, false)
            menu.setGroupVisible(R.id.group_2, false)
            menu.setGroupVisible(R.id.group_3, false)
        }

        if (mSelectedTag != null && mSelectedTag!!.id == TRASH_ID.toLong()) {
            mEmptyTrashMenuItem = menu.findItem(R.id.menu_empty_trash)
            mEmptyTrashMenuItem!!.setVisible(true)
            // invalidateOptionsMenu re-inflates the item with the XML (enabled) icon, so seed it from
            // the last known count; otherwise every menu rebuild would blink it grey until the count lands.
            bindEmptyTrashMenuItem(mEmptyTrashMenuItem!!, mLastTrashedNoteCount)

            updateTrashMenuItem(false)

            menu.findItem(R.id.menu_search).setVisible(false)
            menu.findItem(R.id.menu_undo).setVisible(false)
            menu.findItem(R.id.menu_redo).setVisible(false)
            menu.findItem(R.id.menu_checklist).setVisible(false)
        }

        DrawableUtils.tintMenuItemWithAttribute(this, menu.findItem(R.id.menu_search), R.attr.toolbarIconColor)

        restoreOpenSearch()

        if (mDrawerLayout != null && mSearchMenuItem != null) {
            mDrawerLayout!!.setDrawerLockMode(
                if (mSearchMenuItem!!.isActionViewExpanded) {
                    DrawerLayout.LOCK_MODE_LOCKED_CLOSED
                } else {
                    DrawerLayout.LOCK_MODE_UNLOCKED
                }
            )
        }

        return true
    }

    // A menu rebuild empties the old search box just before it calls onCreateOptionsMenu, in the same main loop
    // message. A box the user empties forgets the text before anything else runs.
    private fun rememberEmptiedSearchQuery() {
        val query = getNoteListFragment().searchQuery
        if (query.isNotEmpty()) {
            mEmptiedSearchQuery = query
            Handler(Looper.getMainLooper()).postAtFrontOfQueue { mEmptiedSearchQuery = null }
        }
    }

    // A rebuilt menu comes with a closed search view, and the old one goes without saying that it closed. Unless it is
    // opened again, the list would go on searching with nothing on screen to end it.
    private fun restoreOpenSearch() {
        val list = mNoteListFragment ?: return
        val searchMenuItem = mSearchMenuItem ?: return
        if (!list.isSearching || searchMenuItem.isActionViewExpanded) return

        val query = mEmptiedSearchQuery ?: list.searchQuery
        val openSearch = {
            mIsRestoringSearch = true
            searchMenuItem.expandActionView()
            mIsRestoringSearch = false
            mSearchView?.setQuery(query, false)
            mSearchView?.clearFocus()
            Unit
        }
        mNoteEditorFragment?.keepTypingDuring(openSearch) ?: openSearch()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (mDrawerToggle!!.onOptionsItemSelected(item)) {
            return true
        }

        val itemId = item.itemId

        if (itemId == R.id.menu_sidebar) {
            toggleSidebar(item)
            return true
        } else if (itemId == R.id.menu_markdown_preview) {
            endListPick()
            togglePreview(item)
            return true
        } else if (itemId == R.id.menu_delete) {
            endListPick()
            NoteUtils.showDialogDeletePermanently(this@NotesActivity, mCurrentNote)
            return true
        } else if (itemId == R.id.menu_trash) {
            endListPick()
            if (mNoteEditorFragment != null && mCurrentNote != null) {
                trashNote(mCurrentNote)
            }

            return true
        } else if (itemId == R.id.menu_empty_trash) {
            val alert = MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)

            alert.setTitle(R.string.empty_trash)
            alert.setMessage(R.string.confirm_empty_trash)
            alert.setNegativeButton(R.string.cancel, null)
            alert.setPositiveButton(R.string.empty) { _, _ ->
                // The menu rebuilt after the icon animation must not reseed from the pre-empty count.
                mLastTrashedNoteCount = 0
                // The pane's note is among those being purged: leave it before the purge's refreshes arrive.
                mNoteListFragment?.beginLocalRemoval(null)
                showDetailPlaceholder()
                mNotesActivityStreams!!.emptyTrash {
                    // The pane showed the placeholder before the purge; leave a note the user opened meanwhile.
                    if (mNoteListFragment?.hasSelection() != true) {
                        showDetailPlaceholder()
                    }
                }
                setIconAfterAnimation(item, R.drawable.ic_trash_disabled_24dp, R.string.empty_trash)
                AnalyticsTracker.track(
                    LIST_TRASH_EMPTIED,
                    CATEGORY_NOTE,
                    "overflow_menu"
                )
            }
            alert.show()
            return true
        } else if (itemId == android.R.id.home) {
            invalidateOptionsMenu()
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        if (DisplayUtils.isTwoPane(this@NotesActivity)) {
            updateActionsForLargeLandscape(menu)
        }

        val pinItem = menu.findItem(R.id.menu_pin)
        val shareItem = menu.findItem(R.id.menu_share)
        val historyItem = menu.findItem(R.id.menu_history)
        val publishItem = menu.findItem(R.id.menu_publish)
        val copyLinkItem = menu.findItem(R.id.menu_copy)
        val markdownItem = menu.findItem(R.id.menu_markdown)
        val markdownPreviewItem = menu.findItem(R.id.menu_markdown_preview)
        val collaboratorsItem = menu.findItem(R.id.menu_collaborators)

        if (mIsShowingMarkdown) {
            markdownPreviewItem.setIcon(R.drawable.av_visibility_off_on_24dp)
            markdownPreviewItem.setTitle(R.string.markdown_hide)
        } else {
            markdownPreviewItem.setIcon(R.drawable.av_visibility_on_off_24dp)
            markdownPreviewItem.setTitle(R.string.markdown_show)
        }

        val currentNote = mCurrentNote
        if (currentNote != null) {
            pinItem.setChecked(currentNote.isPinned)
            publishItem.setChecked(currentNote.isPublished)
            markdownItem.setChecked(currentNote.isMarkdownEnabled)

            if (currentNote.isDeleted) {
                pinItem.setEnabled(false)
                shareItem.setEnabled(false)
                historyItem.setEnabled(false)
                publishItem.setEnabled(false)
                copyLinkItem.setEnabled(false)
                markdownItem.setEnabled(false)
                collaboratorsItem.setEnabled(false)
            } else {
                pinItem.setEnabled(true)
                shareItem.setEnabled(true)
                historyItem.setEnabled(true)
                publishItem.setEnabled(true)
                copyLinkItem.setEnabled(currentNote.isPublished)
                markdownItem.setEnabled(true)
                collaboratorsItem.setEnabled(true)
            }
        }

        return super.onPrepareOptionsMenu(menu)
    }

    private fun setIconAfterAnimation(item: MenuItem, @DrawableRes drawable: Int, @StringRes string: Int) {
        DrawableUtils.startAnimatedVectorDrawable(item.icon)
        Handler(Looper.getMainLooper()).postDelayed(
            {
                item.setIcon(drawable)
                item.setTitle(string)

                if (item === mEmptyTrashMenuItem) {
                    invalidateOptionsMenu()
                }
            },
            resources.getInteger(R.integer.time_animation).toLong()
        )
    }

    fun updateSearchHint(scope: NoteFilter) {
        val searchView = mSearchView ?: return
        val hintText = when (scope) {
            is NoteFilter.InTag -> getString(R.string.search_hint_in_scope, scope.tagName)
            is NoteFilter.Untagged -> getString(R.string.search_hint_in_scope, getString(R.string.untagged_notes))
            is NoteFilter.Trash -> getString(R.string.search_hint_in_scope, getString(R.string.trash))
            is NoteFilter.AllNotes -> getString(R.string.search_hint)
        }
        // Workaround for setting the search placeholder text color
        @SuppressLint("ResourceType")
        val hintHexColor = getString(R.color.text_title_disabled).replace("ff", "")
        searchView.setQueryHint(
            HtmlCompat.fromHtml(
                String.format(
                    "<font color=\"%s\">%s</font>",
                    hintHexColor,
                    TextUtils.htmlEncode(hintText)
                ),
                HtmlCompat.FROM_HTML_MODE_LEGACY
            )
        )
    }

    fun applySearchChip(selection: String) {
        val searchView = mSearchView ?: return
        val query = searchView.query.toString()
        val updated = when {
            query.isBlank() -> selection
            query.endsWith(TAG_PREFIX) -> query.substring(0, query.lastIndexOf(TAG_PREFIX)) + selection
            query.contains(' ') -> query.substringBeforeLast(' ') + " " + selection
            else -> selection
        }
        // The space ends the tag, so the next word does not join it.
        searchView.setQuery("$updated ", false)
    }

    fun submitSearch(selection: String) {
        if (mSearchView != null) {
            val query = mSearchView!!.query.toString()

            if (query.endsWith(TAG_PREFIX)) {
                mSearchView!!.setQuery(query.substring(0, query.lastIndexOf(TAG_PREFIX)) + selection, true)
            } else {
                mSearchView!!.setQuery(selection, true)
            }
        }
    }

    private fun updateActionsForLargeLandscape(menu: Menu) {
        val currentNote = mCurrentNote
        if (currentNote != null) {
            menu.findItem(R.id.menu_undo).setVisible(!currentNote.isDeleted)
            menu.findItem(R.id.menu_redo).setVisible(!currentNote.isDeleted)
            menu.findItem(R.id.menu_checklist).setVisible(true)
            menu.findItem(R.id.menu_markdown_preview).setVisible(currentNote.isMarkdownEnabled)
            menu.findItem(R.id.menu_sidebar).setVisible(true)
            menu.findItem(R.id.menu_info).setVisible(true)
            menu.setGroupVisible(R.id.group_1, true)
            menu.setGroupVisible(R.id.group_2, true)
            menu.setGroupVisible(R.id.group_3, true)
        } else {
            menu.findItem(R.id.menu_undo).setVisible(false)
            menu.findItem(R.id.menu_redo).setVisible(false)
            menu.findItem(R.id.menu_checklist).setVisible(false)
            menu.findItem(R.id.menu_markdown_preview).setVisible(false)
            menu.findItem(R.id.menu_sidebar).setVisible(false)
            menu.findItem(R.id.menu_info).setVisible(false)
            menu.setGroupVisible(R.id.group_1, false)
            menu.setGroupVisible(R.id.group_2, false)
            menu.setGroupVisible(R.id.group_3, false)
        }

        menu.findItem(R.id.menu_empty_trash)
            .setVisible(mSelectedTag != null && mSelectedTag!!.id == TRASH_ID.toLong())
    }

    fun trashNote(note: Note?) {
        if (note == null) {
            return
        }

        trashNote(note.simperiumKey, !note.isDeleted)
    }

    fun trashNote(key: String?, markTrashed: Boolean) {
        if (key == null || isFinishing) {
            return
        }

        // Before the write: a list refresh that came first would move the pane as for a trash on another device, and
        // this move would then start from the note that it chose.
        if (DisplayUtils.isTwoPane(this)) {
            mNoteListFragment?.updateSelectionAfterTrashAction(listOf(key))
        }

        mNotesActivityStreams!!.trashNote(key, markTrashed) { refreshed ->
            // The legacy code mutated the caller's instance, which the current note aliased;
            // the repository writes a fresh one, so the reference is renewed here before the
            // delayed menu invalidation reads the trashed state.
            if (refreshed != null && mCurrentNote != null && key == mCurrentNote!!.simperiumKey) {
                mCurrentNote = refreshed
            }

            if (markTrashed) {
                val deletedNoteIds: MutableList<String> = ArrayList()
                deletedNoteIds.add(key)
                mUndoBarController!!.deletedNoteIds = deletedNoteIds
                mUndoBarController!!.showUndoBar(getUndoView(), getString(R.string.note_deleted))
                AnalyticsTracker.track(
                    LIST_NOTE_DELETED,
                    CATEGORY_NOTE,
                    "overflow_menu"
                )
            } else {
                AnalyticsTracker.track(
                    EDITOR_NOTE_RESTORED,
                    CATEGORY_NOTE,
                    "overflow_menu"
                )
            }

            val fragment = mNoteListFragment
            if (fragment != null) {
                fragment.getPrefs()
                fragment.refreshList()
            }

            if (mInvalidateOptionsMenuHandler != null) {
                mInvalidateOptionsMenuHandler!!.removeCallbacks(mInvalidateOptionsMenuRunnable)
                mInvalidateOptionsMenuHandler!!.postDelayed(
                    mInvalidateOptionsMenuRunnable,
                    resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
                )
            }
        }
    }

    fun setMarkdownShowing(isMarkdownShowing: Boolean) {
        mIsShowingMarkdown = isMarkdownShowing

        if (mNoteEditorFragment != null) {
            if (isMarkdownShowing) {
                mNoteEditorFragment!!.showMarkdown()
            } else {
                mNoteEditorFragment!!.hideMarkdown()
            }
        }

        Handler(Looper.getMainLooper()).postDelayed(
            { invalidateOptionsMenu() },
            resources.getInteger(R.integer.time_animation).toLong()
        )
    }

    /**
     * Callback method from [NoteListFragment.Callbacks] indicating that
     * the item with the given ID was selected. Used for tablets only.
     */
    override fun onNoteSelected(
        noteID: String,
        matchOffsets: String?,
        isMarkdownEnabled: Boolean,
        isPreviewEnabled: Boolean
    ) {
        onNoteSelected(noteID, matchOffsets, isMarkdownEnabled, isPreviewEnabled, null)
    }

    // The ID is nullable here because the editor result can carry a missing one, which the
    // legacy code passed straight through to the editor.
    private fun onNoteSelected(
        noteID: String?,
        matchOffsets: String?,
        isMarkdownEnabled: Boolean,
        isPreviewEnabled: Boolean,
        activityOptions: ActivityOptionsCompat?
    ) {
        endListPick()
        val typingState = mTypingState
        mTypingState = null

        if (!DisplayUtils.isTwoPane(this)) {
            // Launch the editor activity
            val arguments = Bundle()
            arguments.putString(NoteEditorFragment.ARG_ITEM_ID, noteID)
            arguments.putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdownEnabled)
            arguments.putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, isPreviewEnabled)

            if (matchOffsets != null) {
                arguments.putString(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsets)
            }

            arguments.putBundle(NoteEditorFragment.ARG_TYPING_STATE, typingState)

            val editNoteIntent = Intent(this, NoteEditorActivity::class.java)
            editNoteIntent.putExtras(arguments)

            mEditNoteLauncher.launch(editNoteIntent, activityOptions)
        } else {
            mNoteEditorFragment!!.removeScrollListener()
            mNoteEditorFragment!!.takeOverTyping(noteID, typingState)
            mNoteEditorFragment!!.setNote(noteID, matchOffsets)
            getNoteListFragment().setNoteSelected(noteID)
            setMarkdownShowing(isPreviewEnabled && matchOffsets == null)

            mNoteEditorFragment!!.clearMarkdown()

            if (!isMarkdownEnabled && mIsShowingMarkdown) {
                setMarkdownShowing(false)
            }

            invalidateOptionsMenu()
        }

        AnalyticsTracker.track(
            LIST_NOTE_OPENED,
            CATEGORY_NOTE,
            "note_list_row_tap"
        )
    }

    override fun onUserCreated(user: User) {
        // New account created
        AnalyticsTracker.track(
            USER_ACCOUNT_CREATED,
            CATEGORY_USER,
            "account_created_from_login_activity"
        )
    }

    fun selectDefaultTag() {
        selectPrimaryTag(mTagsAdapter!!.getDefaultItem())
    }

    fun selectTrashTag() {
        selectPrimaryTag(mTagsAdapter!!.getTrashItem())
    }

    fun isTrashSelected(): Boolean = mSelectedTag?.id == TRASH_ID.toLong()

    private fun selectPrimaryTag(defaultItem: TagsAdapter.TagMenuItem) {
        mSelectedTag = defaultItem
        val selectedMenuItem = mNavigationMenu!!.findItem(mSelectedTag!!.id.toInt())

        if (selectedMenuItem != null) {
            mSelectedTag = mTagsAdapter!!.getTagFromItem(selectedMenuItem)
        } else {
            mSelectedTag = defaultItem
        }

        checkEmptyListText(mSearchMenuItem != null && mSearchMenuItem!!.isActionViewExpanded)

        if (mNoteListFragment!!.isHidden) {
            val fragmentTransaction = supportFragmentManager.beginTransaction()
            fragmentTransaction.show(mNoteListFragment!!)
            fragmentTransaction.commitNowAllowingStateLoss()
        }

        updateNewNoteButton(isSearching = mSearchMenuItem?.isActionViewExpanded == true)
        getNoteListFragment().refreshList()
        setSelectedTagActive()
    }

    fun scrollToSelectedNote(id: String?) {
        if (mNoteListFragment != null) {
            mNoteListFragment!!.scrollToNote(id)
        }
    }

    override fun onUserStatusChange(status: User.Status) {
        // The banner depends on whether the login is accepted.
        runOnUiThread { renderSyncStatusBanner(syncStatusRepository.syncState.value) }
        when (status) {
            // successfully used access token to connect to simperium bucket
            User.Status.AUTHORIZED -> runOnUiThread {
                if (!mNotesBucket.hasChangeVersion()) {
                    setToolbarProgressVisibility(true)
                }
            }

            // NOT_AUTHORIZED means we attempted to connect but the token was not valid
            User.Status.NOT_AUTHORIZED -> runOnUiThread {
                AppLog.add(Type.ACCOUNT, "Access token not authorized")
                when {
                    // Every bucket reports the status, also after the logout that opened the login screen.
                    mIsLoginScreenOpen -> {}
                    isLoginRejected() -> onLoginRejected()
                    else -> startLoginActivity()
                }
            }

            // Default starting state of User, don't do anything we allow use of app while not signed in
            // so don't do anything
            User.Status.UNKNOWN -> {}
        }
    }

    private fun setToolbarProgressVisibility(isVisible: Boolean) {
        if (supportActionBar != null) {
            supportActionBar!!.setDisplayShowCustomEnabled(isVisible)
        }
    }

    fun startLoginActivity() {
        if (mIsLoggingOut) {
            return
        }
        if (RestoredNotes.isAwaitingSignIn(this)) {
            // A logout would empty the store, where restored notes wait for their account.
            WidgetUtils.updateNoteWidgets(this)
            finishStartingLoginActivity()
            return
        }
        mIsLoggingOut = true
        // Clear account-specific data
        AuthUtils.logOut(this) {
            mIsLoggingOut = false
            finishStartingLoginActivity()
        }
    }

    private fun finishStartingLoginActivity() {
        // The pane still shows a note of the account that just logged out.
        mIsFirstNotePending = true

        // A NOT_AUTHORIZED status can reach here through runOnUiThread after the activity is
        // gone. The login launcher is unregistered once the activity is destroyed, and launching
        // it then throws, so only the logout runs; the next NotesActivity re-checks auth in onResume.
        if (isFinishing || isDestroyed) {
            return
        }

        // The next account gets neither this one's search, with its tag chip, nor its text as a recent search.
        mSearchMenuItem?.takeIf { it.isActionViewExpanded }?.collapseActionView()

        val intent = Intent(this@NotesActivity, SimplenoteAuthenticationActivity::class.java)
        mLoginLauncher.launch(intent)
        mIsLoginScreenOpen = true
    }

    // The note list opens the editor through here so that the result comes back to this activity.
    fun launchNoteEditor(editNoteIntent: Intent) {
        mEditNoteLauncher.launch(editNoteIntent)
    }

    private fun onPreferencesResult() {
        // nbradbury - refresh note list when user returns from preferences (in case they changed anything)
        invalidateOptionsMenu()
        val fragment = mNoteListFragment
        if (fragment != null) {
            fragment.getPrefs()
            fragment.refreshList()
        }
    }

    private fun onEditNoteResult(result: ActivityResult) {
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            if (data.hasExtra(Simplenote.DELETED_NOTE_ID)) {
                val noteId = data.getStringExtra(Simplenote.DELETED_NOTE_ID)
                if (noteId != null) {
                    val deletedNoteIds: MutableList<String> = ArrayList()
                    deletedNoteIds.add(noteId)
                    mUndoBarController!!.deletedNoteIds = deletedNoteIds
                    mUndoBarController!!.showUndoBar(getUndoView(), getString(R.string.note_deleted))
                }
            } else if (DisplayUtils.isTwoPane(this) && data.hasExtra(Simplenote.SELECTED_NOTE_ID)) {
                val selectedNoteId = data.getStringExtra(Simplenote.SELECTED_NOTE_ID)
                val isPreviewEnabled = data.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)
                val isMarkdownEnabled = data.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false)
                mTypingState = data.getBundleExtra(NoteEditorFragment.ARG_TYPING_STATE)
                onNoteSelected(selectedNoteId, null, isMarkdownEnabled, isPreviewEnabled, null)

                // Relaunch shortcut dialog if it was showing in editor (Chrome OS).
                if (data.getBooleanExtra(ShortcutDialogFragment.DIALOG_VISIBLE, false)) {
                    ShortcutDialogFragment.showShortcuts(this@NotesActivity, false)
                }
            }
        }
    }

    private fun onLoginResult(result: ActivityResult) {
        mIsLoginScreenOpen = false
        mIsFirstNotePending = true
        invalidateOptionsMenu()

        AnalyticsTracker.refreshMetadata(mSimperium.user.email)

        AnalyticsTracker.track(
            USER_SIGNED_IN,
            CATEGORY_USER,
            "signed_in_from_login_activity"
        )

        if (result.resultCode == Activity.RESULT_CANCELED && userAuthenticationIsInvalid()) {
            // Leaving the login gives up the shares that wait for it, unless an emailed link can still log in.
            if (!LoginLinkRequests.hasRecentRequest(this)) {
                val isAnyWaiting = pendingShareStore.all().isNotEmpty()
                if (pendingShareStore.takeExpired() || isAnyWaiting) {
                    showShareNotSaved()
                }
                pendingShareStore.clear()
            }
            finish()
        }
    }

    override fun onUndo() {
        val controller = mUndoBarController ?: return

        val noteIds = controller.deletedNoteIds ?: return
        val refresh = Runnable {
            val fragment = mNoteListFragment
            if (fragment != null) {
                fragment.getPrefs()
                fragment.refreshList()
            }
        }
        when (controller.undoAction) {
            UndoBarController.UndoAction.RESTORE_TRASHED -> {
                // A missing key is skipped and the rest still restore; the legacy loop aborted on
                // the first missing note, which could strand the remainder in the trash.
                mNotesActivityStreams!!.restoreNotes(ArrayList(noteIds), refresh)
            }
            UndoBarController.UndoAction.TRASH_RESTORED -> {
                mNotesActivityStreams!!.trashNotes(ArrayList(noteIds), refresh)
            }
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Sync the toggle state after onRestoreInstanceState has occurred.
        mDrawerToggle!!.syncState()
        // onDrawerOpened() does not fire for a drawer restored as open, so sync the callback too.
        mCloseDrawerOnBack.isEnabled = mDrawerLayout!!.isDrawerOpen(GravityCompat.START)
        // Registered here, after the fragments are attached, so an open drawer still wins over any
        // back-stack callback they add. The dispatcher gives precedence to whatever is added last.
        onBackPressedDispatcher.addCallback(this, mCloseFindBarOnBack)
        onBackPressedDispatcher.addCallback(this, mCloseDrawerOnBack)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mDrawerToggle!!.onConfigurationChanged(newConfig)
        updateNavigationDrawerWidth()

        // Relaunch shortcut dialog when window is maximized or restored (Chrome OS).
        if (supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG) != null) {
            ShortcutDialogFragment.showShortcuts(this@NotesActivity, false)
        }

        val isTwoPane = DisplayUtils.isTwoPane(this)
        if (isTwoPane == mIsTwoPane) {
            updatePaneLayoutParams()
            return
        }
        mIsTwoPane = isTwoPane
        mIsShowingMarkdown = false
        // Before the pane goes. Without one, keep what an editor above handed over.
        mNoteEditorFragment?.let { mTypingState = it.typingState() }

        if (isTwoPane) {
            // Entering two-pane mode: attach the editor pane alongside the list.
            val existingEditor = supportFragmentManager.findFragmentByTag(TAG_NOTE_EDITOR) as NoteEditorFragment?
            if (existingEditor != null) {
                mNoteEditorFragment = existingEditor
            } else {
                addEditorFragment()
            }

            if (mNoteListFragment != null) {
                mNoteListFragment!!.setActivateOnItemClick(true)
                mNoteListFragment!!.setDividerVisible(true)
            }
            updatePaneLayoutParams()

            // A share's note that waits to be opened is left to onResume, which also ends its lock exemption.
            val currentNote = mCurrentNote.takeIf { mSharedNote == null }
            if (currentNote != null) {
                onNoteSelected(
                    currentNote.simperiumKey,
                    null,
                    currentNote.isMarkdownEnabled,
                    currentNote.isPreviewEnabled
                )
            } else {
                mNoteEditorFragment!!.setPlaceholderVisible(true)
                mNoteListFragment?.clearActivatedNote()
            }

            invalidateOptionsMenu()
        } else {
            // Leaving two-pane mode: close history sheet and save edits before tearing down the pane.
            val noteToOpen = mCurrentNote
            // The note asked for, while mCurrentNote is still the one being left.
            val readingKey = mNoteEditorFragment?.readingNoteKey
            mNoteEditorFragment?.closeHistory()
            mNoteEditorFragment?.saveNoteNow()

            if (mNoteEditorFragment != null) {
                // Show list/sidebar when it was hidden while in two-pane mode.
                if (mNoteListFragment!!.isHidden) {
                    val fragmentTransaction = supportFragmentManager.beginTransaction()
                    fragmentTransaction.show(mNoteListFragment!!)
                    fragmentTransaction.commitNowAllowingStateLoss()
                    mIsTabletFullscreen = mNoteListFragment!!.isHidden
                }

                // Dismiss all bottom sheet dialogs when going from editor to list view.
                dismissPaneSheets()

                // Remove the editor fragment when leaving two panes.
                mCurrentNote = null
                if (mNoteListFragment != null) {
                    mNoteListFragment!!.setActivateOnItemClick(false)
                    mNoteListFragment!!.setDividerVisible(false)
                    mNoteListFragment!!.setActivatedPosition(RecyclerView.NO_POSITION)
                    mNoteListFragment!!.refreshList()
                }
                val fm = supportFragmentManager
                val ft = fm.beginTransaction()
                ft.remove(mNoteEditorFragment!!)
                mNoteEditorFragment = null
                ft.commitAllowingStateLoss()
                fm.executePendingTransactions()
                updatePaneLayoutParams()
                invalidateOptionsMenu()
            }

            // Go to NoteEditorActivity if a note was selected when shrinking below two-pane width.
            when {
                // A note that waits to be opened is left to onResume, or it would open twice.
                mSharedNote != null || mPaneNoteToReopen != null -> Unit
                readingKey != null && readingKey != noteToOpen?.simperiumKey -> openPaneNote(readingKey)
                noteToOpen != null -> onNoteSelected(
                    noteToOpen.simperiumKey,
                    null,
                    noteToOpen.isMarkdownEnabled,
                    noteToOpen.isPreviewEnabled,
                    ActivityOptionsCompat.makeCustomAnimation(this, 0, 0)
                )
            }
        }
    }

    private fun dismissPaneSheets() {
        listOf(HistoryBottomSheetDialog.TAG, InfoBottomSheetDialog.TAG, ShareBottomSheetDialog.TAG).forEach { tag ->
            (supportFragmentManager.findFragmentByTag(tag) as? BottomSheetDialogBase)?.dismiss()
        }
    }

    private val shortcutEditorActions = KeyboardShortcutDispatcher.EditorActions(
        isMarkdownEnabled = { mCurrentNote?.isMarkdownEnabled == true },
        canRunEditorActions = { isLargeLandscapeAndNoteSelected() },
        insertChecklist = { mNoteEditorFragment?.insertChecklist() },
        showHistory = { mNoteEditorFragment?.showHistory() },
        showInfo = { mNoteEditorFragment?.showInfo() },
        shareNote = { mNoteEditorFragment?.shareNote() },
        togglePreview = { togglePreview(mMenu!!.findItem(R.id.menu_markdown_preview)) },
        showShortcuts = { ShortcutDialogFragment.showShortcuts(this@NotesActivity, false) },
    )

    private val shortcutListActions = KeyboardShortcutDispatcher.ListActions(
        createNewNote = { getNoteListFragment().createNewNote("", "keyboard_shortcut") },
        toggleSidebar = { toggleSidebar(mMenu!!.findItem(R.id.menu_sidebar)) },
        openSearch = { openSearchFromShortcut() },
    )

    private fun openSearchFromShortcut() {
        if (mSearchMenuItem != null && mSearchView != null) {
            if (!mSearchMenuItem!!.isActionViewExpanded) {
                // Search leaves trashed notes out, and a refresh that takes the pane's note away rebuilds the
                // menu, which takes the focus from the search box.
                if (isTrashSelected() && emptyDetailPane()) {
                    mNoteListFragment?.beginLocalRemoval(null)
                }
                mSearchMenuItem!!.expandActionView()
            }
            mSearchView!!.requestFocus()
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = when {
        keyCode == KeyEvent.KEYCODE_ESCAPE && isLargeLandscapeAndNoteSelected() &&
            mNoteEditorFragment?.isInNoteFindOpen() == true -> {
            mNoteEditorFragment?.closeInNoteFind()
            true
        }
        keyCode == KeyEvent.KEYCODE_F && event.isCtrlPressed && !event.isShiftPressed -> {
            if (isLargeLandscapeAndNoteSelected()) {
                mNoteEditorFragment?.openInNoteFind()
            } else {
                Toast.makeText(this, R.string.item_action_find_in_note_error, Toast.LENGTH_SHORT).show()
            }
            true
        }
        else -> KeyboardShortcutDispatcher
            .dispatch(this, keyCode, event, shortcutEditorActions, shortcutListActions) ||
            super.onKeyUp(keyCode, event)
    }

    @RequiresApi(Build.VERSION_CODES.N)
    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        if (data != null) {
            data.add(ShortcutDialogFragment.buildKeyboardShortcutGroup(this, false, false))
        }
    }

    private fun isLargeLandscapeAndNoteSelected(): Boolean =
        DisplayUtils.isTwoPane(this@NotesActivity) &&
            mNoteEditorFragment != null &&
            !mNoteEditorFragment!!.isPlaceholderVisible()

    fun checkEmptyListText(isSearch: Boolean) {
        if (isSearch) {
            val rawQuery = if (isSearchQueryNotNull()) mSearchView!!.query.toString() else ""
            val freeText = SearchQueryBuilder.parse(rawQuery).freeText
            getNoteListFragment().setEmptyListButton(
                if (freeText.isNotEmpty()) {
                    getString(R.string.empty_notes_search_button, freeText)
                } else {
                    getString(R.string.empty_notes_search_button_default)
                }
            )
            getNoteListFragment().setEmptyListImage(-1)
            getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_search))
        } else if (mSelectedTag != null) {
            getNoteListFragment().setEmptyListButton("")

            if (mSelectedTag!!.id == ALL_NOTES_ID.toLong()) {
                getNoteListFragment().setEmptyListImage(R.drawable.ic_notes_24dp)
                getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_all))
            } else if (mSelectedTag!!.id == TRASH_ID.toLong()) {
                getNoteListFragment().setEmptyListImage(R.drawable.ic_trash_24dp)
                getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_trash))
                AnalyticsTracker.track(
                    LIST_TRASH_VIEWED,
                    CATEGORY_NOTE,
                    "trash_filter_selected"
                )
            } else if (mSelectedTag!!.id == UNTAGGED_NOTES_ID.toLong()) {
                getNoteListFragment().setEmptyListImage(R.drawable.ic_untagged_24dp)
                getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_untagged))
            } else {
                getNoteListFragment().setEmptyListImage(R.drawable.ic_tag_24dp)
                getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_tag, mSelectedTag!!.name))
            }
        } else {
            getNoteListFragment().setEmptyListButton("")
            getNoteListFragment().setEmptyListImage(R.drawable.ic_notes_24dp)
            getNoteListFragment().setEmptyListMessage(getString(R.string.empty_notes_all))
        }
    }

    // The user deletes [key] for good from here. Returns the note to open once it is gone, for large landscape.
    fun beginLocalPermanentDelete(key: String): String? = mNoteListFragment?.beginLocalRemoval(listOf(key))

    fun finishLocalPermanentDelete(noteToOpen: String?) {
        val noteListFragment = mNoteListFragment
        if (noteListFragment != null) {
            noteListFragment.finishLocalRemoval(noteToOpen)
        } else {
            showDetailPlaceholder()
        }
    }

    // "Delete" kept the note, which was no longer in the trash: the two-pane editor goes on showing it.
    fun keepRestoredNote(note: Note) {
        // Not if the user opened another note meanwhile.
        if (!DisplayUtils.isTwoPane(this) || mNoteListFragment?.hasSelection() == true) {
            return
        }

        mCurrentNote = note
        mNoteListFragment?.keepSelection(note.simperiumKey)
        invalidateOptionsMenu()
    }

    // True while the user types in the two-pane editor.
    fun isEditingInPane(): Boolean =
        DisplayUtils.isTwoPane(this) && mNoteEditorFragment?.isEditing() == true

    /**
     * The pane's note was trashed or deleted elsewhere while the user types in it. Show the placeholder rather
     * than another note, so the next keystrokes cannot land in a note the user did not pick.
     */
    fun leaveRemovedNoteInPane() {
        mNoteEditorFragment?.leaveRemovedNote()
        showDetailPlaceholder()
    }

    fun showDetailPlaceholder() {
        if (emptyDetailPane()) {
            // The menu still holds the note's items, e.g. in an overflow menu that is open.
            invalidateOptionsMenu()
        }
    }

    // Returns false if there is no two-pane editor to empty.
    private fun emptyDetailPane(): Boolean {
        if (!DisplayUtils.isTwoPane(this) || mNoteEditorFragment == null) {
            return false
        }

        mCurrentNote = null
        mNoteEditorFragment!!.setPlaceholderVisible(true)
        mNoteEditorFragment!!.clearMarkdown()
        mNoteEditorFragment!!.hideMarkdown()
        mIsShowingMarkdown = false
        return true
    }

    /**
     * Drop note change events until the next onResume. Replaces stopListeningToNotesBucket,
     * which removed the bucket listeners outright for the same window.
     */
    fun muteNoteChanges() {
        mNotesActivityStreams!!.mute()
    }

    // Returns the appropriate view to show the undo bar within
    private fun getUndoView(): View? {
        var undoView = mFragmentsContainer
        val fragment = mNoteListFragment
        if (!DisplayUtils.isTwoPane(this) &&
            fragment != null &&
            fragment.rootView != null
        ) {
            undoView = fragment.rootView
        }

        return undoView
    }

    fun showUndoBarWithNoteIds(noteIds: List<String>) {
        if (mUndoBarController != null) {
            mUndoBarController!!.deletedNoteIds = noteIds
            mUndoBarController!!.showUndoBar(
                getUndoView(),
                resources.getQuantityString(R.plurals.trashed_notes, noteIds.size, noteIds.size)
            )
        }
    }

    fun showRestoreUndoBarWithNoteIds(noteIds: List<String>) {
        if (mUndoBarController != null) {
            mUndoBarController!!.deletedNoteIds = noteIds
            mUndoBarController!!.showUndoBar(
                getUndoView(),
                resources.getQuantityString(R.plurals.restored_notes, noteIds.size, noteIds.size),
                UndoBarController.UndoAction.TRASH_RESTORED,
            )
        }
    }

    override fun onNotesRestored(noteIds: List<String>) {
        showRestoreUndoBarWithNoteIds(noteIds)
    }

    private fun togglePreview(item: MenuItem) {
        val previewEnabled: Boolean
        if (mIsShowingMarkdown) {
            setIconAfterAnimation(item, R.drawable.av_visibility_on_off_24dp, R.string.markdown_show)
            setMarkdownShowing(false)
            previewEnabled = false
        } else {
            setIconAfterAnimation(item, R.drawable.av_visibility_off_on_24dp, R.string.markdown_hide)
            setMarkdownShowing(true)
            previewEnabled = true
        }

        mCurrentNote!!.isPreviewEnabled = previewEnabled
        mNotesActivityStreams!!.setPreviewEnabled(mCurrentNote!!.simperiumKey, previewEnabled)
    }

    // A search has nowhere to show its results while the list is hidden.
    private fun showHiddenNoteList(sidebarItem: MenuItem) {
        val list = mNoteListFragment?.takeIf { it.isHidden } ?: return
        supportFragmentManager.beginTransaction().show(list).commitNowAllowingStateLoss()
        mIsTabletFullscreen = false
        sidebarItem.setIcon(R.drawable.av_list_hide_show_24dp).setTitle(R.string.list_hide)
    }

    private fun toggleSidebar(item: MenuItem) {
        val ft = supportFragmentManager.beginTransaction()

        if (mNoteListFragment!!.isHidden) {
            ft.show(mNoteListFragment!!)
            setIconAfterAnimation(item, R.drawable.av_list_hide_show_24dp, R.string.list_hide)
        } else {
            ft.hide(mNoteListFragment!!)
            setIconAfterAnimation(item, R.drawable.av_list_show_hide_24dp, R.string.list_show)
        }

        ft.commitNowAllowingStateLoss()
        mIsTabletFullscreen = mNoteListFragment!!.isHidden
    }

    /* Note change stream, collected on Main by NotesActivityStreams */
    override fun currentNoteKey(): String? = mCurrentNote?.simperiumKey

    // the initial network index finished downloading
    override fun onIndexingComplete() {
        setToolbarProgressVisibility(false)
    }

    // a note changed somewhere, refresh the list
    override fun onNotesChanged() {
        mNoteListFragment!!.refreshList()
    }

    // The screen stopped before a refresh ran. The list refreshes when it is back, but the widgets are looked at
    // meanwhile.
    override fun onRefreshDropped() {
        WidgetUtils.updateNoteWidgets(applicationContext)
    }

    override fun onNoteSaved(note: Note) {
        if (mCurrentNote != null && note.simperiumKey == mCurrentNote!!.simperiumKey) {
            mCurrentNote = note

            mInvalidateOptionsMenuHandler?.let { handler ->
                handler.removeCallbacks(mUpdateOptionsMenuRunnable)
                handler.postDelayed(
                    mUpdateOptionsMenuRunnable,
                    resources.getInteger(R.integer.time_animation).toLong()
                )
            }
        }

        AppLog.add(
            Type.SYNC,
            "Saved note callback in NotesActivity (ID: " + note.simperiumKey +
                " / Title: " + note.title +
                " / Characters: " + NoteUtils.getCharactersCount(note.content) +
                " / Words: " + NoteUtils.getWordCount(note.content) + ")"
        )
    }

    // Not invalidateOptionsMenu(): a rebuild closes an open search box, which hides the keyboard, and opening it again
    // takes the focus from the note editor.
    private fun updateOptionsMenu() {
        val menu = mMenu ?: return
        onPreparePanel(Window.FEATURE_OPTIONS_PANEL, null, menu)
    }

    companion object {
        private const val SYNC_COUNT_INTERVAL_MILLIS = 3_000L
        const val TAG_NOTE_LIST = "noteList"
        const val TAG_NOTE_EDITOR = "noteEditor"

        const val KEY_ALREADY_LOGGED_IN = "KEY_ALREADY_LOGGED_IN"
        const val KEY_OPEN_NOTE_ID = "KEY_OPEN_NOTE_ID"
        const val KEY_KEEP_NOTE_LIST = "KEY_KEEP_NOTE_LIST"

        private const val STATE_NOTE_LIST_WIDGET_BUTTON_TAPPED = "STATE_NOTE_LIST_WIDGET_BUTTON_TAPPED"
        private const val STATE_FIRST_NOTE_PENDING = "STATE_FIRST_NOTE_PENDING"
        private const val STATE_LINKED_NOTE_ID = "STATE_LINKED_NOTE_ID"
        private const val STATE_KEEP_NOTE_LIST = "STATE_KEEP_NOTE_LIST"
        private const val STATE_PANE_NOTE_ID = "STATE_PANE_NOTE_ID"
        private const val STATE_WAITING_NOTE_ID = "STATE_WAITING_NOTE_ID"
        private const val STATE_TYPING_STATE = "STATE_TYPING_STATE"
        private const val STATE_LOGIN_SCREEN_OPEN = "STATE_LOGIN_SCREEN_OPEN"

        // Menu drawer
        private const val GROUP_PRIMARY = 100
        private const val GROUP_SECONDARY = 101
        private const val GROUP_TERTIARY = 102
    }
}
