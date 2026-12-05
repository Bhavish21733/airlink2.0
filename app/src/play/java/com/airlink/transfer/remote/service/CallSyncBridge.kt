package com.airlink.transfer.remote.service

import android.content.Context
import android.database.ContentObserver
import com.airlink.transfer.remote.model.CallLogCodec
import com.airlink.transfer.remote.model.SyncedCallRecord

/**
 * Google Play distribution stub.
 * Intentionally excludes READ_CALL_LOG, READ_PHONE_STATE, CallLog queries, and phone-state receivers
 * to comply with Google Play Call Log permission policy.
 */
object CallSyncBridge {

    fun isSupported(): Boolean = false

    fun requiredPermissions(): List<String> = emptyList()

    @Suppress("UNUSED_PARAMETER")
    fun hasPermission(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun isOptedIn(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun setOptedIn(context: Context, enabled: Boolean) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun readAndCacheRecentCalls(
        context: Context,
        limit: Int = CallLogCodec.MAX_SYNCED_CALLS
    ): List<SyncedCallRecord> = emptyList()

    @Suppress("UNUSED_PARAMETER")
    fun registerCallLogObserver(context: Context, onChanged: () -> Unit): ContentObserver? = null
}
