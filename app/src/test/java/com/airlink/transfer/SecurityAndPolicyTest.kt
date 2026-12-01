package com.airlink.transfer

import com.airlink.transfer.remote.model.ChildAuthorizationConfig
import com.airlink.transfer.remote.model.OnlinePeerInfo
import com.airlink.transfer.remote.model.RemoteDeviceRecord
import com.airlink.transfer.remote.model.RemoteDeviceSelector
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.ChildAuthorizationPolicy
import com.airlink.transfer.remote.security.NetworkTransportPolicy
import com.airlink.transfer.remote.signaling.SignalingClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndPolicyTest {

    @Test
    fun `child authorization enforces pause, allowlist, camera toggles, mic, and foreground eligibility`() {
        val cfg = ChildAuthorizationConfig(
            allowRearCamera = true,
            allowFrontCamera = false,
            allowOneWayMic = false,
            allowScreenSharing = true,
            allowedControllerIds = listOf("parent-trusted"),
            restrictToAllowedControllers = true,
            remoteAccessPaused = false
        )

        assertTrue(ChildAuthorizationPolicy.evaluateSessionRequest(cfg, "parent-trusted").allowed)
        assertFalse(ChildAuthorizationPolicy.evaluateSessionRequest(cfg, "parent-other").allowed)
        assertFalse(ChildAuthorizationPolicy.evaluateSessionRequest(cfg.copy(remoteAccessPaused = true), "parent-trusted").allowed)

        // Front camera & audio disabled by owner toggles
        assertFalse(
            ChildAuthorizationPolicy.evaluateCameraRequest(
                config = cfg,
                frontCamera = true,
                includeAudio = false,
                hasCameraPermission = true,
                hasMicPermission = true,
                isForegroundEligible = true
            ).allowed
        )
        assertFalse(
            ChildAuthorizationPolicy.evaluateCameraRequest(
                config = cfg,
                frontCamera = false,
                includeAudio = true,
                hasCameraPermission = true,
                hasMicPermission = true,
                isForegroundEligible = true
            ).allowed
        )

        // Rear camera without audio blocked when backgrounded (no overlay bypass)
        val bgDecision = ChildAuthorizationPolicy.evaluateCameraRequest(
            config = cfg,
            frontCamera = false,
            includeAudio = false,
            hasCameraPermission = true,
            hasMicPermission = false,
            isForegroundEligible = false
        )
        assertFalse(bgDecision.allowed)
        assertTrue(bgDecision.requireForegroundPrompt)

        // Allowed when foreground-eligible
        assertTrue(
            ChildAuthorizationPolicy.evaluateCameraRequest(
                config = cfg,
                frontCamera = false,
                includeAudio = false,
                hasCameraPermission = true,
                hasMicPermission = false,
                isForegroundEligible = true
            ).allowed
        )

        // Audio-only follows mic toggle + foreground rule
        assertFalse(
            ChildAuthorizationPolicy.evaluateAudioOnlyRequest(cfg, hasMicPermission = true, isForegroundEligible = true).allowed
        )
        assertTrue(
            ChildAuthorizationPolicy.evaluateAudioOnlyRequest(
                cfg.copy(allowOneWayMic = true),
                hasMicPermission = true,
                isForegroundEligible = true
            ).allowed
        )
    }

    @Test
    fun `network transport policy enforces https or wss for public hosts and limits cleartext to LAN`() {
        assertTrue(NetworkTransportPolicy.isSecureRemoteUrl("https://airlink-signaling.onrender.com"))
        assertTrue(NetworkTransportPolicy.isSecureRemoteUrl("wss://airlink-signaling.onrender.com/ws"))
        assertFalse(NetworkTransportPolicy.isSecureRemoteUrl("http://airlink-signaling.onrender.com"))
        assertFalse(NetworkTransportPolicy.isSecureRemoteUrl("ws://example.com/ws"))
        assertFalse(NetworkTransportPolicy.isSecureRemoteUrl("http://8.8.8.8:8080"))

        assertTrue(NetworkTransportPolicy.isSecureRemoteUrl("http://192.168.1.42:8080"))
        assertTrue(NetworkTransportPolicy.isAllowedLanHttpUrl("http://10.0.0.5:8080"))
        assertTrue(NetworkTransportPolicy.isAllowedLanHttpUrl("http://172.16.4.12:8080"))
        assertTrue(NetworkTransportPolicy.isAllowedLanHttpUrl("http://127.0.0.1:8080"))
        assertTrue(NetworkTransportPolicy.isAllowedLanHttpUrl("http://localhost:8080"))
        assertFalse(NetworkTransportPolicy.isAllowedLanHttpUrl("http://172.32.0.1:8080"))
    }

    @Test
    fun `signaling backoff includes jitter and respects exponential cap`() {
        assertEquals(2_500L, SignalingClient.computeReconnectDelayMs(attempt = 1, jitterMs = 500L))
        assertEquals(4_250L, SignalingClient.computeReconnectDelayMs(attempt = 2, jitterMs = 250L))
        assertEquals(33_000L, SignalingClient.computeReconnectDelayMs(attempt = 10, jitterMs = 1_000L))
    }

    @Test
    fun `trusted controller policy remembers approved parents and requires prompt for unrecognized devices`() {
        val cfg = ChildAuthorizationConfig(
            trustedControllerIds = listOf("parent-remembered"),
            restrictToAllowedControllers = false,
            remoteAccessPaused = false
        )
        assertTrue(ChildAuthorizationPolicy.evaluateSessionRequest(cfg, "parent-remembered", requireTrustedController = true).allowed)

        val unknown = ChildAuthorizationPolicy.evaluateSessionRequest(cfg, "parent-unknown", requireTrustedController = true)
        assertFalse(unknown.allowed)
        assertTrue(unknown.requireForegroundPrompt)

        val paused = ChildAuthorizationPolicy.evaluateSessionRequest(cfg.copy(remoteAccessPaused = true), "parent-remembered", requireTrustedController = true)
        assertFalse(paused.allowed)
        assertFalse(paused.requireForegroundPrompt)
    }

    @Test
    fun `device selector avoids guessing when multiple children exist and merges presence honestly`() {
        assertEquals(
            RemoteDeviceSelector.ChildSelectionResult.NoChildLinked,
            RemoteDeviceSelector.selectChildForAction(emptyList(), "", "")
        )

        val child1 = RemoteDeviceRecord("c1", "Phone A", "managed", "android", "u1", isOnline = false, lastSeenAtMs = 1_000L)
        val child2 = RemoteDeviceRecord("c2", "Phone B", "managed", "android", "u1", isOnline = true, lastSeenAtMs = 2_000L)
        val parentDoc = RemoteDeviceRecord("p1", "Parent", "controller", "android", "u1", isOnline = true, lastSeenAtMs = 3_000L)

        // Single child auto-selects cleanly
        assertEquals(
            RemoteDeviceSelector.ChildSelectionResult.Selected(child1),
            RemoteDeviceSelector.selectChildForAction(listOf(child1, parentDoc), "", "")
        )

        // Multiple children require explicit chooser unless selected or connected
        val multiRes = RemoteDeviceSelector.selectChildForAction(listOf(child1, child2), "", "")
        assertTrue(multiRes is RemoteDeviceSelector.ChildSelectionResult.RequireChooser)

        val explicitRes = RemoteDeviceSelector.selectChildForAction(listOf(child1, child2), selectedDeviceId = "c1", connectedPeerId = "")
        assertEquals(RemoteDeviceSelector.ChildSelectionResult.Selected(child1), explicitRes)

        // Merge preserves online flag while excluding revoked entries
        val fresh = listOf(
            child1.copy(isOnline = false, lastSeenAtMs = 5_000L),
            child2.copy(revoked = true)
        )
        val merged = RemoteDeviceSelector.mergeAuthorizedDevices(listOf(child1.copy(isOnline = true), child2), fresh, RemoteRole.MANAGED)
        assertEquals(1, merged.size)
        assertTrue(merged[0].isOnline)
        assertEquals(5_000L, merged[0].lastSeenAtMs)

        // Signaling online peers marks disconnected saved devices offline honestly
        val afterDisconnect = RemoteDeviceSelector.applyOnlinePeers(
            existing = merged,
            peers = emptyList(),
            ownerUid = "u1",
            filterRole = RemoteRole.MANAGED,
            nowMs = 9_000L
        )
        assertFalse(afterDisconnect[0].isOnline)
        assertEquals("Last seen 3m ago", RemoteDeviceSelector.formatLastSeenLabel(1_000L, isOnline = false, nowMs = 181_000L))
    }
}
