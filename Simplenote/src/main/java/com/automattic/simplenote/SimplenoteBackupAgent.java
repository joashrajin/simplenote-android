package com.automattic.simplenote;

import android.app.backup.BackupAgent;
import android.app.backup.BackupDataInput;
import android.app.backup.BackupDataOutput;
import android.app.backup.FullBackupDataOutput;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.automattic.simplenote.utils.WordPressTokenStore;

import org.wordpress.passcodelock.PasscodePreferenceStore;

import java.io.IOException;

public class SimplenoteBackupAgent extends BackupAgent {
    private static final String TAG = "SimplenoteBackupAgent";

    @Override
    public void onBackup(
            ParcelFileDescriptor oldState,
            BackupDataOutput data,
            ParcelFileDescriptor newState
    ) {
    }

    @Override
    public void onRestore(
            BackupDataInput data,
            int appVersionCode,
            ParcelFileDescriptor newState
    ) {
    }

    @Override
    public void onFullBackup(FullBackupDataOutput data) throws IOException {
        boolean tokenPrepared = WordPressTokenStore.from(this).prepareForBackup();
        boolean passcodePrepared = PasscodePreferenceStore.from(this).prepareForBackup();
        if (!tokenPrepared || !passcodePrepared) {
            throw new IOException("Unable to scrub sensitive preferences before backup");
        }

        super.onFullBackup(data);
    }

    @Override
    public void onRestoreFinished() {
        super.onRestoreFinished();

        if (!WordPressTokenStore.from(this).clearTokenWithRetry()) {
            Log.e(TAG, "Unable to clear the restored WordPress token");
        }
        if (!PasscodePreferenceStore.from(this).restoreFromBackup()) {
            Log.e(TAG, "Unable to migrate or clear the restored passcode");
        }
    }
}
