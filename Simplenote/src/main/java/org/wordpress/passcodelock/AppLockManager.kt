package org.wordpress.passcodelock

import android.app.Application

class AppLockManager private constructor() {
    private var currentAppLocker: AbstractAppLock? = null

    fun enableDefaultAppLockIfAvailable(currentApp: Application) {
        if (!DefaultAppLock.isSupportedApi()) return

        val existing = currentAppLocker
        if (existing != null) {
            if (existing is DefaultAppLock) {
                return
            }
            existing.disable()
        }

        val lock = DefaultAppLock(currentApp)
        currentAppLocker = lock
        lock.enable()
    }

    fun isDefaultLock(): Boolean = currentAppLocker is DefaultAppLock

    fun isAppLockFeatureEnabled(): Boolean =
        currentAppLocker != null && (!isDefaultLock() || DefaultAppLock.isSupportedApi())

    fun setCurrentAppLock(newAppLocker: AbstractAppLock?) {
        currentAppLocker?.disable()
        currentAppLocker = newAppLocker
    }

    fun getAppLock(): AbstractAppLock? = currentAppLocker

    fun setExtendedTimeout() {
        currentAppLocker?.setOneTimeTimeout(AbstractAppLock.EXTENDED_TIMEOUT_S)
    }

    companion object {
        @Volatile
        private var instance: AppLockManager? = null

        @JvmStatic
        fun getInstance(): AppLockManager =
            instance ?: synchronized(this) {
                instance ?: AppLockManager().also { instance = it }
            }
    }
}
