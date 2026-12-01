package com.airlink.transfer.remote.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.security.AuditLogStore

/**
 * Dedicated Foreground Service for active remote camera / one-way microphone sessions.
 * Uses FOREGROUND_SERVICE_TYPE_CAMERA | MICROPHONE when video+audio is requested, or
 * FOREGROUND_SERVICE_TYPE_MICROPHONE for one-way audio-only mode.
 */
class RemoteCameraService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            markStopped()
            RemoteSessionService.activeInstance?.sendControlCommand("stop_camera_view")
            stopSelf()
            return START_NOT_STICKY
        }

        val audioOnly = intent.action == ACTION_START_AUDIO_ONLY
        val front = intent.getBooleanExtra(EXTRA_FRONT, false)
        val withAudio = intent.getBooleanExtra(EXTRA_AUDIO, false) || audioOnly
        val resolution = intent.getStringExtra(EXTRA_RESOLUTION) ?: "720p"

        val hasCamPerm = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val hasMicPerm = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if ((!audioOnly && !hasCamPerm) || (withAudio && !hasMicPerm)) {
            markStopped()
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification(front, withAudio, audioOnly)
        try {
            promoteToForeground(notif, audioOnly, withAudio)
            isRunning = true
            activeMode = if (audioOnly) "audio_only" else if (withAudio) "camera_mic" else "camera_only"
            if (audioOnly) {
                RemoteSessionService.attachAudioOnlyForRemoteView()
            } else {
                RemoteSessionService.attachCameraForRemoteView(front, withAudio, resolution)
            }
        } catch (ex: Exception) {
            markStopped()
            AuditLogStore(applicationContext).record(
                "camera_fgs_blocked",
                "Failed to start RemoteCameraService FGS: ${ex.message}"
            )
            ServerState.updateRemote {
                it.copy(
                    isRemoteCameraActive = false,
                    isRemoteAudioOnlyActive = false,
                    errorMessage = "Android blocked camera/microphone service start from current state (${ex.message})."
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    // Validated across all 4 variant merged manifests by CI gate; avoids AGP 8.13.2 Lint bug #336738732 in play flavor.
    @SuppressLint("ForegroundServiceType")
    private fun promoteToForeground(notification: Notification, audioOnly: Boolean, withAudio: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fgsType = if (audioOnly) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else if (withAudio) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
        AuditLogStore(applicationContext).record(
            "camera_fgs_timeout",
            "Android stopped camera/mic foreground service on timeout (type=$fgsType)."
        )
        markStopped()
        RemoteSessionService.activeInstance?.sendControlCommand("stop_camera_view")
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        markStopped()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        markStopped()
        super.onDestroy()
    }

    private fun markStopped() {
        isRunning = false
        activeMode = ""
        ServerState.updateRemote {
            it.copy(
                isRemoteCameraActive = false,
                isRemoteAudioOnlyActive = false,
                isTorchOn = false
            )
        }
    }

    private fun buildNotification(front: Boolean, withAudio: Boolean, audioOnly: Boolean): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirLink Remote Camera & Mic",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            3008,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3009,
            Intent(this, RemoteCameraService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val label = when {
            audioOnly -> "Streaming one-way microphone audio to authorized parent. Tap Stop to end."
            front && withAudio -> "Front camera + microphone streaming live. Tap Stop anytime."
            front -> "Front camera video streaming live. Tap Stop anytime."
            withAudio -> "Rear camera + microphone streaming live. Tap Stop anytime."
            else -> "Rear camera video streaming live. Tap Stop anytime."
        }

        val title = if (audioOnly) "Remote Microphone Active" else "Remote Camera Active"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(
                if (audioOnly) android.R.drawable.ic_btn_speak_now else android.R.drawable.presence_video_online
            )
            .setContentTitle(title)
            .setContentText(label)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "airlink_remote_camera"
        const val NOTIFICATION_ID = 3006
        const val ACTION_START_AUDIO_ONLY = "com.airlink.transfer.REMOTE_AUDIO_ONLY"
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_CAMERA_STOP"
        const val EXTRA_FRONT = "front"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_RESOLUTION = "resolution"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var activeMode: String = ""
            private set
    }
}
