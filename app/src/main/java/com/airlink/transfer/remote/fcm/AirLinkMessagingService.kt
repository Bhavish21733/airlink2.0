package com.airlink.transfer.remote.fcm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.service.RemoteSessionService
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles best-effort FCM wake pushes.
 * Android Doze/OEM background limits may delay or restrict silent background execution,
 * so this service always posts a clear user-visible wake notification and attempts session readiness safely.
 */
class AirLinkMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        val authRepo = FirebaseAuthRepository(applicationContext)
        val registry = DeviceRegistryRepository(applicationContext, authRepo)
        CoroutineScope(Dispatchers.IO).launch {
            registry.updateFcmToken(token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val type = message.data["type"] ?: return
        if (type != "REMOTE_WAKE") return

        val fromDevice = message.data["fromDeviceId"] ?: "Controller"
        showWakeNotification(fromDevice)

        // Best-effort attempt to bring RemoteSessionService online when Android OS permits it
        // (high-priority FCM exempts foreground service starts on many paths, but not guaranteed under all OEMs).
        try {
            val intent = Intent(applicationContext, RemoteSessionService::class.java).apply {
                action = RemoteSessionService.ACTION_START_STANDBY
            }
            ContextCompat.startForegroundService(applicationContext, intent)
        } catch (_: Exception) {
            // Notification posted above allows the user to tap and bring the app online manually.
        }
    }

    private fun showWakeNotification(fromDevice: String) {
        val channelId = "airlink_remote_wake"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                "AirLink Remote Connection Requests",
                NotificationManager.IMPORTANCE_HIGH
            )
        )

        val openIntent = PendingIntent.getActivity(
            this,
            2001,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Remote Connection Request")
            .setContentText("Device '$fromDevice' wants to connect via AirLink Remote.")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()

        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(2002, notification)
        }
    }
}
