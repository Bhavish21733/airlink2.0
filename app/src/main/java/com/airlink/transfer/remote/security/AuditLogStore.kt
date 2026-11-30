package com.airlink.transfer.remote.security

import android.content.Context
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.model.AuditLogEntry
import org.json.JSONArray
import org.json.JSONObject

class AuditLogStore(context: Context) {
    private val prefs = context.getSharedPreferences("airlink_audit_log", Context.MODE_PRIVATE)

    fun loadAll(): List<AuditLogEntry> {
        val raw = prefs.getString("entries", "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val list = mutableListOf<AuditLogEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                AuditLogEntry(
                    timestampMs = obj.optLong("ts"),
                    event = obj.optString("event"),
                    detail = obj.optString("detail")
                )
            )
        }
        return list
    }

    fun record(event: String, detail: String) {
        val next = (listOf(AuditLogEntry(System.currentTimeMillis(), event, detail)) + loadAll()).take(50)
        val arr = JSONArray()
        next.forEach { e ->
            arr.put(JSONObject().apply {
                put("ts", e.timestampMs)
                put("event", e.event)
                put("detail", e.detail)
            })
        }
        prefs.edit().putString("entries", arr.toString()).apply()
        ServerState.updateRemote { it.copy(auditLogs = next) }
    }

    fun clear() {
        prefs.edit().putString("entries", "[]").apply()
        ServerState.updateRemote { it.copy(auditLogs = emptyList()) }
    }
}
