package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.view.Window
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.IntentUtils
import org.wordpress.passcodelock.DefaultAppLock
import org.wordpress.passcodelock.PasscodeUnlockActivity

/**
 * The DefaultAppLock class opens the activity using the application context, and using the flag
 * FLAG_ACTIVITY_NEW_TASK, and as we don't have any custom affinities in the app, this means that
 * when the app is already open, the system will bring the existing task to foreground, and add the
 * PasscodeUnlockActivity to it.
 * And the fact that the widget configuration activities are part of the launcher's stack, this causes an issue,
 * as when we quit the PasscodeUnlockActivity, we will go to the previous screen in the application's stack, instead
 * of the widget configuration activity.
 *
 * This custom AppLock class fixes this, by launching the PasscodeUnlockActivity in the same stack when the resumed
 * activity is the widget configuration one.
 *
 * This logic was added here as the passcode library is in maintenance mode, and we don't want to break something
 * by introducing some new changes to it.
 */
class SimplenoteAppLock(app: Application) : DefaultAppLock(app) {
    private var isAlreadyLocked = false
    private var isSigningOut = false

    override fun onActivityDestroyed(activity: Activity) {
        super.onActivityDestroyed(activity)
        if (activity is BaseNoteWidgetConfigureActivity && !activity.isChangingConfigurations) {
            isAlreadyLocked = false
        }
    }

    /**
     * Once the lifecycle callbacks are unregistered, [onActivityDestroyed] can no longer clear
     * [isAlreadyLocked], for example when logging out from an unlock screen over a widget configure
     * activity clears the passcode. Clear it here so the next lock starts fresh.
     */
    override fun disable() {
        super.disable()
        isAlreadyLocked = false
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !is AboutActivity) {
            DisplayUtils.disableScreenshotsIfLocked(activity)
        }
        if (activity is BaseNoteWidgetConfigureActivity && isPasswordLocked() && !isAlreadyLocked) {
            val intent = Intent(activity.applicationContext, PasscodeUnlockActivity::class.java)
            activity.startActivity(intent)
            isAlreadyLocked = true
            markUnlockPending()
            cover(activity)
        } else {
            super.onActivityResumed(activity)
        }
    }

    override fun otherWindows(activity: Activity): List<Window> =
        listOfNotNull((activity as? BaseNoteWidgetConfigureActivity)?.dialogWindow)

    override fun canSignOutToResetPasscode(): Boolean = true

    /**
     * Logs out the same way Settings does (which also clears the passcode and its Keystore key),
     * then restarts at the note list so it shows the login screen.
     */
    override fun signOutToResetPasscode(activity: Activity) {
        if (isSigningOut) {
            return
        }
        isSigningOut = true
        AppLog.add(AppLog.Type.ACTION, "Tapped log out to reset passcode (PasscodeUnlockActivity)")
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.USER_SIGNED_OUT,
            AnalyticsTracker.CATEGORY_USER,
            "passcode_reset_sign_out_button",
        )

        AuthUtils.logOut(activity) {
            isSigningOut = false
            if (activity.isFinishing || activity.isDestroyed) {
                return@logOut
            }
            val intent = IntentUtils.maybeAliasedIntent(activity)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            activity.startActivity(intent)
        }
    }
}
