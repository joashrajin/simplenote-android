package org.wordpress.passcodelock

import android.content.Context
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.AuthUtils

/**
 * Recovers from a passcode whose Keystore key is gone, where no PIN can ever verify again.
 * Instead of locking the user out for good, it signs out the way the Sign out button does
 * (Simperium deauth and reset of all four buckets), then clears the passcode and deletes the key
 * alias, so the caller can send the user to sign in again.
 *
 * Sign-out runs first: if anything fails part-way, the notes are already wiped and the app is
 * still locked, never unlocked with the notes on screen.
 */
internal class PasscodeKeyLossRecovery(
    private val signOut: (Context) -> Unit = AuthUtils::logOut,
) {
    fun recoverIfKeyLost(context: Context, appLock: AbstractAppLock?): Boolean {
        if (appLock == null || !appLock.isPasscodeKeyLost()) return false

        AppLog.add(Type.AUTH, "Passcode key missing from Keystore; signing out to recover")
        signOut(context)
        appLock.clearPasscodeAfterKeyLoss()
        return true
    }
}
