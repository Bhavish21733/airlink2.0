package com.airlink.transfer

import com.airlink.transfer.remote.model.ChildAuthorizationConfig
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
}
