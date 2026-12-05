package com.airlink.transfer.remote.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.airlink.transfer.MainActivity
import com.airlink.transfer.data.NotificationPrivacyPrefs
import com.airlink.transfer.data.PersistentTelemetryStore
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.ChildCallState
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.AuditLogStore
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import com.airlink.transfer.service.NotificationSyncService

/**
 * WorkManager job enqueued on BOOT_COMPLETED and MY_PACKAGE_REPLACED.
 * Avoids launching restricted dataSync foreground services directly from boot callbacks on Android 14-16;
 * instead refreshes Firebase/FCM registration so best-effort wake stays reachable and prompts the user
 * to reopen standby if continuous signaling is desired.
 */
class StandbySyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        RemoteScreenShareService.reconcileProcessState(applicationContext)

        val authRepo = FirebaseAuthRepository(applicationContext)
        if (!authRepo.isSignedIn()) {
            return Result.success()
        }

        val remotePrefs = applicationContext.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
        val role = if (remotePrefs.getString("device_role", RemoteRole.MANAGED.wireValue) == RemoteRole.CONTROLLER.wireValue) {
            RemoteRole.CONTROLLER
        } else {
            RemoteRole.MANAGED
        }

        val registryRepo = DeviceRegistryRepository(applicationContext, authRepo)
        val regResult = registryRepo.registerCurrentDevice(role = role, explicitRestore = false)

        if (role == RemoteRole.MANAGED) {
            val paused = ChildAuthorizationStore(applicationContext).load().remoteAccessPaused
            val privacyCfg = NotificationPrivacyPrefs(applicationContext).load()
            val notifActive = !paused &&
                NotificationSyncService.isSupported() &&
                NotificationSyncService.isEnabled(applicationContext) &&
                privacyCfg.syncEnabled
            val notifs = if (notifActive) {
                PersistentTelemetryStore.loadNotifications(applicationContext)
            } else {
                emptyList()
            }
            val callSupported = CallSyncBridge.isSupported()
            val callGranted = callSupported && CallSyncBridge.hasPermission(applicationContext)
            val callActive = !paused && callSupported && callGranted && CallSyncBridge.isOptedIn(applicationContext)
            val calls = if (callActive) {
                CallSyncBridge.readAndCacheRecentCalls(applicationContext)
            } else {
                emptyList()
            }
            val callState = if (callActive) {
                PersistentTelemetryStore.loadCallState(applicationContext)
            } else {
                ChildCallState()
            }
            registryRepo.syncChildTelemetryToCloud(
                notifications = notifs,
                calls = calls,
                callState = callState,
                notificationSyncSupported = NotificationSyncService.isSupported(),
                notificationSyncEnabled = notifActive,
                notificationListenerConnected = NotificationSyncService.listenerConnected.value,
                callLogSupported = callSupported,
                callLogGranted = callGranted,
                callSyncEnabled = callActive,
                audioStandbyActive = RemoteCameraService.isAudioStandbyActive
            )
            if (NotificationSyncService.isEnabled(applicationContext) && !NotificationSyncService.listenerConnected.value) {
                NotificationSyncService.requestRebindIfPermitted(applicationContext)
            }
            val standbyOptedIn = remotePrefs.getBoolean("standby_opted_in", false)
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batteryExempt = pm?.isIgnoringBatteryOptimizations(applicationContext.packageName) == true
            if (standbyOptedIn && !paused && batteryExempt && RemoteSessionService.activeInstance == null) {
                runCatching {
                    ContextCompat.startForegroundService(
                        applicationContext,
                        Intent(applicationContext, RemoteSessionService::class.java).apply {
                            action = RemoteSessionService.ACTION_START_STANDBY
                        }
                    )
                }
            }
        }

        AuditLogStore(applicationContext).record(
            "boot_sync",
            if (regResult.isSuccess) {
                "Synced device registration & FCM token via WorkManager after reboot/update."
            } else {
                "WorkManager boot sync skipped or failed: ${regResult.exceptionOrNull()?.message ?: "offline"}"
            }
        )

        if (role == RemoteRole.MANAGED && remotePrefs.getBoolean("standby_opted_in", false)) {
            postRebootStandbyReminder()
        }

        return if (regResult.isSuccess) Result.success() else Result.retry()
    }

    private fun postRebootStandbyReminder() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirLink Standby Recovery",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            applicationContext,
            5102,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Phone restarted — tap to resume live standby")
            .setContentText("Push wake is synced. Screen share and live background standby require opening AirLink.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Android cleared prior screen sharing on reboot and limits boot foreground services. " +
                        "High-priority FCM wake remains registered; tap to reopen AirLink Standby."
                )
            )
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        nm.notify(NOTIF_ID, notif)
    }

    companion object {
        private const val CHANNEL_ID = "airlink_standby_recovery"
        private const val NOTIF_ID = 4199
    }
}
