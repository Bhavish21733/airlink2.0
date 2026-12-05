package com.airlink.transfer.remote.model

/**
 * Pure JVM codec and deduplicating merger for Call Log records and live call state.
 */
object CallLogCodec {

    const val MAX_SYNCED_CALLS = 40

    fun mapAndroidCallType(androidType: Int): String {
        return when (androidType) {
            1 -> "INCOMING"
            2 -> "OUTGOING"
            3 -> "MISSED"
            4 -> "VOICEMAIL"
            5 -> "REJECTED"
            6 -> "BLOCKED"
            else -> "UNKNOWN"
        }
    }

    fun fingerprint(record: SyncedCallRecord): String {
        val cleanId = record.id.trim()
        return if (cleanId.isNotBlank()) {
            cleanId
        } else {
            "${record.number.trim()}|${record.type}|${record.timestamp}"
        }
    }

    fun mergeCalls(
        existing: List<SyncedCallRecord>,
        incoming: List<SyncedCallRecord>,
        maxItems: Int = MAX_SYNCED_CALLS
    ): List<SyncedCallRecord> {
        if (incoming.isEmpty()) return existing.take(maxItems)
        val byKey = LinkedHashMap<String, SyncedCallRecord>()
        for (item in (incoming + existing).sortedByDescending { it.timestamp }) {
            val fp = fingerprint(item)
            if (!byKey.containsKey(fp)) {
                byKey[fp] = item
                if (byKey.size >= maxItems) break
            }
        }
        return byKey.values.toList()
    }

    fun toWireMaps(items: List<SyncedCallRecord>, maxItems: Int = MAX_SYNCED_CALLS): List<Map<String, Any>> {
        return items.take(maxItems).map { c ->
            mapOf(
                "id" to c.id,
                "name" to c.name,
                "number" to c.number,
                "type" to c.type,
                "durationSeconds" to c.durationSeconds,
                "timestamp" to c.timestamp
            )
        }
    }

    fun fromWireMaps(raw: List<*>?): List<SyncedCallRecord> {
        if (raw.isNullOrEmpty()) return emptyList()
        val list = mutableListOf<SyncedCallRecord>()
        for (entry in raw) {
            val map = entry as? Map<*, *> ?: continue
            list.add(
                SyncedCallRecord(
                    id = map["id"]?.toString().orEmpty(),
                    name = map["name"]?.toString().orEmpty(),
                    number = map["number"]?.toString().orEmpty(),
                    type = map["type"]?.toString().orEmpty().ifBlank { "UNKNOWN" },
                    durationSeconds = (map["durationSeconds"] as? Number)?.toLong() ?: 0L,
                    timestamp = (map["timestamp"] as? Number)?.toLong() ?: 0L
                )
            )
        }
        return mergeCalls(emptyList(), list)
    }

    fun callStateToWireMap(state: ChildCallState): Map<String, Any> {
        return mapOf(
            "state" to state.state,
            "number" to state.number,
            "name" to state.name,
            "updatedAtMs" to state.updatedAtMs
        )
    }

    fun callStateFromWireMap(raw: Any?): ChildCallState {
        val map = raw as? Map<*, *> ?: return ChildCallState()
        return ChildCallState(
            state = map["state"]?.toString().orEmpty().ifBlank { "IDLE" },
            number = map["number"]?.toString().orEmpty(),
            name = map["name"]?.toString().orEmpty(),
            updatedAtMs = (map["updatedAtMs"] as? Number)?.toLong() ?: 0L
        )
    }
}
