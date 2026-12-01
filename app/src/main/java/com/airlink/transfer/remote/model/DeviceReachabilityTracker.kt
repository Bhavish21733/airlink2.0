package com.airlink.transfer.remote.model

/**
 * Pure-JVM state coordinator separating:
 * 1) Signaling peer presence (online / heartbeat / last-seen),
 * 2) Active remote connection attempt lifecycle (waking / negotiating / connected / reconnecting),
 * 3) Stage-aware watchdogs so Render cold starts (30-50s) and FCM wakes do not hit a premature 25s abort,
 * 4) Stale/transient offline suppression ("target_not_connected" during wake, older presenceEpoch/sessionId).
 */
class DeviceReachabilityTracker(
    private val wakeTimeoutMs: Long = DEFAULT_WAKE_TIMEOUT_MS,
    private val negotiationTimeoutMs: Long = DEFAULT_NEGOTIATION_TIMEOUT_MS,
    private val reconnectGraceMs: Long = DEFAULT_RECONNECT_GRACE_MS
) {
    enum class AttemptStage {
        IDLE,
        WAKING,
        NEGOTIATING,
        CONNECTED,
        RECONNECTING
    }

    data class ActiveAttempt(
        val attemptId: Long,
        val peerId: String,
        val sessionId: String = "",
        val stage: AttemptStage,
        val startedAtMs: Long,
        val lastProgressAtMs: Long
    )

    sealed interface BeginAttemptResult {
        data object AlreadyConnected : BeginAttemptResult
        data class AlreadyInProgress(val attempt: ActiveAttempt) : BeginAttemptResult
        data class Started(val attempt: ActiveAttempt, val shouldSendWake: Boolean) : BeginAttemptResult
    }

    data class PeerOnlineDecision(
        val shouldRetrySessionRequest: Boolean,
        val attempt: ActiveAttempt?
    )

    sealed interface PeerOfflineDecision {
        data class IgnoreStale(val detail: String) : PeerOfflineDecision
        data class KeepWaitingForWake(val detail: String) : PeerOfflineDecision
        data class EnterReconnecting(val detail: String) : PeerOfflineDecision
        data class MarkOffline(
            val clearAttempt: Boolean,
            val detail: String
        ) : PeerOfflineDecision
    }

    sealed interface WatchdogOutcome {
        data object None : WatchdogOutcome
        data class RetryWakeRequest(val stage: AttemptStage, val elapsedMs: Long) : WatchdogOutcome
        data class TimedOut(val stage: AttemptStage, val message: String) : WatchdogOutcome
    }

    private var nextAttemptId = 1L
    private var activeAttempt: ActiveAttempt? = null
    private var lastRetrySignalAtMs: Long = 0L

    private val peerOnlineMap = mutableMapOf<String, Boolean>()
    private val latestEpochByPeer = mutableMapOf<String, Long>()
    private val lastHeartbeatByPeer = mutableMapOf<String, Long>()

    @Synchronized
    fun beginAttempt(peerId: String, nowMs: Long): BeginAttemptResult {
        val current = activeAttempt
        if (current != null && current.peerId == peerId) {
            if (current.stage == AttemptStage.CONNECTED) {
                return BeginAttemptResult.AlreadyConnected
            }
            if (current.stage == AttemptStage.WAKING ||
                current.stage == AttemptStage.NEGOTIATING ||
                current.stage == AttemptStage.RECONNECTING
            ) {
                return BeginAttemptResult.AlreadyInProgress(current)
            }
        }
        val peerOnline = peerOnlineMap[peerId] == true
        val stage = if (peerOnline) AttemptStage.NEGOTIATING else AttemptStage.WAKING
        val created = ActiveAttempt(
            attemptId = nextAttemptId++,
            peerId = peerId,
            sessionId = "",
            stage = stage,
            startedAtMs = nowMs,
            lastProgressAtMs = nowMs
        )
        activeAttempt = created
        lastRetrySignalAtMs = nowMs
        return BeginAttemptResult.Started(created, shouldSendWake = !peerOnline)
    }

    @Synchronized
    fun onIncomingSessionAccepted(peerId: String, sessionId: String, nowMs: Long): ActiveAttempt {
        val updated = ActiveAttempt(
            attemptId = activeAttempt?.takeIf { it.peerId == peerId }?.attemptId ?: nextAttemptId++,
            peerId = peerId,
            sessionId = sessionId,
            stage = AttemptStage.NEGOTIATING,
            startedAtMs = activeAttempt?.takeIf { it.peerId == peerId }?.startedAtMs ?: nowMs,
            lastProgressAtMs = nowMs
        )
        activeAttempt = updated
        peerOnlineMap[peerId] = true
        return updated
    }

    @Synchronized
    fun onSessionCreated(peerId: String, sessionId: String, nowMs: Long) {
        val cur = activeAttempt ?: return
        if (cur.peerId != peerId) return
        activeAttempt = cur.copy(
            sessionId = sessionId,
            lastProgressAtMs = nowMs
        )
    }

    @Synchronized
    fun onSignalingProgress(peerId: String, stage: AttemptStage? = null, sessionId: String? = null, nowMs: Long) {
        val cur = activeAttempt ?: return
        if (cur.peerId != peerId) return
        activeAttempt = cur.copy(
            stage = stage ?: cur.stage,
            sessionId = sessionId?.takeIf { it.isNotBlank() } ?: cur.sessionId,
            lastProgressAtMs = nowMs
        )
    }

    @Synchronized
    fun onOnlinePeersSnapshot(peers: List<OnlinePeerInfo>, nowMs: Long) {
        val onlineIds = peers.map { it.deviceId }.toSet()
        for (known in peerOnlineMap.keys.toList()) {
            if (known !in onlineIds) {
                peerOnlineMap[known] = false
            }
        }
        for (p in peers) {
            peerOnlineMap[p.deviceId] = true
            if (p.presenceEpoch > (latestEpochByPeer[p.deviceId] ?: 0L)) {
                latestEpochByPeer[p.deviceId] = p.presenceEpoch
            }
            if (p.lastHeartbeatAtMs > 0L) {
                lastHeartbeatByPeer[p.deviceId] = p.lastHeartbeatAtMs
            } else {
                lastHeartbeatByPeer[p.deviceId] = maxOf(lastHeartbeatByPeer[p.deviceId] ?: 0L, nowMs)
            }
        }
    }

    @Synchronized
    fun onPeerOnline(peer: OnlinePeerInfo, nowMs: Long): PeerOnlineDecision {
        val prevEpoch = latestEpochByPeer[peer.deviceId] ?: 0L
        if (peer.presenceEpoch > 0L && peer.presenceEpoch < prevEpoch) {
            return PeerOnlineDecision(shouldRetrySessionRequest = false, attempt = activeAttempt)
        }
        if (peer.presenceEpoch > prevEpoch) {
            latestEpochByPeer[peer.deviceId] = peer.presenceEpoch
        }
        peerOnlineMap[peer.deviceId] = true
        lastHeartbeatByPeer[peer.deviceId] = peer.lastHeartbeatAtMs.takeIf { it > 0L } ?: nowMs

        val cur = activeAttempt
        val shouldRetry = cur != null &&
            cur.peerId == peer.deviceId &&
            (cur.stage == AttemptStage.WAKING || cur.stage == AttemptStage.RECONNECTING)
        if (shouldRetry && cur != null) {
            activeAttempt = cur.copy(stage = AttemptStage.NEGOTIATING, lastProgressAtMs = nowMs)
        }
        return PeerOnlineDecision(shouldRetrySessionRequest = shouldRetry, attempt = activeAttempt)
    }

    @Synchronized
    fun onPeerOffline(
        peerDeviceId: String,
        reason: String?,
        incomingSessionId: String?,
        incomingEpoch: Long?,
        nowMs: Long
    ): PeerOfflineDecision {
        val knownEpoch = latestEpochByPeer[peerDeviceId] ?: 0L
        if (incomingEpoch != null && incomingEpoch > 0L && knownEpoch > incomingEpoch) {
            return PeerOfflineDecision.IgnoreStale("Ignored stale offline event (epoch $incomingEpoch < $knownEpoch)")
        }

        val cur = activeAttempt
        if (cur != null &&
            cur.peerId == peerDeviceId &&
            !incomingSessionId.isNullOrBlank() &&
            cur.sessionId.isNotBlank() &&
            incomingSessionId != cur.sessionId
        ) {
            return PeerOfflineDecision.IgnoreStale("Ignored stale offline event for previous session $incomingSessionId")
        }

        val isTargetNotConnected = reason == "target_not_connected"
        if (cur != null && cur.peerId == peerDeviceId) {
            if (isTargetNotConnected &&
                (cur.stage == AttemptStage.WAKING || cur.stage == AttemptStage.NEGOTIATING || cur.stage == AttemptStage.RECONNECTING)
            ) {
                val wakeElapsed = nowMs - cur.startedAtMs
                if (wakeElapsed < wakeTimeoutMs) {
                    activeAttempt = cur.copy(stage = AttemptStage.WAKING)
                    return PeerOfflineDecision.KeepWaitingForWake(
                        "Child is waking from standby — waiting for signaling connection..."
                    )
                }
            }

            if (cur.stage == AttemptStage.CONNECTED || cur.stage == AttemptStage.RECONNECTING) {
                peerOnlineMap[peerDeviceId] = false
                activeAttempt = cur.copy(stage = AttemptStage.RECONNECTING, lastProgressAtMs = nowMs)
                return PeerOfflineDecision.EnterReconnecting(
                    "Signaling link interrupted ($reason). Waiting up to ${reconnectGraceMs / 1000}s for reconnect..."
                )
            }
        }

        peerOnlineMap[peerDeviceId] = false
        val clear = cur != null && cur.peerId == peerDeviceId && cur.stage != AttemptStage.WAKING
        if (clear) activeAttempt = null
        return PeerOfflineDecision.MarkOffline(
            clearAttempt = clear,
            detail = if (isTargetNotConnected) "Device is not currently reachable on signaling." else "Signaling offline ($reason)."
        )
    }

    @Synchronized
    fun onIceState(peerId: String, connected: Boolean, disconnectedOrFailed: Boolean, nowMs: Long): AttemptStage {
        val cur = activeAttempt
        if (cur == null || cur.peerId != peerId) {
            return if (connected) AttemptStage.CONNECTED else AttemptStage.IDLE
        }
        return when {
            connected -> {
                val updated = cur.copy(stage = AttemptStage.CONNECTED, lastProgressAtMs = nowMs)
                activeAttempt = updated
                AttemptStage.CONNECTED
            }
            disconnectedOrFailed -> {
                val updated = cur.copy(stage = AttemptStage.RECONNECTING, lastProgressAtMs = nowMs)
                activeAttempt = updated
                AttemptStage.RECONNECTING
            }
            else -> {
                activeAttempt = cur.copy(lastProgressAtMs = nowMs)
                cur.stage
            }
        }
    }

    @Synchronized
    fun evaluateWatchdog(nowMs: Long): WatchdogOutcome {
        val cur = activeAttempt ?: return WatchdogOutcome.None
        return when (cur.stage) {
            AttemptStage.IDLE, AttemptStage.CONNECTED -> WatchdogOutcome.None
            AttemptStage.WAKING -> {
                val elapsed = nowMs - cur.startedAtMs
                if (elapsed >= wakeTimeoutMs) {
                    activeAttempt = null
                    WatchdogOutcome.TimedOut(
                        AttemptStage.WAKING,
                        "Device did not come online in ${wakeTimeoutMs / 1000}s. Ensure AirLink Standby is active or battery is Unrestricted on Child."
                    )
                } else if (nowMs - lastRetrySignalAtMs >= WAKE_RETRY_INTERVAL_MS && peerOnlineMap[cur.peerId] == true) {
                    lastRetrySignalAtMs = nowMs
                    WatchdogOutcome.RetryWakeRequest(AttemptStage.WAKING, elapsed)
                } else {
                    WatchdogOutcome.None
                }
            }
            AttemptStage.NEGOTIATING -> {
                val idleMs = nowMs - cur.lastProgressAtMs
                if (idleMs >= negotiationTimeoutMs) {
                    activeAttempt = null
                    WatchdogOutcome.TimedOut(
                        AttemptStage.NEGOTIATING,
                        "WebRTC negotiation timed out after ${negotiationTimeoutMs / 1000}s without ICE progress. Verify STUN/TURN or try Force TURN Relay."
                    )
                } else {
                    WatchdogOutcome.None
                }
            }
            AttemptStage.RECONNECTING -> {
                val downMs = nowMs - cur.lastProgressAtMs
                if (downMs >= reconnectGraceMs) {
                    activeAttempt = null
                    WatchdogOutcome.TimedOut(
                        AttemptStage.RECONNECTING,
                        "Reconnect grace (${reconnectGraceMs / 1000}s) expired; tap Connect to retry."
                    )
                } else if (nowMs - lastRetrySignalAtMs >= RECONNECT_RETRY_INTERVAL_MS && peerOnlineMap[cur.peerId] == true) {
                    lastRetrySignalAtMs = nowMs
                    WatchdogOutcome.RetryWakeRequest(AttemptStage.RECONNECTING, downMs)
                } else {
                    WatchdogOutcome.None
                }
            }
        }
    }

    @Synchronized
    fun clearAttempt(peerId: String? = null) {
        if (peerId == null || activeAttempt?.peerId == peerId) {
            activeAttempt = null
        }
    }

    @Synchronized
    fun currentAttempt(): ActiveAttempt? = activeAttempt

    @Synchronized
    fun isPeerOnlineOnSignaling(deviceId: String): Boolean = peerOnlineMap[deviceId] == true

    @Synchronized
    fun computeReachability(
        record: RemoteDeviceRecord,
        connectedPeerId: String
    ): DeviceReachabilityState {
        val cur = activeAttempt
        if (connectedPeerId == record.deviceId && cur?.stage == AttemptStage.CONNECTED) {
            return DeviceReachabilityState.CONNECTED
        }
        if (cur != null && cur.peerId == record.deviceId) {
            when (cur.stage) {
                AttemptStage.CONNECTED -> return DeviceReachabilityState.CONNECTED
                AttemptStage.RECONNECTING -> return DeviceReachabilityState.RECONNECTING
                AttemptStage.WAKING, AttemptStage.NEGOTIATING -> return DeviceReachabilityState.CONNECTING
                AttemptStage.IDLE -> Unit
            }
        }
        if (peerOnlineMap[record.deviceId] == true || record.isOnline) {
            return DeviceReachabilityState.ONLINE
        }
        return if (record.lastSeenAtMs > 0L) DeviceReachabilityState.LAST_SEEN else DeviceReachabilityState.OFFLINE
    }

    companion object {
        const val DEFAULT_WAKE_TIMEOUT_MS = 55_000L
        const val DEFAULT_NEGOTIATION_TIMEOUT_MS = 35_000L
        const val DEFAULT_RECONNECT_GRACE_MS = 25_000L
        private const val WAKE_RETRY_INTERVAL_MS = 5_000L
        private const val RECONNECT_RETRY_INTERVAL_MS = 4_000L
    }
}
