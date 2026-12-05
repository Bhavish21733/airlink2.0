package com.airlink.transfer.data

import android.content.Context
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.model.CallLogCodec
import com.airlink.transfer.remote.model.ChildCallState
import com.airlink.transfer.remote.model.SyncedCallRecord
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists Child notifications, call history, and live call state locally in SharedPreferences
 * so explicitly opted-in telemetry survives process restarts and can be cleared cleanly on opt-out.
 */
object PersistentTelemetryStore {

    private const val PREFS_NAME = "airlink_child_telemetry"
    private const val KEY_NOTIFICATIONS = "recent_notifications_json"
    private const val KEY_CALLS = "recent_calls_json"
    private const val KEY_CALL_STATE = "active_call_state_json"
    private const val MAX_NOTIFICATIONS = 50
    private const val MAX_CALLS = 40

    @Synchronized
    fun recordNotification(context: Context, item: SyncedNotification): List<SyncedNotification> {
        val existing = loadNotifications(context)
        val merged = NotificationOutbox.mergeIncoming(existing, item, maxItems = MAX_NOTIFICATIONS)
        saveNotifications(context, merged)
        return merged
    }

    @Synchronized
    fun loadNotifications(context: Context): List<SyncedNotification> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_NOTIFICATIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<SyncedNotification>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    SyncedNotification(
                        app = obj.optString("app"),
                        title = obj.optString("title"),
                        text = obj.optString("text"),
                        timestamp = obj.optLong("timestamp", 0L),
                        packageName = obj.optString("packageName"),
                        key = obj.optString("key")
                    )
                )
            }
            NotificationOutbox.mergeBatch(emptyList(), list, maxItems = MAX_NOTIFICATIONS)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveNotifications(context: Context, list: List<SyncedNotification>) {
        val arr = JSONArray()
        for (n in list.take(MAX_NOTIFICATIONS)) {
            arr.put(JSONObject().apply {
                put("app", n.app)
                put("title", n.title)
                put("text", n.text)
                put("timestamp", n.timestamp)
                put("packageName", n.packageName)
                put("key", n.key)
            })
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_NOTIFICATIONS, arr.toString())
            .apply()
    }

    @Synchronized
    fun clearNotifications(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_NOTIFICATIONS)
            .apply()
    }

    @Synchronized
    fun saveCallState(context: Context, state: ChildCallState) {
        val json = JSONObject().apply {
            put("state", state.state)
            put("number", state.number)
            put("name", state.name)
            put("updatedAtMs", state.updatedAtMs)
        }.toString()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CALL_STATE, json)
            .apply()
    }

    @Synchronized
    fun loadCallState(context: Context): ChildCallState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CALL_STATE, null) ?: return ChildCallState()
        return runCatching {
            val obj = JSONObject(raw)
            ChildCallState(
                state = obj.optString("state", "IDLE").ifBlank { "IDLE" },
                number = obj.optString("number", ""),
                name = obj.optString("name", ""),
                updatedAtMs = obj.optLong("updatedAtMs", 0L)
            )
        }.getOrDefault(ChildCallState())
    }

    @Synchronized
    fun saveCalls(context: Context, calls: List<SyncedCallRecord>) {
        val arr = JSONArray()
        for (c in calls.take(MAX_CALLS)) {
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("number", c.number)
                put("type", c.type)
                put("durationSeconds", c.durationSeconds)
                put("timestamp", c.timestamp)
            })
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CALLS, arr.toString())
            .apply()
    }

    @Synchronized
    fun loadCalls(context: Context): List<SyncedCallRecord> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CALLS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<SyncedCallRecord>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    SyncedCallRecord(
                        id = obj.optString("id"),
                        name = obj.optString("name"),
                        number = obj.optString("number"),
                        type = obj.optString("type", "UNKNOWN"),
                        durationSeconds = obj.optLong("durationSeconds", 0L),
                        timestamp = obj.optLong("timestamp", 0L)
                    )
                )
            }
            CallLogCodec.mergeCalls(emptyList(), list, maxItems = MAX_CALLS)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun clearCalls(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_CALLS)
            .remove(KEY_CALL_STATE)
            .apply()
    }

    fun buildCallsSnapshotJson(
        calls: List<SyncedCallRecord>,
        callState: ChildCallState,
        callLogSupported: Boolean,
        callLogGranted: Boolean
    ): JSONObject {
        val arr = JSONArray()
        for (c in calls.take(MAX_CALLS)) {
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("number", c.number)
                put("type", c.type)
                put("durationSeconds", c.durationSeconds)
                put("timestamp", c.timestamp)
            })
        }
        return JSONObject().apply {
            put("op", "calls_snapshot")
            put("callLogSupported", callLogSupported)
            put("callLogGranted", callLogGranted)
            put("callState", JSONObject().apply {
                put("state", callState.state)
                put("number", callState.number)
                put("name", callState.name)
                put("updatedAtMs", callState.updatedAtMs)
            })
            put("calls", arr)
        }
    }

    fun parseCallsSnapshot(json: JSONObject): CallsSnapshotParsed {
        val supported = if (json.has("callLogSupported")) json.optBoolean("callLogSupported", false) else null
        val granted = json.optBoolean("callLogGranted", false)
        val stateObj = json.optJSONObject("callState")
        val callState = if (stateObj != null) {
            ChildCallState(
                state = stateObj.optString("state", "IDLE").ifBlank { "IDLE" },
                number = stateObj.optString("number", ""),
                name = stateObj.optString("name", ""),
                updatedAtMs = stateObj.optLong("updatedAtMs", 0L)
            )
        } else {
            ChildCallState()
        }
        val arr = json.optJSONArray("calls") ?: JSONArray()
        val list = mutableListOf<SyncedCallRecord>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                SyncedCallRecord(
                    id = obj.optString("id"),
                    name = obj.optString("name"),
                    number = obj.optString("number"),
                    type = obj.optString("type", "UNKNOWN"),
                    durationSeconds = obj.optLong("durationSeconds", 0L),
                    timestamp = obj.optLong("timestamp", 0L)
                )
            )
        }
        return CallsSnapshotParsed(
            calls = CallLogCodec.mergeCalls(emptyList(), list, maxItems = MAX_CALLS),
            callState = callState,
            callLogSupported = supported,
            callLogGranted = granted
        )
    }

    data class CallsSnapshotParsed(
        val calls: List<SyncedCallRecord>,
        val callState: ChildCallState,
        val callLogSupported: Boolean?,
        val callLogGranted: Boolean
    )
}
