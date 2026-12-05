package com.airlink.transfer.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.data.NotificationPrivacyFilter
import com.airlink.transfer.data.NotificationPrivacyPrefs
import com.airlink.transfer.data.PersistentTelemetryStore
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import com.airlink.transfer.remote.service.RemoteCameraService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class NotificationSyncService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cloudSyncJob: Job? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerConnected.value = true
        ServerState.updateRemote { it.copy(childNotificationListenerConnected = true) }
        val privacyCfg = NotificationPrivacyPrefs(applicationContext).load()
        if (privacyCfg.syncEnabled && !ChildAuthorizationStore(applicationContext).load().remoteAccessPaused) {
            runCatching {
                val active = activeNotifications ?: emptyArray()
                for (sbn in active.takeLast(20)) {
                    emitStatusBarNotification(sbn, triggerCloudSync = false)
                }
            }
            scheduleCloudTelemetrySync()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _listenerConnected.value = false
        ServerState.updateRemote { it.copy(childNotificationListenerConnected = false) }
        scheduleCloudTelemetrySync()
        runCatching {
            requestRebind(ComponentName(this, NotificationSyncService::class.java))
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            emitStatusBarNotification(sbn, triggerCloudSync = true)
        }
    }

    private fun emitStatusBarNotification(sbn: StatusBarNotification, triggerCloudSync: Boolean) {
        val notification = sbn.notification ?: return
        if (sbn.packageName == packageName) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val privacyCfg = NotificationPrivacyPrefs(applicationContext).load()
        val remotePrefs = applicationContext.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
        val isManaged = remotePrefs.getString("device_role", null) == RemoteRole.MANAGED.wireValue
        if (isManaged && (!privacyCfg.syncEnabled || ChildAuthorizationStore(applicationContext).load().remoteAccessPaused)) {
            return
        }

        val extras = notification.extras ?: return
        val isCallCategory = notification.category == Notification.CATEGORY_CALL
        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val hasProgressBar = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
        if (isOngoing && !isCallCategory && (hasProgressBar || sbn.packageName == "com.android.systemui")) {
            return
        }

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()
        val inboxLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.takeLast(4)
            ?.joinToString(" • ")
            .orEmpty()

        val text = listOf(bigText, inboxLines, shortText, subText)
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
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

        if (isManaged) {
            val filtered = NotificationPrivacyFilter.filterForRemote(item, privacyCfg)
            if (filtered != null) {
                PersistentTelemetryStore.recordNotification(applicationContext, filtered)
                if (triggerCloudSync) {
                    scheduleCloudTelemetrySync()
                }
            }
        }
    }

    private fun scheduleCloudTelemetrySync() {
        cloudSyncJob?.cancel()
        cloudSyncJob = serviceScope.launch {
            delay(350L)
            val remotePrefs = applicationContext.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
            if (remotePrefs.getString("device_role", null) != RemoteRole.MANAGED.wireValue) return@launch

            val authRepo = FirebaseAuthRepository(applicationContext)
            if (!authRepo.isSignedIn()) return@launch

            val privacyCfg = NotificationPrivacyPrefs(applicationContext).load()
            val paused = ChildAuthorizationStore(applicationContext).load().remoteAccessPaused
            val enabled = !paused && privacyCfg.syncEnabled && isEnabled(applicationContext)
            val notifs = if (enabled) {
                PersistentTelemetryStore.loadNotifications(applicationContext)
            } else {
                emptyList()
            }

            DeviceRegistryRepository(applicationContext, authRepo).syncChildTelemetryToCloud(
                notifications = notifs,
                notificationSyncSupported = isSupported(),
                notificationSyncEnabled = enabled,
                notificationListenerConnected = _listenerConnected.value,
                audioStandbyActive = RemoteCameraService.isAudioStandbyActive
            )
        }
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
