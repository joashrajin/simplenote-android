package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.IdRes
import androidx.core.util.Consumer
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTrackerNosara
import com.automattic.simplenote.models.whenAllStored
import com.automattic.simplenote.repositories.AccountStatus
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.SimperiumSyncStatusRepository
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SyncWorker
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.crashlogging.CrashLoggingInitializer
import com.simperium.Simperium
import com.simperium.android.DatabaseMaintenance
import com.simperium.android.WebSocketManager
import com.simperium.client.ChannelProvider.HeartbeatListener
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import org.wordpress.passcodelock.AppLockManager
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class Simplenote : Application(), HeartbeatListener {
    private var currentActivity: Activity? = null
    private var analyticsTracker: AnalyticsTracker.Tracker? = null

    private lateinit var heartbeatHandler: Handler
    private val heartbeatRunnable: Runnable = object : Runnable {
        override fun run() {
            AppLog.add(AppLog.Type.NETWORK, "Heartbeat stopped")
            heartbeatHandler.removeCallbacks(this)
            heartbeatHandler.postDelayed(this, HEARTBEAT_TIMEOUT)
        }
    }

    var isInBackground: Boolean = true
        private set

    // Do not remove: constructing the initializer starts Sentry, if the analytics choice allows it. Its position
    // before mSimperium, plus providesSimperium's dependency on it, keeps crash logging live before any bucket work.
    @Inject
    lateinit var crashLoggingInitializer: CrashLoggingInitializer

    // Field injection runs at the top of super.onCreate(), so the Simperium client and the bucket
    // graph are constructed there, on the main thread, before any activity, worker, or widget code
    // can run — the same guarantee the inline construction in onCreate used to give.
    // Internal, so the conversion does not hand Java callers service-locator getters for them.
    @Inject
    internal lateinit var mSimperium: Simperium

    @Inject
    internal lateinit var mBuckets: SimperiumBuckets

    @Inject
    internal lateinit var syncStatusRepository: SyncStatusRepository

    @Inject
    internal lateinit var widgetRefreshCoordinator: WidgetRefreshCoordinator

    @Inject
    internal lateinit var databaseMaintenance: DatabaseMaintenance

    override fun onCreate() {
        super.onCreate()
        sInstance = this
        // Before any screen is attached: a night mode set later, in a screen's onCreate, is only patched into that
        // screen's resources, and loading the process's first WebView undoes the patch.
        ThemeUtils.applyNightMode(this)
        // Before any screen, so no export or import can be running.
        NotesExport.deleteLeftovers(cacheDir)

        val appLock = SimplenoteAppLock(this)
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        appLock.enable()

        mSimperium.addHeartbeatListener(this)

        heartbeatHandler = Handler(Looper.getMainLooper())

        // Replaces the AccountVerificationWatcher bucket listener; the collection delivers on
        // the main thread, where the listener's fragment transactions always belonged.
        AccountStreams.watchAccountStatus(AccountStreams.accountRepository(this), VerificationListener())
        AccountStreams.finishLogout(AccountStreams.accountRepository(this))
        if (::widgetRefreshCoordinator.isInitialized) {
            widgetRefreshCoordinator.start()
        }

        val applicationLifecycleMonitor = ApplicationLifecycleMonitor()
        registerComponentCallbacks(applicationLifecycleMonitor)
        registerActivityLifecycleCallbacks(applicationLifecycleMonitor)

        analyticsTracker = AnalyticsTrackerNosara(this).also(AnalyticsTracker::registerTracker)
        AnalyticsTracker.refreshMetadata(mSimperium.user.email)

        AppLog.addHeader(AppLog.Type.DEVICE, deviceInfo())
        AppLog.addHeader(AppLog.Type.ACCOUNT) { accountInfo() }
        AppLog.add(AppLog.Type.LAYOUT, DisplayUtils.getDisplaySizeAndOrientation(this))
    }

    // Android never calls this on a device. Robolectric calls it after each unit test, and the tracker list outlives
    // the application, so removing this application's tracker lets the test's application and activities go.
    override fun onTerminate() {
        if (::widgetRefreshCoordinator.isInitialized) {
            widgetRefreshCoordinator.stop()
        }
        if (::syncStatusRepository.isInitialized) {
            (syncStatusRepository as? SimperiumSyncStatusRepository)?.close()
        }
        analyticsTracker?.let(AnalyticsTracker::unregisterTracker)
        analyticsTracker = null
        super.onTerminate()
    }

    override fun onBeat() {
        AppLog.add(AppLog.Type.NETWORK, "Heartbeat received")
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        heartbeatHandler.postDelayed(heartbeatRunnable, HEARTBEAT_TIMEOUT)
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface PreferencesEntryPoint {
        fun preferencesRepository(): PreferencesRepository
    }

    private fun accountInfo(): String {
        val user = if (::mSimperium.isInitialized) mSimperium.user else null
        val email = "Email: " + (if (user != null) user.email else "?")
        val buckets = if (bucketsAreInitialized()) mBuckets else null
        val notes = "Notes: " + (buckets?.notes?.count() ?: "?")
        val tags = "Tags: " + (buckets?.tags?.count() ?: "?")
        return "$email\n$notes\n$tags\n\n"
    }

    private fun deviceInfo(): String {
        val architecture = if (Build.DEVICE?.matches(Regex(".+_cheets|cheets_.+")) == true) "Chrome OS " else "Android "
        val device = "Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"
        val system = "System: $architecture${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})"
        val app = "App: Simplenote ${PrefUtils.versionInfo()}"
        return "$device\n$system\n$app\n\n"
    }

    // For callers that can run during application field injection, before mBuckets is assigned —
    // the crash-logging data provider is constructed there.
    fun bucketsAreInitialized(): Boolean = ::mBuckets.isInitialized

    private fun showUnverifiedAccount() {
        showReviewAccountOrVerifyEmail(currentActivity, false)
    }

    private fun showWaitingOnEmailConfirmation() {
        showReviewAccountOrVerifyEmail(currentActivity, true)
    }

    private fun dismissReviewAccountDialog() {
        val fragmentManager = when (val activity = currentActivity) {
            is NotesActivity, is NoteEditorActivity -> (activity as FragmentActivity).supportFragmentManager
            else -> return
        }

        fragmentManager.fragments.firstOrNull { it is FullScreenDialogFragment }
            ?.let { (it as FullScreenDialogFragment).dismiss() }
    }

    private fun showReviewAccountOrVerifyEmail(activity: Activity?, hasSentEmail: Boolean) {
        @IdRes val container: Int = when (activity) {
            is NotesActivity -> R.id.drawer_layout
            is NoteEditorActivity -> android.R.id.content
            else -> return
        }
        val fragmentManager = (activity as FragmentActivity).supportFragmentManager

        // If isStateSaved() is true, it means that the application is not in the foreground, thus, we cannot
        // show the dialog because it would cause an IllegalStateException (the same guard
        // FullScreenDialogFragment.dismiss already applies).
        if (activity.isFinishing || activity.isDestroyed || fragmentManager.isStateSaved) {
            return
        }

        val bundle = ReviewAccountVerifyEmailFragment.newBundle(hasSentEmail)

        FullScreenDialogFragment.Builder(activity)
            .setContent(ReviewAccountVerifyEmailFragment::class.java, bundle)
            .setOnConfirmListener(null)
            .setOnDismissListener(null)
            .setToolbarElevation(0f)
            .setViewContainer(container)
            .build()
            .show(fragmentManager, FullScreenDialogFragment.TAG)
    }

    private inner class ApplicationLifecycleMonitor : ActivityLifecycleCallbacks, ComponentCallbacks2 {
        // ComponentCallbacks
        @Deprecated("Deprecated in Java")
        override fun onTrimMemory(level: Int) {
            // Other levels say nothing about whether the app is shown: one follows the hiding of a UI, too.
            @Suppress("DEPRECATION")
            if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return

            isInBackground = true
            val hide = if (::databaseMaintenance.isInitialized) databaseMaintenance.onHidden() else null

            // Give the buckets some time to finish sync, then stop them
            Handler(Looper.getMainLooper()).postDelayed({
                if (!isInBackground) {
                    return@postDelayed
                }

                mBuckets.account.stop()
                AppLog.add(AppLog.Type.SYNC, "Stopped account bucket (Simplenote)")

                mBuckets.notes.stop()
                AppLog.add(AppLog.Type.SYNC, "Stopped note bucket (Simplenote)")

                mBuckets.tags.stop()
                AppLog.add(AppLog.Type.SYNC, "Stopped tag bucket (Simplenote)")

                mBuckets.preferences.stop()
                AppLog.add(AppLog.Type.SYNC, "Stopped preference bucket (Simplenote)")
            }, TEN_SECONDS_MILLIS.toLong())

            // As late, and after the saves made on the way out: it holds the database, which they need.
            if (hide != null) {
                Handler(Looper.getMainLooper()).postDelayed({
                    mBuckets.notes.whenAllStored { databaseMaintenance.run(hide) }
                }, TEN_SECONDS_MILLIS.toLong())
            }

            val syncWorkRequest = PeriodicWorkRequest.Builder(
                SyncWorker::class.java,
                PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS,
                TimeUnit.MILLISECONDS
            )
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, ONE_MINUTE_MILLIS.toLong(), TimeUnit.MILLISECONDS)
                .setInitialDelay(TWENTY_SECONDS_MILLIS.toLong(), TimeUnit.MILLISECONDS)
                .addTag(TAG_SYNC)
                .build()
            WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
                TAG_SYNC,
                ExistingPeriodicWorkPolicy.REPLACE,
                syncWorkRequest
            )
            Log.d("Simplenote.onTrimMemory", "Started worker")

            // Send analytics if app is in the background
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.APPLICATION_CLOSED,
                AnalyticsTracker.CATEGORY_USER,
                "application_closed"
            )
            AnalyticsTracker.flush()
            AppLog.add(AppLog.Type.ACTION, "App closed")
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            AppLog.add(AppLog.Type.LAYOUT, DisplayUtils.getDisplaySizeAndOrientation(this@Simplenote))
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit

        // ActivityLifecycleCallbacks
        private var startedActivities = 0
        private val widgetRefreshHandler = Handler(Looper.getMainLooper())
        private val refreshWidgets = Runnable {
            if (startedActivities == 0) {
                mBuckets.notes.whenAllStored { WidgetUtils.updateNoteWidgets(applicationContext) }
            }
        }

        @SuppressLint("LongLogTag")
        override fun onActivityResumed(activity: Activity) {
            if (isInBackground) {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.APPLICATION_OPENED,
                    AnalyticsTracker.CATEGORY_USER,
                    "application_opened"
                )

                isInBackground = false
                AppLog.add(AppLog.Type.ACTION, "App opened")
                WorkManager.getInstance(applicationContext).cancelUniqueWork(TAG_SYNC)
                Log.d("Simplenote.onActivityResumed", "Stopped worker")
            }

            val activitySimpleName = activity.javaClass.simpleName

            mBuckets.account.start()
            AppLog.add(AppLog.Type.SYNC, "Started account bucket ($activitySimpleName)")
            mBuckets.preferences.start()
            AppLog.add(AppLog.Type.SYNC, "Started preference bucket ($activitySimpleName)")
            mBuckets.notes.start()
            AppLog.add(AppLog.Type.SYNC, "Started note bucket ($activitySimpleName)")
            mBuckets.tags.start()
            AppLog.add(AppLog.Type.SYNC, "Started tag bucket ($activitySimpleName)")
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (::databaseMaintenance.isInitialized) {
                databaseMaintenance.onShown()
            }
        }

        override fun onActivityStarted(activity: Activity) {
            if (::databaseMaintenance.isInitialized) {
                databaseMaintenance.onShown()
            }
            currentActivity = activity
            startedActivities++
        }

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) {
            startedActivities--
            // The launcher misses a refresh sent while it is out of view, so the widgets are refreshed again once the
            // app is left. And once more later: from Recents the app stops before the launcher listens, and leaving
            // changes a component of ours, after which the launcher rebuilds the widgets and can miss one again.
            if (startedActivities == 0 && !activity.isChangingConfigurations) {
                widgetRefreshHandler.removeCallbacks(refreshWidgets)
                widgetRefreshHandler.post(refreshWidgets)
                widgetRefreshHandler.postDelayed(refreshWidgets, SECOND_WIDGET_REFRESH_MILLIS)
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private inner class VerificationListener : Consumer<AccountStatus> {
        override fun accept(status: AccountStatus) {
            when (status) {
                is AccountStatus.Verified -> dismissReviewAccountDialog()
                is AccountStatus.Unverified -> if (status.hasSentEmail) {
                    showWaitingOnEmailConfirmation()
                } else {
                    showUnverifiedAccount()
                }
                else -> Unit
            }
        }
    }

    companion object {
        const val DELETED_NOTE_ID = "deletedNoteId"
        const val SELECTED_NOTE_ID = "selectedNoteId"
        const val SCROLL_POSITION_PREFERENCES = "scroll_position"
        const val SYNC_TIME_PREFERENCES = "sync_time"
        const val TAG = "Simplenote"
        const val ONE_MINUTE_MILLIS = 60 * 1000
        const val TEN_SECONDS_MILLIS = 10 * 1000
        const val TWENTY_SECONDS_MILLIS = 20 * 1000
        private const val SECOND_WIDGET_REFRESH_MILLIS = 3000L

        private const val TAG_SYNC = "sync"
        private const val HEARTBEAT_TIMEOUT = WebSocketManager.HEARTBEAT_INTERVAL * 2L

        // The application instance lives for the whole process, so the static reference cannot leak.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var sInstance: Simplenote? = null

        @JvmStatic
        fun analyticsIsEnabled(): Boolean {
            // Static callers can run before injection creates the buckets, when only the choice kept on the
            // device can be read, or, in unit tests, without an application at all.
            val app = sInstance?.takeIf { it.baseContext != null } ?: return true
            if (!app.bucketsAreInitialized()) {
                return PrefUtils.keptAnalyticsChoice(PreferenceManager.getDefaultSharedPreferences(app))
            }

            return EntryPointAccessors.fromApplication(app, PreferencesEntryPoint::class.java)
                .preferencesRepository()
                .analyticsEnabledSnapshot()
        }
    }
}
