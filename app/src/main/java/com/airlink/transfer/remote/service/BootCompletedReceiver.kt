package com.airlink.transfer.remote.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.airlink.transfer.remote.auth.FirebaseAuthRepository

/**
 * Handles BOOT_COMPLETED / MY_PACKAGE_REPLACED safely on Android 14-16:
 * 1. Immediately clears any stale armed MediaProjection flags so no false ready state persists.
 * 2. Enqueues StandbySyncWorker via WorkManager instead of attempting restricted dataSync FGS launch from boot.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }

        // MediaProjection tokens never survive process death or reboot.
        RemoteScreenShareService.reconcileProcessState(context)

        val authRepo = FirebaseAuthRepository(context)
        if (!authRepo.isSignedIn()) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<StandbySyncWorker>()
            .setConstraints(constraints)
            .build()

        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "airlink_boot_standby_sync",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
