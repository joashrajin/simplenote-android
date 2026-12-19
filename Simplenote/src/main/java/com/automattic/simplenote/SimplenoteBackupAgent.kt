package com.automattic.simplenote

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import android.util.Log
import com.automattic.simplenote.utils.WordPressTokenStore
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.IOException

open class SimplenoteBackupAgent : BackupAgent() {
    override fun onBackup(
        oldState: ParcelFileDescriptor?,
        data: BackupDataOutput,
        newState: ParcelFileDescriptor
    ) {
    }

    override fun onRestore(
        data: BackupDataInput,
        appVersionCode: Int,
        newState: ParcelFileDescriptor
    ) {
    }

    override fun onFullBackup(data: FullBackupDataOutput?) {
        val tokenPrepared = WordPressTokenStore.from(this).prepareForBackup()
        val passcodePrepared = PasscodePreferenceStore.from(this).prepareForBackup()
        if (!tokenPrepared || !passcodePrepared) {
            throw IOException("Unable to scrub sensitive preferences before backup")
        }

        super.onFullBackup(data)
    }

    override fun onRestoreFinished() {
        super.onRestoreFinished()

        if (!WordPressTokenStore.from(this).clearTokenWithRetry()) {
            Log.e(TAG, "Unable to clear the restored WordPress token")
        }
        if (!PasscodePreferenceStore.from(this).clearPasscodeWithRetry()) {
            Log.e(TAG, "Unable to clear the restored passcode")
        }
    }

    companion object {
        private const val TAG = "SimplenoteBackupAgent"
    }
}