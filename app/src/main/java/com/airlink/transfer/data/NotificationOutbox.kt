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
            maxItems: Int = 40
        ): List<SyncedNotification> {
            val incomingFp = fingerprint(incoming)
            if (existing.any { fingerprint(it) == incomingFp }) {
                return existing
            }
            return (listOf(incoming) + existing).take(maxItems)
        }
    }
}
