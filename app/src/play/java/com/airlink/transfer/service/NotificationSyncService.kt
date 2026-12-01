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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class NotificationSyncService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerConnected.value = true
        ServerState.updateRemote { it.copy(childNotificationListenerConnected = true) }
        runCatching {
            val active = activeNotifications ?: return
            for (sbn in active.takeLast(10)) {
                emitStatusBarNotification(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _listenerConnected.value = false
        ServerState.updateRemote { it.copy(childNotificationListenerConnected = false) }
        runCatching {
            requestRebind(ComponentName(this, NotificationSyncService::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            emitStatusBarNotification(sbn)
        }
    }

    private fun emitStatusBarNotification(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        if (sbn.packageName == packageName) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val text = shortText.ifBlank { bigText }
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
            packageName = sbn.packageName,
            key = "${sbn.key}|${sbn.postTime}"
        )
        ServerState.addNotification(item)
        _liveEvents.tryEmit(item)
    }

    companion object {
        private val _liveEvents = MutableSharedFlow<SyncedNotification>(extraBufferCapacity = 64)
        val liveEvents: SharedFlow<SyncedNotification> = _liveEvents.asSharedFlow()

        private val _listenerConnected = MutableStateFlow(false)
        val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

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

        fun requestRebindIfPermitted(context: Context): Boolean {
            if (!isEnabled(context)) return false
            return runCatching {
                requestRebind(ComponentName(context, NotificationSyncService::class.java))
                true
            }.getOrDefault(false)
        }
    }
}
