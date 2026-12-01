package com.airlink.transfer.service

import android.content.Context
import com.airlink.transfer.model.SyncedNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sideload distribution variant stub.
 * Intentionally omits NotificationListenerService from bytecode and manifest so internet-sideloaded
 * builds contain zero notification-listener capabilities or references.
 */
object NotificationSyncService {
    private val _liveEvents = MutableSharedFlow<SyncedNotification>(extraBufferCapacity = 64)
    val liveEvents: SharedFlow<SyncedNotification> = _liveEvents.asSharedFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun isSupported(): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun isEnabled(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun requestRebindIfPermitted(context: Context): Boolean = false
}
