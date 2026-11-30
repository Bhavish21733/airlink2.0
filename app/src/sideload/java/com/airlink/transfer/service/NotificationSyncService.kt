package com.airlink.transfer.service

import android.content.Context
import com.airlink.transfer.model.SyncedNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Sideload distribution variant stub.
 * Intentionally omits NotificationListenerService from bytecode and manifest so internet-sideloaded
 * builds contain zero notification-listener capabilities or references.
 */
object NotificationSyncService {
    private val _liveEvents = MutableSharedFlow<SyncedNotification>(extraBufferCapacity = 64)
    val liveEvents: SharedFlow<SyncedNotification> = _liveEvents.asSharedFlow()

    fun isSupported(): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun isEnabled(context: Context): Boolean = false
}
