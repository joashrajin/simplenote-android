package org.wordpress.passcodelock

class AppLockManager private constructor() {
    private var currentAppLocker: AbstractAppLock? = null

    fun isAppLockFeatureEnabled(): Boolean = currentAppLocker != null

    fun setCurrentAppLock(newAppLocker: AbstractAppLock?) {
        currentAppLocker?.disable()
        currentAppLocker = newAppLocker
    }

    fun getAppLock(): AbstractAppLock? = currentAppLocker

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
