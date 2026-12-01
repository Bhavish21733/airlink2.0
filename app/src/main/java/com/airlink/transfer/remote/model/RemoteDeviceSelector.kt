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
                val bestHeartbeat = maxOf(rec.lastHeartbeatAtMs, prev?.lastHeartbeatAtMs ?: 0L)
                val bestEpoch = maxOf(rec.presenceEpoch, prev?.presenceEpoch ?: 0L)
                val resolvedState = when {
                    prev?.reachabilityState == DeviceReachabilityState.CONNECTED -> DeviceReachabilityState.CONNECTED
                    prev?.reachabilityState == DeviceReachabilityState.RECONNECTING -> DeviceReachabilityState.RECONNECTING
                    prev?.reachabilityState == DeviceReachabilityState.CONNECTING -> DeviceReachabilityState.CONNECTING
                    isOnlineNow -> DeviceReachabilityState.ONLINE
                    bestLastSeen > 0L -> DeviceReachabilityState.LAST_SEEN
                    else -> DeviceReachabilityState.OFFLINE
                }
                rec.copy(
                    isOnline = isOnlineNow,
                    lastSeenAtMs = bestLastSeen,
                    reachabilityState = resolvedState,
                    lastHeartbeatAtMs = bestHeartbeat,
                    presenceEpoch = bestEpoch
                )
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
        val byPeerId = peers.associateBy { it.deviceId }
        val merged = existing
            .asSequence()
            .filter { !it.revoked }
            .filter { filterRole == null || it.role == filterRole.wireValue }
            .map { d ->
                val onlineInfo = byPeerId[d.deviceId]
                val nowOnline = onlineInfo != null
                val bestLastSeen = if (nowOnline || d.isOnline) nowMs else d.lastSeenAtMs
                val preservedActive = d.reachabilityState == DeviceReachabilityState.CONNECTED ||
                    d.reachabilityState == DeviceReachabilityState.CONNECTING ||
                    d.reachabilityState == DeviceReachabilityState.RECONNECTING
                val newState = when {
                    preservedActive -> d.reachabilityState
                    nowOnline -> DeviceReachabilityState.ONLINE
                    bestLastSeen > 0L -> DeviceReachabilityState.LAST_SEEN
                    else -> DeviceReachabilityState.OFFLINE
                }
                d.copy(
                    isOnline = nowOnline,
                    lastSeenAtMs = bestLastSeen,
                    reachabilityState = newState,
                    lastHeartbeatAtMs = onlineInfo?.lastHeartbeatAtMs?.takeIf { it > 0L }
                        ?: if (nowOnline) nowMs else d.lastHeartbeatAtMs,
                    presenceEpoch = maxOf(onlineInfo?.presenceEpoch ?: 0L, d.presenceEpoch)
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
                        lastSeenAtMs = nowMs,
                        reachabilityState = DeviceReachabilityState.ONLINE,
                        lastHeartbeatAtMs = p.lastHeartbeatAtMs.takeIf { it > 0L } ?: nowMs,
                        presenceEpoch = p.presenceEpoch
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

    fun formatReachabilityBadge(
        state: DeviceReachabilityState,
        lastSeenAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String = when (state) {
        DeviceReachabilityState.ONLINE -> "Online"
        DeviceReachabilityState.CONNECTING -> "Connecting..."
        DeviceReachabilityState.CONNECTED -> "Connected"
        DeviceReachabilityState.RECONNECTING -> "Reconnecting..."
        DeviceReachabilityState.OFFLINE -> if (lastSeenAtMs > 0L) formatLastSeenLabel(lastSeenAtMs, false, nowMs) else "Offline"
        DeviceReachabilityState.LAST_SEEN -> formatLastSeenLabel(lastSeenAtMs, false, nowMs)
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
