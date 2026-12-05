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
        val remotePrefs = getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
        if (intent?.action == ACTION_STOP) {
            remotePrefs.edit().putBoolean(PREF_AUDIO_STANDBY_OPTED_IN, false).apply()
            val wasAudioStandby = isAudioStandbyActive
            markStopped()
            if (wasAudioStandby) {
                RemoteSessionService.stopRemoteAudioOnly()
            } else {
                RemoteSessionService.stopRemoteCamera()
                RemoteSessionService.stopRemoteAudioOnly()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        // Handle START_STICKY OS restart (intent == null) by restoring Audio Standby if opted in.
        val resolvedAction = intent?.action ?: if (
            remotePrefs.getBoolean(PREF_AUDIO_STANDBY_OPTED_IN, false) &&
            !com.airlink.transfer.remote.security.ChildAuthorizationStore(applicationContext).load().remoteAccessPaused
        ) {
            ACTION_START_AUDIO_STANDBY
        } else {
            markStopped()
            stopSelf()
            return START_NOT_STICKY
        }

        if (resolvedAction == ACTION_DOWNGRADE_TO_AUDIO_STANDBY) {
            val hasMicPerm = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMicPerm) {
                markStopped()
                stopSelf()
                return START_NOT_STICKY
            }
            val notif = buildNotification(front = false, withAudio = true, audioOnly = true, standbyOnly = true)
            try {
                promoteToForeground(notif, audioOnly = true, withAudio = true)
                isRunning = true
                hasCameraFgs = false
                hasMicrophoneFgs = true
                isAudioStandbyActive = true
                activeMode = "audio_standby"
                RemoteSessionService.stopRemoteAudioOnly()
                ServerState.updateRemote {
                    it.copy(childAudioStandbyActive = true, isRemoteAudioOnlyActive = false)
                }
            } catch (_: Exception) {
                markStopped()
                stopSelf()
                return START_NOT_STICKY
            }
            return START_STICKY
        }

        val audioStandbyOnly = resolvedAction == ACTION_START_AUDIO_STANDBY
        val audioOnly = resolvedAction == ACTION_START_AUDIO_ONLY || audioStandbyOnly
        val front = intent?.getBooleanExtra(EXTRA_FRONT, false) ?: false
        val withAudio = (intent?.getBooleanExtra(EXTRA_AUDIO, false) ?: false) || audioOnly
        val resolution = intent?.getStringExtra(EXTRA_RESOLUTION) ?: "720p"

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

        val notif = buildNotification(front, withAudio, audioOnly, standbyOnly = audioStandbyOnly)
        try {
            promoteToForeground(notif, audioOnly, withAudio)
            isRunning = true
            hasCameraFgs = !audioOnly
            hasMicrophoneFgs = audioOnly || withAudio
            if (audioStandbyOnly) {
                isAudioStandbyActive = true
            }
            activeMode = when {
                audioStandbyOnly -> "audio_standby"
                audioOnly -> "audio_only"
                withAudio -> "camera_mic"
                else -> "camera_only"
            }
            if (audioStandbyOnly) {
                remotePrefs.edit().putBoolean(PREF_AUDIO_STANDBY_OPTED_IN, true).apply()
                // Owner explicitly armed Microphone Standby while app was visible.
                // Capture stays off until an authorized remote session sends request_audio_view.
                ServerState.updateRemote {
                    it.copy(
                        childAudioStandbyActive = true,
                        errorMessage = "",
                        statusMessage = "Remote Microphone Standby armed (no audio captured until session listens)."
                    )
                }
                RemoteSessionService.activeInstance?.sendDeviceStatusUpdate()
            } else if (audioOnly) {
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
                    childAudioStandbyActive = false,
                    errorMessage = "Android blocked camera/microphone service start from current state (${ex.message})."
                )
            }
            if (audioOnly && !audioStandbyOnly) {
                RemoteSessionService.reportAudioRejected(
                    "Android restricted microphone service start (${ex.message}). Enable Remote Audio Standby while AirLink is open."
                )
            } else if (!audioOnly) {
                RemoteSessionService.reportCameraRejected(
                    "Android restricted background Camera start (${ex.message}). Open AirLink on Child to allow."
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        return if (audioStandbyOnly || isAudioStandbyActive) START_STICKY else START_NOT_STICKY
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
        RemoteSessionService.stopRemoteCamera()
        RemoteSessionService.stopRemoteAudioOnly()
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep owner-armed Audio Standby alive when the Child app UI is swiped closed from Recents.
        if (!isAudioStandbyActive && activeMode != "audio_only") {
            markStopped()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        markStopped()
        super.onDestroy()
    }

    private fun markStopped() {
        isRunning = false
        hasCameraFgs = false
        hasMicrophoneFgs = false
        isAudioStandbyActive = false
        activeMode = ""
        ServerState.updateRemote {
            it.copy(
                isRemoteCameraActive = false,
                isRemoteAudioOnlyActive = false,
                childAudioStandbyActive = false,
                isTorchOn = false
            )
        }
    }

    private fun buildNotification(
        front: Boolean,
        withAudio: Boolean,
        audioOnly: Boolean,
        standbyOnly: Boolean = false
    ): Notification {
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
            standbyOnly -> "Microphone standby armed (zero capture until authorized parent requests Listen). Tap Stop anytime."
            audioOnly -> "Streaming one-way microphone audio to authorized parent. Tap Stop to end."
            front && withAudio -> "Front camera + microphone streaming live. Tap Stop anytime."
            front -> "Front camera video streaming live. Tap Stop anytime."
            withAudio -> "Rear camera + microphone streaming live. Tap Stop anytime."
            else -> "Rear camera video streaming live. Tap Stop anytime."
        }

        val title = when {
            standbyOnly -> "Remote Audio Standby Armed"
            audioOnly -> "Remote Microphone Active"
            else -> "Remote Camera Active"
        }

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
        const val PREF_AUDIO_STANDBY_OPTED_IN = "child_audio_standby_opted_in"
        const val NOTIFICATION_ID = 3006
        const val ACTION_START_AUDIO_STANDBY = "com.airlink.transfer.REMOTE_AUDIO_STANDBY"
        const val ACTION_START_AUDIO_ONLY = "com.airlink.transfer.REMOTE_AUDIO_ONLY"
        const val ACTION_DOWNGRADE_TO_AUDIO_STANDBY = "com.airlink.transfer.REMOTE_AUDIO_DOWNGRADE_STANDBY"
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_CAMERA_STOP"
        const val EXTRA_FRONT = "front"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_RESOLUTION = "resolution"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var hasCameraFgs: Boolean = false
            private set

        @Volatile
        var hasMicrophoneFgs: Boolean = false
            private set

        @Volatile
        var isAudioStandbyActive: Boolean = false
            private set

        @Volatile
        var activeMode: String = ""
            private set
    }
}
