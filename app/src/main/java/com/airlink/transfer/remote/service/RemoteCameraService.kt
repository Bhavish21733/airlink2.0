package com.airlink.transfer.remote.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.MainActivity

/**
 * Dedicated foreground service for authorized WebRTC camera (+ optional mic) streaming.
 * Enforces Android 14-16 while-in-use restrictions: must only start from visible/foreground consent.
 */
class RemoteCameraService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            RemoteSessionService.stopRemoteCamera()
            stopSelf()
            return START_NOT_STICKY
        }

        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            RemoteSessionService.reportCameraRejected("CAMERA runtime permission not granted.")
            stopSelf()
            return START_NOT_STICKY
        }

        val front = intent?.getBooleanExtra(EXTRA_FRONT, false) ?: false
        val includeAudio = intent?.getBooleanExtra(EXTRA_AUDIO, false) ?: false
        val resolution = intent?.getStringExtra(EXTRA_RESOLUTION) ?: "720p"

        val hasAudio = includeAudio && ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notification = buildNotification(front, hasAudio)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (hasAudio) {
                    fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (sec: SecurityException) {
            RemoteSessionService.reportCameraRejected(
                "Child phone needs 'Display over other apps' (My -> Permissions -> Background Camera/Mic) or AirLink open."
            )
            stopSelf()
            return START_NOT_STICKY
        }

        RemoteSessionService.attachCameraForRemoteView(front, hasAudio, resolution)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        RemoteSessionService.stopRemoteCamera()
        super.onDestroy()
    }

    private fun buildNotification(front: Boolean, withAudio: Boolean): Notification {
        val channelId = "airlink_remote_camera"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                "AirLink Remote Camera Session",
                NotificationManager.IMPORTANCE_LOW
            )
        )

        val openIntent = PendingIntent.getActivity(
            this,
            3020,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3021,
            Intent(this, RemoteCameraService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        val camLabel = if (front) "Front Camera" else "Rear Camera"
        val micLabel = if (withAudio) " + Mic" else ""
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Remote $camLabel$micLabel Active")
            .setContentText("Encrypted WebRTC stream active. Tap Stop anytime.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Camera", stopIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 3006
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_CAMERA_STOP"
        const val EXTRA_FRONT = "front"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_RESOLUTION = "resolution"
    }
}
