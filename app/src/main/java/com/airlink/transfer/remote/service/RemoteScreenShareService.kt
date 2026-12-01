package com.airlink.transfer.remote.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.model.ServerState

/**
 * Dedicated foreground service holding a reusable MediaProjection grant for Remote Screen Viewing.
 * Once armed in Child 1-Time Setup, the Parent can view & stop screen repeatedly without re-prompting.
 */
class RemoteScreenShareService : Service() {

    private var ownProjection: MediaProjection? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            activeProjection = null
            ownProjection = null
            ServerState.updateRemote { it.copy(isScreenMirrorArmed = false, isRemoteScreenActive = false) }
            RemoteSessionService.stopRemoteScreenShare()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            RemoteSessionService.stopRemoteScreenShare()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val armOnly = intent?.getBooleanExtra(EXTRA_ARM_ONLY, false) ?: false

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        runCatching { ownProjection?.unregisterCallback(projectionCallback) }
        runCatching { ownProjection?.stop() }

        projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
        ownProjection = projection
        activeProjection = projection
        ServerState.updateRemote { it.copy(isScreenMirrorArmed = true) }

        if (!armOnly) {
            RemoteSessionService.attachMediaProjectionForRemoteView(projection)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        RemoteSessionService.stopRemoteScreenShare()
        runCatching { ownProjection?.unregisterCallback(projectionCallback) }
        runCatching { ownProjection?.stop() }
        ownProjection = null
        activeProjection = null
        ServerState.updateRemote { it.copy(isScreenMirrorArmed = false, isRemoteScreenActive = false) }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val channelId = "airlink_remote_screen"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                "AirLink Child Screen Protection",
                NotificationManager.IMPORTANCE_LOW
            )
        )

        val openIntent = PendingIntent.getActivity(
            this,
            3001,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3002,
            Intent(this, RemoteScreenShareService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AirLink Screen Mirror Ready")
            .setContentText("Parent phone can view screen remotely when needed.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Disable", stopIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 3005
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_SCREEN_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ARM_ONLY = "arm_only"

        @Volatile
        var activeProjection: MediaProjection? = null
    }
}
