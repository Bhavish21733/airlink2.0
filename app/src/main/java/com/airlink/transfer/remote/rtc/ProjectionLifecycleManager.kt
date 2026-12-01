package com.airlink.transfer.remote.rtc

import com.airlink.transfer.remote.model.ScreenCaptureMode

/**
 * Pure state machine enforcing Android 14-16 MediaProjection invariants:
 * - At most ONE createVirtualDisplay() invocation per MediaProjection grant.
 * - Mode A (STANDARD): tears down projection + VirtualDisplay on subscriber disconnect/stop.
 * - Mode B (CONTINUOUS): creates ONE VirtualDisplay once when started from an active UI,
 *   keeps that single VirtualDisplay alive while continuous mode is active across PeerConnection
 *   disconnects/reconnects, and performs full teardown on stop, revocation, process death, or reboot.
 */
class ProjectionLifecycleManager {

    enum class AcquireAction {
        REQUIRE_CONSENT,
        CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH,
        REUSE_EXISTING_VIRTUAL_DISPLAY
    }

    enum class StopAction {
        NONE,
        DETACH_SUBSCRIBER_KEEP_DISPLAY,
        FULL_TEARDOWN
    }

    data class Snapshot(
        val mode: ScreenCaptureMode?,
        val hasProjection: Boolean,
        val hasVirtualDisplay: Boolean,
        val createVirtualDisplayCount: Int,
        val hasSubscriber: Boolean
    )

    private var mode: ScreenCaptureMode? = null
    private var hasProjection: Boolean = false
    private var hasVirtualDisplay: Boolean = false
    private var createVirtualDisplayCount: Int = 0
    private var hasSubscriber: Boolean = false

    @Synchronized
    fun onProjectionGranted(captureMode: ScreenCaptureMode) {
        resetInternal()
        mode = captureMode
        hasProjection = true
    }

    @Synchronized
    fun acquireCaptureSession(): AcquireAction {
        if (!hasProjection) {
            return AcquireAction.REQUIRE_CONSENT
        }
        if (!hasVirtualDisplay) {
            if (createVirtualDisplayCount >= 1) {
                // Defensive guard: never allow a second createVirtualDisplay on the same token.
                resetInternal()
                return AcquireAction.REQUIRE_CONSENT
            }
            createVirtualDisplayCount += 1
            hasVirtualDisplay = true
            hasSubscriber = true
            return AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH
        }
        hasSubscriber = true
        return AcquireAction.REUSE_EXISTING_VIRTUAL_DISPLAY
    }

    @Synchronized
    fun onRemoteStreamStopped(): StopAction {
        hasSubscriber = false
        if (!hasProjection) {
            resetInternal()
            return StopAction.FULL_TEARDOWN
        }
        return if (mode == ScreenCaptureMode.CONTINUOUS) {
            StopAction.DETACH_SUBSCRIBER_KEEP_DISPLAY
        } else {
            resetInternal()
            StopAction.FULL_TEARDOWN
        }
    }

    @Synchronized
    fun onOwnerStopOrRevokedOrProcessReset(): StopAction {
        val hadAnything = hasProjection || hasVirtualDisplay || createVirtualDisplayCount > 0 || mode != null
        resetInternal()
        return if (hadAnything) StopAction.FULL_TEARDOWN else StopAction.NONE
    }

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(
        mode = mode,
        hasProjection = hasProjection,
        hasVirtualDisplay = hasVirtualDisplay,
        createVirtualDisplayCount = createVirtualDisplayCount,
        hasSubscriber = hasSubscriber
    )

    private fun resetInternal() {
        mode = null
        hasProjection = false
        hasVirtualDisplay = false
        createVirtualDisplayCount = 0
        hasSubscriber = false
    }
}
