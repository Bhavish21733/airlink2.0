package com.airlink.transfer.remote.model

/**
 * Pure JVM helpers for same-account / paired device reconciliation,
 * explicit multi-child selection, and honest online/last-seen formatting.
 */
object RemoteDeviceSelector {

    sealed interface ChildSelectionResult {
        data object NoChildLinked : ChildSelectionResult
        data class Selected(val device: RemoteDeviceRecord) : ChildSelectionResult
        data class RequireChooser(val children: List<RemoteDeviceRecord>) : ChildSelectionResult
    }

    /**
     * Reconciles a fresh Firestore/registry snapshot with in-memory online presence
     * without erasing active signaling `isOnline` state or surfacing revoked records.
     */
    fun mergeAuthorizedDevices(
        existing: List<RemoteDeviceRecord>,
        fresh: List<RemoteDeviceRecord>,
        filterRole: RemoteRole? = null
    ): List<RemoteDeviceRecord> {
        val byIdExisting = existing.associateBy { it.deviceId }
        val onlineIds = existing.filter { it.isOnline }.map { it.deviceId }.toSet()

        return fresh
            .asSequence()
            .filter { !it.revoked }
            .filter { filterRole == null || it.role == filterRole.wireValue }
            .map { rec ->
                val prev = byIdExisting[rec.deviceId]
                val isOnlineNow = rec.isOnline || onlineIds.contains(rec.deviceId)
                val bestLastSeen = maxOf(rec.lastSeenAtMs, prev?.lastSeenAtMs ?: 0L)
                rec.copy(isOnline = isOnlineNow, lastSeenAtMs = bestLastSeen)
            }
            .sortedWith(
                compareByDescending<RemoteDeviceRecord> { it.isOnline }
                    .thenByDescending { it.lastSeenAtMs }
                    .thenBy { it.deviceName.lowercase() }
            )
            .toList()
    }

    /**
     * Updates device online indicators strictly from an active signaling `online-peers` snapshot.
     * Saved offline devices remain listed with `isOnline = false` and retain their last-seen timestamp.
     */
    fun applyOnlinePeers(
        existing: List<RemoteDeviceRecord>,
        peers: List<OnlinePeerInfo>,
        ownerUid: String,
        filterRole: RemoteRole?,
        nowMs: Long = System.currentTimeMillis()
    ): List<RemoteDeviceRecord> {
        val onlineIds = peers.map { it.deviceId }.toSet()
        val merged = existing
            .asSequence()
            .filter { !it.revoked }
            .filter { filterRole == null || it.role == filterRole.wireValue }
            .map { d ->
                val nowOnline = onlineIds.contains(d.deviceId)
                d.copy(
                    isOnline = nowOnline,
                    lastSeenAtMs = if (nowOnline || d.isOnline) nowMs else d.lastSeenAtMs
                )
            }
            .toMutableList()

        for (p in peers) {
            if (filterRole != null && p.role != filterRole.wireValue) continue
            if (merged.none { it.deviceId == p.deviceId }) {
                merged.add(
                    RemoteDeviceRecord(
                        deviceId = p.deviceId,
                        deviceName = p.deviceName,
                        role = p.role,
                        platform = p.clientType,
                        ownerUid = ownerUid,
                        isOnline = true,
                        lastSeenAtMs = nowMs
                    )
                )
            }
        }

        return merged.sortedWith(
            compareByDescending<RemoteDeviceRecord> { it.isOnline }
                .thenByDescending { it.lastSeenAtMs }
                .thenBy { it.deviceName.lowercase() }
        )
    }

    /**
     * Never silently guesses among multiple child phones unless one is already connected
     * or explicitly chosen by the Parent user.
     */
    fun selectChildForAction(
        devices: List<RemoteDeviceRecord>,
        selectedDeviceId: String,
        connectedPeerId: String
    ): ChildSelectionResult {
        val children = devices.filter { !it.revoked && it.role == RemoteRole.MANAGED.wireValue }
        if (children.isEmpty()) return ChildSelectionResult.NoChildLinked

        val activeOrChosen = children.firstOrNull { it.deviceId == connectedPeerId && connectedPeerId.isNotBlank() }
            ?: children.firstOrNull { it.deviceId == selectedDeviceId && selectedDeviceId.isNotBlank() }
        if (activeOrChosen != null) return ChildSelectionResult.Selected(activeOrChosen)

        if (children.size == 1) return ChildSelectionResult.Selected(children.first())
        return ChildSelectionResult.RequireChooser(children)
    }

    fun formatLastSeenLabel(lastSeenAtMs: Long, isOnline: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        if (isOnline) return "Online now"
        if (lastSeenAtMs <= 0L) return "Saved on cloud"
        val elapsedSec = ((nowMs - lastSeenAtMs).coerceAtLeast(0L)) / 1000L
        return when {
            elapsedSec < 60L -> "Last seen just now"
            elapsedSec < 3600L -> "Last seen ${elapsedSec / 60L}m ago"
            elapsedSec < 86_400L -> "Last seen ${elapsedSec / 3600L}h ago"
            else -> "Last seen ${elapsedSec / 86_400L}d ago"
        }
    }
}
