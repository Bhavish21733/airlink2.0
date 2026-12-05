package com.airlink.transfer.remote.fcm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.security.AuditLogStore
import com.airlink.transfer.remote.security.ChildAuthorizationPolicy
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import com.airlink.transfer.remote.service.RemoteSessionService
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles high-priority FCM wake signals conservatively:
 * - Verifies signed-in account and ChildAuthorizationPolicy (pause/controller allowlist).
 * - Requires PRIORITY_HIGH delivery before attempting best-effort standby wake.
 * - Never crashes or silently swallows OS FGS blocks; records audit logs and shows an explicit
 *   pending-action notification when Android restricts background FGS start.
 */
class AirLinkMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        scope.launch {
            val authRepo = FirebaseAuthRepository(applicationContext)
            if (authRepo.isSignedIn()) {
                DeviceRegistryRepository(applicationContext, authRepo).updateFcmToken(token)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val type = message.data["type"] ?: return
        if (type != "REMOTE_WAKE") return

        val authRepo = FirebaseAuthRepository(applicationContext)
        if (!authRepo.isSignedIn()) return

        val fromDevice = message.data["fromDeviceId"] ?: ""
        val targetDevice = message.data["targetDeviceId"] ?: ""
        val localDeviceId = authRepo.getOrCreateDeviceId()
        if (targetDevice.isNotBlank() && targetDevice != localDeviceId) return

        val auditStore = AuditLogStore(applicationContext)
        val childAuth = ChildAuthorizationStore(applicationContext).load()
        val policyDecision = ChildAuthorizationPolicy.evaluateSessionRequest(childAuth, fromDevice)
        if (!policyDecision.allowed) {
            auditStore.record("fcm_wake_blocked", "Rejected REMOTE_WAKE from $fromDevice: ${policyDecision.reason}")
            return
        }

        if (message.priority != RemoteMessage.PRIORITY_HIGH) {
            auditStore.record(
                "fcm_wake_downgraded",
                "FCM wake arrived at priority=${message.priority} (not HIGH); background FGS skipped."
            )
            ServerState.updateRemote {
                it.copy(
                    pendingActionMessage = "Controller $fromDevice tried to reach this phone while FCM was throttled by Android battery optimization."
                )
            }
            showWakeNotification(
                fromDevice = fromDevice.ifBlank { "Parent Device" },
                subtitle = "FCM wake arrived without high priority. Tap to open AirLink."
            )
            return
        }

        if (RemoteSessionService.activeInstance != null &&
            ServerState.state.value.remote.signalingConnected
        ) {
            auditStore.record("fcm_wake_already_online", "Ignored redundant REMOTE_WAKE from $fromDevice while signaling is already connected.")
            return
        }

        auditStore.record("fcm_wake", "Received high-priority wake push from $fromDevice")

        try {
            val svc = Intent(applicationContext, RemoteSessionService::class.java).apply {
                action = RemoteSessionService.ACTION_START_STANDBY
            }
            ContextCompat.startForegroundService(applicationContext, svc)
        } catch (ex: Exception) {
            val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ex is android.app.ForegroundServiceStartNotAllowedException
            ) {
                "Android restricted background FGS start from FCM wake on API ${Build.VERSION.SDK_INT}."
            } else {
                "Background wake could not start standby service: ${ex.message}"
            }
            auditStore.record("fcm_wake_fgs_blocked", detail)
            ServerState.updateRemote { it.copy(pendingActionMessage = detail) }
        }

        showWakeNotification(
            fromDevice = fromDevice.ifBlank { "Parent Device" },
            subtitle = "Waking AirLink signaling to connect. Tap to open AirLink."
        )
    }

    private fun showWakeNotification(fromDevice: String, subtitle: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirLink Remote Wake",
            NotificationManager.IMPORTANCE_HIGH
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            5103,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Remote Wake from $fromDevice")
            .setContentText(subtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()

        nm.notify(NOTIF_ID, notif)
    }

    companion object {
        private const val CHANNEL_ID = "airlink_remote_wake"
        private const val NOTIF_ID = 4105
    }
}
