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
 * Dedicated foreground service for authorized WebRTC camera and/or one-way microphone streaming.
 */
class RemoteCameraService : Service() {

    private var isAudioOnlyMode = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                RemoteSessionService.stopRemoteCamera()
                RemoteSessionService.stopRemoteAudioOnly()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_AUDIO_ONLY -> {
                val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    RemoteSessionService.reportAudioRejected("Microphone permission not granted on child phone.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                isAudioOnlyMode = true
                val notification = buildNotification(front = false, withAudio = true, audioOnly = true)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } catch (sec: SecurityException) {
                    RemoteSessionService.reportAudioRejected(
                        "Child phone needs 'Display over other apps' (Background Camera/Mic permission) or AirLink open."
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                RemoteSessionService.attachAudioOnlyForRemoteView()
                return START_NOT_STICKY
            }
        }

        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            RemoteSessionService.reportCameraRejected("CAMERA permission not granted on child phone.")
            stopSelf()
            return START_NOT_STICKY
        }

        isAudioOnlyMode = false
        val front = intent?.getBooleanExtra(EXTRA_FRONT, false) ?: false
        val includeAudio = intent?.getBooleanExtra(EXTRA_AUDIO, false) ?: false
        val resolution = intent?.getStringExtra(EXTRA_RESOLUTION) ?: "720p"

        val hasAudio = includeAudio && ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notification = buildNotification(front, hasAudio, audioOnly = false)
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
                "Child phone needs 'Display over other apps' (Background Camera/Mic permission) or AirLink open."
            )
            stopSelf()
            return START_NOT_STICKY
        }

        RemoteSessionService.attachCameraForRemoteView(front, hasAudio, resolution)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (isAudioOnlyMode) {
            RemoteSessionService.stopRemoteAudioOnly()
        } else {
            RemoteSessionService.stopRemoteCamera()
        }
        super.onDestroy()
    }

    private fun buildNotification(front: Boolean, withAudio: Boolean, audioOnly: Boolean): Notification {
        val channelId = "airlink_remote_camera"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                "AirLink Remote Camera & Mic",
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

        val title = when {
            audioOnly -> "Remote One-Way Audio Active"
            front && withAudio -> "Remote Front Camera + Mic Active"
            front -> "Remote Front Camera Active"
            withAudio -> "Remote Rear Camera + Mic Active"
            else -> "Remote Rear Camera Active"
        }

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText("Encrypted WebRTC stream active.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 3006
        const val ACTION_START_AUDIO_ONLY = "com.airlink.transfer.REMOTE_AUDIO_ONLY"
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_CAMERA_STOP"
        const val EXTRA_FRONT = "front"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_RESOLUTION = "resolution"
    }
}
