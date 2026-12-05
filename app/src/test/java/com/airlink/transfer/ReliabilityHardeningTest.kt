package com.airlink.transfer

import com.airlink.transfer.data.NotificationOutbox
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.model.AuditLogEntry
import com.airlink.transfer.remote.model.CallLogCodec
import com.airlink.transfer.remote.model.ChildCallState
import com.airlink.transfer.remote.model.DeviceReachabilityState
import com.airlink.transfer.remote.model.DeviceReachabilityTracker
import com.airlink.transfer.remote.model.OnlinePeerInfo
import com.airlink.transfer.remote.model.RemoteDeviceRecord
import com.airlink.transfer.remote.model.RemoteDeviceSelector
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.model.RemoteUiState
import com.airlink.transfer.remote.model.SyncedCallRecord
import com.airlink.transfer.remote.rtc.AudioRoutingPolicy
import com.airlink.transfer.remote.security.DiagnosticLogFormatter
import com.airlink.transfer.remote.security.PermissionPromptPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliabilityHardeningTest {

    @Test
    fun `target_not_connected during wake keeps attempt alive instead of false offline`() {
        val tracker = DeviceReachabilityTracker(
            wakeTimeoutMs = 55_000L,
            negotiationTimeoutMs = 35_000L,
            reconnectGraceMs = 25_000L
        )
        val start = tracker.beginAttempt("child-1", nowMs = 1_000L)
        assertTrue(start is DeviceReachabilityTracker.BeginAttemptResult.Started)
        assertTrue((start as DeviceReachabilityTracker.BeginAttemptResult.Started).shouldSendWake)

        // Duplicate beginAttempt must not spawn competing session
        assertTrue(tracker.beginAttempt("child-1", nowMs = 2_000L) is DeviceReachabilityTracker.BeginAttemptResult.AlreadyInProgress)

        // Server says target_not_connected while child is waking via FCM -> must KEEP WAITING
        val decision = tracker.onPeerOffline(
            peerDeviceId = "child-1",
            reason = "target_not_connected",
            incomingSessionId = null,
            incomingEpoch = null,
            nowMs = 3_000L
        )
        assertTrue(decision is DeviceReachabilityTracker.PeerOfflineDecision.KeepWaitingForWake)

        // At 30s (Render cold start + FCM wake > old 25s cutoff), watchdog must NOT time out
        assertEquals(DeviceReachabilityTracker.WatchdogOutcome.None, tracker.evaluateWatchdog(31_000L))

        // Child reconnects -> peer-online advances stage and requests immediate retry
        val online = tracker.onPeerOnline(
            OnlinePeerInfo("child-1", "Pixel", "android", "managed", lastHeartbeatAtMs = 32_000L, presenceEpoch = 5L),
            nowMs = 32_000L
        )
        assertTrue(online.shouldRetrySessionRequest)

        // Old stale peer-offline from lower epoch must be ignored
        val stale = tracker.onPeerOffline(
            peerDeviceId = "child-1",
            reason = "socket_closed",
            incomingSessionId = null,
            incomingEpoch = 3L,
            nowMs = 33_000L
        )
        assertTrue(stale is DeviceReachabilityTracker.PeerOfflineDecision.IgnoreStale)

        // Exceeding full 55s wake timeout fails cleanly
        val tracker2 = DeviceReachabilityTracker(wakeTimeoutMs = 55_000L)
        tracker2.beginAttempt("child-2", nowMs = 1_000L)
        val timeout = tracker2.evaluateWatchdog(56_500L)
        assertTrue(timeout is DeviceReachabilityTracker.WatchdogOutcome.TimedOut)
    }

    @Test
    fun `temporary ICE disconnect moves reachability to RECONNECTING never OFFLINE`() {
        val tracker = DeviceReachabilityTracker()
        tracker.beginAttempt("child-1", nowMs = 1_000L)
        tracker.onIceState("child-1", connected = true, disconnectedOrFailed = false, nowMs = 5_000L)

        val record = RemoteDeviceRecord("child-1", "Pixel", "managed", "android", "uid", isOnline = true, lastSeenAtMs = 5_000L)
        assertEquals(DeviceReachabilityState.CONNECTED, tracker.computeReachability(record, "child-1"))

        tracker.onIceState("child-1", connected = false, disconnectedOrFailed = true, nowMs = 8_000L)
        assertEquals(DeviceReachabilityState.RECONNECTING, tracker.computeReachability(record, "child-1"))
        assertEquals("Reconnecting...", RemoteDeviceSelector.formatReachabilityBadge(DeviceReachabilityState.RECONNECTING, 5_000L, 9_000L))
    }

    @Test
    fun `notification outbox buffers offline notifications, deduplicates, and flushes cleanly`() {
        val outbox = NotificationOutbox(maxQueued = 3, dedupWindowMs = 30_000L)
        val n1 = SyncedNotification("SMS", "Code", "123456", 1_700_000_000_000L, "com.sms", "k1")
        val n2 = SyncedNotification("Chat", "Hi", "Ping", 1_700_000_001_000L, "com.chat", "k2")

        // Buffered when WebRTC DataChannel is not ready
        assertTrue(outbox.recordOrQueue(n1, channelReady = false, nowMs = 1_000L) is NotificationOutbox.EnqueueResult.Queued)
        // Duplicate key within window is dropped
        assertEquals(
            NotificationOutbox.EnqueueResult.DroppedDuplicate,
            outbox.recordOrQueue(n1, channelReady = false, nowMs = 5_000L)
        )
        assertTrue(outbox.recordOrQueue(n2, channelReady = false, nowMs = 6_000L) is NotificationOutbox.EnqueueResult.Queued)
        assertEquals(2, outbox.pendingCount())

        val flushed = outbox.drainAll()
        assertEquals(listOf(n1, n2), flushed)
        assertEquals(0, outbox.pendingCount())

        // Parent inbox deduplication preserves single copy
        val merged = NotificationOutbox.mergeIncoming(listOf(n1), n1)
        assertEquals(1, merged.size)
    }

    @Test
    fun `audio routing defaults to speakerphone and uses bluetooth when connected`() {
        assertEquals(
            AudioRoutingPolicy.RouteChoice.SPEAKER,
            AudioRoutingPolicy.resolvePreferredRoute("speaker", hasExternalHeadset = false)
        )
        assertEquals(
            AudioRoutingPolicy.RouteChoice.BLUETOOTH,
            AudioRoutingPolicy.resolvePreferredRoute("bluetooth", hasExternalHeadset = true)
        )
        assertEquals(
            AudioRoutingPolicy.RouteChoice.SPEAKER,
            AudioRoutingPolicy.resolvePreferredRoute("bluetooth", hasExternalHeadset = false)
        )
        assertEquals(
            AudioRoutingPolicy.RouteChoice.EARPIECE,
            AudioRoutingPolicy.resolvePreferredRoute("earpiece", hasExternalHeadset = true)
        )
    }

    @Test
    fun `permission prompt planner skips granted permissions and escalates permanent denial to Settings`() {
        val onlyMicMissing = PermissionPromptPlanner.planCameraAndMicRequest(
            cameraGranted = true,
            micGranted = false,
            needCamera = true,
            needMic = true
        )
        assertEquals(listOf("android.permission.RECORD_AUDIO"), onlyMicMissing.toRequest)
        assertFalse(onlyMicMissing.shouldOpenAppSettings)

        val blocked = PermissionPromptPlanner.planCameraAndMicRequest(
            cameraGranted = false,
            micGranted = true,
            needCamera = true,
            needMic = false,
            cameraPermanentlyDenied = true
        )
        assertTrue(blocked.toRequest.isEmpty())
        assertTrue(blocked.shouldOpenAppSettings)
    }

    @Test
    fun `diagnostic formatter redacts bearer tokens, query auth, emails, and SDP ICE credentials`() {
        val raw = "Error calling https://api.example.com?token=secret123 with Bearer eyJhbGci.xyz uid=u12345678 user@mail.com\na=ice-pwd:supersecretpwd"
        val clean = DiagnosticLogFormatter.redact(raw)
        assertFalse(clean.contains("secret123"))
        assertFalse(clean.contains("eyJhbGci"))
        assertFalse(clean.contains("user@mail.com"))
        assertFalse(clean.contains("supersecretpwd"))

        val summary = DiagnosticLogFormatter.buildSummary(
            versionName = "1.0.29",
            flavor = "play",
            sdkInt = 35,
            state = RemoteUiState(phase = RemotePhase.SIGNALING_ONLINE, isTurnConfigured = true, turnMode = "ephemeral-hmac"),
            auditLogs = listOf(AuditLogEntry(1000L, "AUTH", "Signed in as test@secret.org"))
        )
        assertFalse(summary.contains("test@secret.org"))
        assertTrue(summary.contains("v1.0.29 (play)"))
    }

    @Test
    fun `notification batch merge and wire roundtrip preserve newest unique alerts`() {
        val older = SyncedNotification("WhatsApp", "Mom", "Call me", 1_700_000_001_000L, "com.whatsapp", "w1")
        val newer = SyncedNotification("Phone", "Missed Call", "Dad", 1_700_000_005_000L, "com.android.dialer", "p1")
        val merged = NotificationOutbox.mergeBatch(listOf(older), listOf(older, newer))
        assertEquals(2, merged.size)
        assertEquals(newer.key, merged.first().key)

        val wire = NotificationOutbox.toWireMaps(merged)
        val restored = NotificationOutbox.fromWireMaps(wire)
        assertEquals(merged.size, restored.size)
        assertEquals("Phone", restored.first().app)
    }

    @Test
    fun `call log codec maps types, merges uniquely, and roundtrips call state`() {
        assertEquals("INCOMING", CallLogCodec.mapAndroidCallType(1))
        assertEquals("OUTGOING", CallLogCodec.mapAndroidCallType(2))
        assertEquals("MISSED", CallLogCodec.mapAndroidCallType(3))
        assertEquals("REJECTED", CallLogCodec.mapAndroidCallType(5))

        val c1 = SyncedCallRecord("101", "Alice", "+919876543210", "INCOMING", 42L, 1_700_000_010_000L)
        val c2 = SyncedCallRecord("102", "", "+911234567890", "MISSED", 0L, 1_700_000_020_000L)
        val merged = CallLogCodec.mergeCalls(listOf(c1), listOf(c1, c2))
        assertEquals(2, merged.size)
        assertEquals("102", merged.first().id)

        val restoredCalls = CallLogCodec.fromWireMaps(CallLogCodec.toWireMaps(merged))
        assertEquals(2, restoredCalls.size)
        assertEquals(42L, restoredCalls[1].durationSeconds)

        val cs = ChildCallState(state = "RINGING", number = "+919876543210", name = "Alice", updatedAtMs = 999L)
        val restoredState = CallLogCodec.callStateFromWireMap(CallLogCodec.callStateToWireMap(cs))
        assertEquals(cs, restoredState)
    }
}
