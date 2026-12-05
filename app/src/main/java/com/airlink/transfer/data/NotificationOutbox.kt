package com.airlink.transfer.data

import com.airlink.transfer.model.SyncedNotification

/**
 * Bounded, duplicate-resistant outbox and inbox merger for notification synchronization.
 * Buffers filtered notifications while WebRTC DataChannel is reconnecting/offline so alerts
 * are delivered when the link recovers rather than being silently dropped.
 */
class NotificationOutbox(
    private val maxQueued: Int = DEFAULT_MAX_QUEUED,
    private val dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS
) {
    private val queue = ArrayDeque<SyncedNotification>()
    private val recentFingerprints = LinkedHashMap<String, Long>()

    @Synchronized
    fun recordOrQueue(
        item: SyncedNotification,
        channelReady: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): EnqueueResult {
        pruneOldFingerprints(nowMs)
        val fp = fingerprint(item)
        val lastAt = recentFingerprints[fp]
        if (lastAt != null && (nowMs - lastAt) < dedupWindowMs) {
            return EnqueueResult.DroppedDuplicate
        }
        recentFingerprints[fp] = nowMs
        if (recentFingerprints.size > MAX_FINGERPRINTS) {
            val firstKey = recentFingerprints.entries.firstOrNull()?.key
            if (firstKey != null) recentFingerprints.remove(firstKey)
        }

        if (channelReady) {
            return EnqueueResult.SendNow(item)
        }

        while (queue.size >= maxQueued) {
            queue.removeFirst()
        }
        queue.addLast(item)
        return EnqueueResult.Queued(queue.size)
    }

    @Synchronized
    fun drainAll(): List<SyncedNotification> {
        if (queue.isEmpty()) return emptyList()
        val items = queue.toList()
        queue.clear()
        return items
    }

    @Synchronized
    fun requeueFront(items: List<SyncedNotification>) {
        if (items.isEmpty()) return
        for (item in items.asReversed()) {
            if (queue.size >= maxQueued) queue.removeLast()
            queue.addFirst(item)
        }
    }

    @Synchronized
    fun pendingCount(): Int = queue.size

    @Synchronized
    fun clear() {
        queue.clear()
        recentFingerprints.clear()
    }

    private fun pruneOldFingerprints(nowMs: Long) {
        val it = recentFingerprints.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (nowMs - entry.value >= dedupWindowMs * 2) {
                it.remove()
            }
        }
    }

    sealed interface EnqueueResult {
        data object DroppedDuplicate : EnqueueResult
        data class SendNow(val item: SyncedNotification) : EnqueueResult
        data class Queued(val queueSize: Int) : EnqueueResult
    }

    companion object {
        const val DEFAULT_MAX_QUEUED = 50
        const val DEFAULT_DEDUP_WINDOW_MS = 30_000L
        private const val MAX_FINGERPRINTS = 200

        fun fingerprint(item: SyncedNotification): String {
            val idPart = item.key.trim().takeIf { it.isNotBlank() }
                ?: "${item.packageName.ifBlank { item.app }}|${item.title.trim()}|${item.text.trim()}"
            return "$idPart|${item.timestamp / 1000L}"
        }

        fun mergeIncoming(
            existing: List<SyncedNotification>,
            incoming: SyncedNotification,
            maxItems: Int = 50
        ): List<SyncedNotification> {
            val incomingFp = fingerprint(incoming)
            if (existing.any { fingerprint(it) == incomingFp }) {
                return existing
            }
            return (listOf(incoming) + existing)
                .sortedByDescending { it.timestamp }
                .take(maxItems)
        }

        fun mergeBatch(
            existing: List<SyncedNotification>,
            incoming: List<SyncedNotification>,
            maxItems: Int = 50
        ): List<SyncedNotification> {
            if (incoming.isEmpty()) return existing
            val byFp = LinkedHashMap<String, SyncedNotification>()
            for (item in (incoming + existing).sortedByDescending { it.timestamp }) {
                val fp = fingerprint(item)
                if (!byFp.containsKey(fp)) {
                    byFp[fp] = item
                    if (byFp.size >= maxItems) break
                }
            }
            return byFp.values.toList()
        }

        fun toWireMaps(items: List<SyncedNotification>, maxItems: Int = 40): List<Map<String, Any>> {
            return items.take(maxItems).map { n ->
                mapOf(
                    "app" to n.app,
                    "title" to n.title,
                    "text" to n.text,
                    "timestamp" to n.timestamp,
                    "packageName" to n.packageName,
                    "key" to n.key
                )
            }
        }

        fun fromWireMaps(raw: List<*>?): List<SyncedNotification> {
            if (raw.isNullOrEmpty()) return emptyList()
            val list = mutableListOf<SyncedNotification>()
            for (entry in raw) {
                val map = entry as? Map<*, *> ?: continue
                val ts = (map["timestamp"] as? Number)?.toLong() ?: 0L
                list.add(
                    SyncedNotification(
                        app = map["app"]?.toString().orEmpty(),
                        title = map["title"]?.toString().orEmpty(),
                        text = map["text"]?.toString().orEmpty(),
                        timestamp = ts,
                        packageName = map["packageName"]?.toString().orEmpty(),
                        key = map["key"]?.toString().orEmpty()
                    )
                )
            }
            return mergeBatch(emptyList(), list)
        }
    }
}
