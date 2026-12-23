package com.automattic.simplenote.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.Simplenote.Companion.TEN_SECONDS_MILLIS
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.AppLog.Type
import com.google.common.util.concurrent.ListenableFuture
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors

class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : ListenableWorker(context, params) {

    private val bucketNote: Bucket<Note>?
    private val bucketPreference: Bucket<Preferences>?
    private val bucketAccount: Bucket<Account>?
    private val bucketTag: Bucket<Tag>?

    init {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            AppEntryPoint::class.java,
        )
        bucketNote = entryPoint.notesBucket()
        bucketTag = entryPoint.tagsBucket()
        bucketPreference = entryPoint.preferencesBucket()
        bucketAccount = entryPoint.accountBucket()
    }

    override fun onStopped() {
        super.onStopped()
        stopBuckets("onStopped")
    }

    override fun startWork(): ListenableFuture<Result> =
        CallbackToFutureAdapter.getFuture { completer ->
            AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(applicationContext))

            bucketAccount?.let {
                it.start()
                AppLog.add(Type.SYNC, "Started account bucket (SyncWorker)")
            }

            bucketNote?.let {
                it.start()
                AppLog.add(Type.SYNC, "Started note bucket (SyncWorker)")
            }

            bucketTag?.let {
                it.start()
                AppLog.add(Type.SYNC, "Started tag bucket (SyncWorker)")
            }

            bucketPreference?.let {
                it.start()
                AppLog.add(Type.SYNC, "Started preference bucket (SyncWorker)")
            }

            Log.d("SyncWorker.startWork", "Started buckets")

            val handler = Handler(Looper.getMainLooper())
            val completion = Runnable {
                if (isStopped) {
                    return@Runnable
                }

                stopBuckets("startWork")
                completer.set(Result.success())
            }
            handler.postDelayed(completion, TEN_SECONDS_MILLIS.toLong())
            completer.addCancellationListener(
                { handler.removeCallbacks(completion) },
                Runnable::run,
            )

            null
        }

    private fun stopBuckets(method: String) {
        if ((applicationContext as Simplenote).isInBackground) {
            bucketAccount?.let {
                it.stop()
                AppLog.add(Type.SYNC, "Stopped account bucket (SyncWorker)")
            }

            bucketNote?.let {
                it.stop()
                AppLog.add(Type.SYNC, "Stopped note bucket (SyncWorker)")
            }

            bucketTag?.let {
                it.stop()
                AppLog.add(Type.SYNC, "Stopped tag bucket (SyncWorker)")
            }

            bucketPreference?.let {
                it.stop()
                AppLog.add(Type.SYNC, "Stopped preference bucket (SyncWorker)")
            }

            Log.d("SyncWorker.$method", "Stopped buckets")
        }
    }
}
