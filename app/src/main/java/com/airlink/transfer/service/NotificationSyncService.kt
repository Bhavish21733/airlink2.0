package com.airlink.transfer.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.model.SyncedNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class NotificationSyncService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val appName = try {
            val appInfo = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            sbn.packageName
        }

        val item = SyncedNotification(
            app = appName,
            title = title,
            text = text,
            timestamp = sbn.postTime,
            packageName = sbn.packageName
        )
        ServerState.addNotification(item)
        _liveEvents.tryEmit(item)
    }

    companion object {
        private val _liveEvents = MutableSharedFlow<SyncedNotification>(extraBufferCapacity = 64)
        val liveEvents: SharedFlow<SyncedNotification> = _liveEvents.asSharedFlow()

        fun isSupported(): Boolean = BuildConfig.NOTIFICATION_SYNC_SUPPORTED

        fun isEnabled(context: Context): Boolean {
            if (!isSupported()) return false
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val component = ComponentName(context, NotificationSyncService::class.java).flattenToString()
            return flat.split(":").any { it.equals(component, ignoreCase = true) }
        }
    }
}
