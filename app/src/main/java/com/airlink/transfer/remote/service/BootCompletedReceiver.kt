package com.airlink.transfer.remote.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.remote.auth.FirebaseAuthRepository

/**
 * Automatically restores Cloud Standby protection after device reboot or app update.
 * Allows the child phone to stay online continuously without opening the app manually.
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

        val authRepo = FirebaseAuthRepository(context)
        if (!authRepo.isSignedIn()) return

        val remotePrefs = context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
        val wssUrl = remotePrefs.getString("wss_url", null)
            ?.takeIf { it.isNotBlank() }
            ?: BuildConfig.REMOTE_SIGNALING_WSS_URL
        if (wssUrl.isBlank()) return

        try {
            val svc = Intent(context, RemoteSessionService::class.java).apply {
                this.action = RemoteSessionService.ACTION_START_STANDBY
            }
            ContextCompat.startForegroundService(context, svc)
        } catch (_: Exception) {
            // Android 15+ may defer background FGS start until first network/user unlock if overlay wasn't granted.
        }
    }
}
