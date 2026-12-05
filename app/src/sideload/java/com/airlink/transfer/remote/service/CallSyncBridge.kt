package com.airlink.transfer.remote.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.airlink.transfer.data.PersistentTelemetryStore
import com.airlink.transfer.remote.model.CallLogCodec
import com.airlink.transfer.remote.model.SyncedCallRecord

/**
 * Sideload distribution implementation for explicit owner-opted-in Call Log & Phone State sync.
 * Excluded from the Google Play flavor (`app/src/play/`) to comply with Google Play Call Log policy.
 */
object CallSyncBridge {

    private const val PREFS_NAME = "airlink_call_sync_prefs"
    private const val KEY_CALL_SYNC_ENABLED = "call_log_sync_enabled"

    fun isSupported(): Boolean = true

    fun requiredPermissions(): List<String> = listOf(
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.READ_PHONE_STATE
    )

    fun hasPermission(context: Context): Boolean {
        val appContext = context.applicationContext
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isOptedIn(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CALL_SYNC_ENABLED, false)
    }

    fun setOptedIn(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CALL_SYNC_ENABLED, enabled)
            .apply()
        if (!enabled) {
            PersistentTelemetryStore.clearCalls(context)
        }
    }

    fun readAndCacheRecentCalls(
        context: Context,
        limit: Int = CallLogCodec.MAX_SYNCED_CALLS
    ): List<SyncedCallRecord> {
        val appContext = context.applicationContext
        if (!isOptedIn(appContext) || !hasPermission(appContext)) {
            return emptyList()
        }
        val fetched = mutableListOf<SyncedCallRecord>()
        runCatching {
            val projection = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DURATION,
                CallLog.Calls.DATE
            )
            appContext.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                while (cursor.moveToNext() && fetched.size < limit) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    val typeInt = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
                    val duration = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    fetched.add(
                        SyncedCallRecord(
                            id = id.ifBlank { "${number}_${dateMs}" },
                            name = name,
                            number = number.ifBlank { "Private / Unknown" },
                            type = CallLogCodec.mapAndroidCallType(typeInt),
                            durationSeconds = duration.coerceAtLeast(0L),
                            timestamp = dateMs
                        )
                    )
                }
            }
        }
        val merged = CallLogCodec.mergeCalls(
            PersistentTelemetryStore.loadCalls(appContext),
            fetched,
            maxItems = limit
        )
        PersistentTelemetryStore.saveCalls(appContext, merged)
        return merged
    }

    fun registerCallLogObserver(context: Context, onChanged: () -> Unit): ContentObserver? {
        val appContext = context.applicationContext
        if (!hasPermission(appContext)) return null
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                if (isOptedIn(appContext)) {
                    onChanged()
                }
            }
        }
        return runCatching {
            appContext.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
            observer
        }.getOrNull()
    }
}
