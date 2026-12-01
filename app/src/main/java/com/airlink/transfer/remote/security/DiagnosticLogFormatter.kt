package com.airlink.transfer.remote.security

import com.airlink.transfer.remote.model.AuditLogEntry
import com.airlink.transfer.remote.model.RemoteUiState

/**
 * Produces redacted, copy-ready connection/reliability diagnostics with zero secret exposure.
 */
object DiagnosticLogFormatter {

    private val BEARER_REGEX = Regex("""(?i)(Bearer\s+)[A-Za-z0-9\-._~+/]+=*""")
    private val TOKEN_QUERY_REGEX = Regex("""(?i)([?&](?:token|auth|key|credential|password|secret)=)[^&\s]+""")
    private val EMAIL_REGEX = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""")
    private val SDP_CREDS_REGEX = Regex("""(?im)^a=(ice-pwd|ice-ufrag|fingerprint):.*$""")
    private val UID_FIELD_REGEX = Regex("""(?i)\b(uid[=: ]+)[A-Za-z0-9_\-]{8,}""")

    fun redact(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(BEARER_REGEX, "$1[REDACTED]")
            .replace(TOKEN_QUERY_REGEX, "$1[REDACTED]")
            .replace(EMAIL_REGEX, "[REDACTED_EMAIL]")
            .replace(SDP_CREDS_REGEX, "a=$1:[REDACTED]")
            .replace(UID_FIELD_REGEX, "$1[REDACTED_UID]")
    }

    fun buildSummary(
        versionName: String,
        flavor: String,
        sdkInt: Int,
        state: RemoteUiState,
        auditLogs: List<AuditLogEntry>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val hbAgeSec = if (state.lastHeartbeatAtMs > 0L) {
            ((nowMs - state.lastHeartbeatAtMs).coerceAtLeast(0L) / 1000L).toString() + "s ago"
        } else {
            "never"
        }
        val lines = buildList {
            add("AirLink Diagnostics | v$versionName ($flavor) | Android API $sdkInt")
            add("Role=${state.role.wireValue} | SignalingConnected=${state.signalingConnected} | Phase=${state.phase.name}")
            add("Reachability=${state.selectedReachabilityState.name} | Standby=${state.isStandbyActive} | AudioStandby=${state.childAudioStandbyActive}")
            add("ScreenArmed=${state.isScreenMirrorArmed} (${state.screenCaptureMode.wireValue}) | TURN=${state.isTurnConfigured} (${state.turnMode}) | ICE=${state.activeIceCandidateType.ifBlank { "none" }}")
            add("BatteryUnrestricted=${state.batteryOptimizationIgnored?.toString() ?: "unknown"} | Heartbeat=$hbAgeSec")
            add("NotifSync: localSupported=checkFlavor, childSupported=${state.childNotificationSyncSupported}, childEnabled=${state.childNotificationSyncEnabled}, listenerBound=${state.childNotificationListenerConnected}")
            if (state.connectionStageDetail.isNotBlank()) {
                add("StageDetail: ${redact(state.connectionStageDetail)}")
            }
            if (state.errorMessage.isNotBlank()) {
                add("LastError: ${redact(state.errorMessage)}")
            }
            add("--- Recent Redacted Audit Events ---")
            for (entry in auditLogs.take(15)) {
                add("${entry.timestampMs} [${entry.event}] ${redact(entry.detail)}")
            }
        }
        return lines.joinToString("\n")
    }
}
