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
    fun markStandbyAwaitingSubscriber() {
        if (hasProjection && hasVirtualDisplay) {
            hasSubscriber = false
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

/**
 * Coordinates MediaProjection lifecycle transitions alongside preference cleanup and hardware handles.
 * Ensures preference scrubbing never clears an active VirtualDisplay / MediaProjection, and
 * full teardown releases hardware and resets ProjectionLifecycleManager exactly once.
 */
class ProjectionSessionController(
    val lifecycleManager: ProjectionLifecycleManager = ProjectionLifecycleManager()
) {
    interface PrefsHandle {
        fun clearArmedKeys()
    }

    interface CaptureHardwareHandle {
        fun hasActiveHardware(): Boolean
        fun createSingleVirtualDisplay(): Boolean
        fun attachSubscriber(): Boolean
        fun detachSubscriberHandle()
        fun releaseAllHardware()
    }

    enum class ProcessReconcileOutcome {
        PRESERVED_LIVE_CAPTURE,
        RESET_STALE_STATE
    }

    fun clearPersistedArmedPreferences(prefs: PrefsHandle) {
        prefs.clearArmedKeys()
    }

    @Synchronized
    fun resetProjectionLifecycle(
        hardware: CaptureHardwareHandle,
        prefs: PrefsHandle
    ): ProjectionLifecycleManager.StopAction {
        hardware.releaseAllHardware()
        clearPersistedArmedPreferences(prefs)
        return lifecycleManager.onOwnerStopOrRevokedOrProcessReset()
    }

    @Synchronized
    fun reconcileProcessState(
        hardware: CaptureHardwareHandle,
        prefs: PrefsHandle
    ): ProcessReconcileOutcome {
        clearPersistedArmedPreferences(prefs)
        if (hardware.hasActiveHardware() && lifecycleManager.snapshot().hasProjection) {
            return ProcessReconcileOutcome.PRESERVED_LIVE_CAPTURE
        }
        hardware.releaseAllHardware()
        lifecycleManager.onOwnerStopOrRevokedOrProcessReset()
        return ProcessReconcileOutcome.RESET_STALE_STATE
    }

    @Synchronized
    fun startProjectionPipeline(
        captureMode: ScreenCaptureMode,
        hardware: CaptureHardwareHandle,
        prefs: PrefsHandle
    ): Boolean {
        // Release any previous session once before binding a new MediaProjection.
        resetProjectionLifecycle(hardware, prefs)
        lifecycleManager.onProjectionGranted(captureMode)
        val action = lifecycleManager.acquireCaptureSession()
        if (action != ProjectionLifecycleManager.AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH) {
            resetProjectionLifecycle(hardware, prefs)
            return false
        }
        if (!hardware.createSingleVirtualDisplay()) {
            resetProjectionLifecycle(hardware, prefs)
            return false
        }
        // Scrub stale persisted prefs only; keep live ProjectionLifecycleManager state intact.
        clearPersistedArmedPreferences(prefs)
        lifecycleManager.markStandbyAwaitingSubscriber()
        return true
    }

    @Synchronized
    fun attachSubscriber(
        hardware: CaptureHardwareHandle,
        prefs: PrefsHandle
    ): Boolean {
        if (!hardware.hasActiveHardware()) {
            resetProjectionLifecycle(hardware, prefs)
            return false
        }
        val action = lifecycleManager.acquireCaptureSession()
        if (action == ProjectionLifecycleManager.AcquireAction.REQUIRE_CONSENT) {
            return false
        }
        return hardware.attachSubscriber()
    }

    @Synchronized
    fun detachSubscriber(
        endRemoteView: Boolean,
        hardware: CaptureHardwareHandle,
        prefs: PrefsHandle
    ): ProjectionLifecycleManager.StopAction {
        hardware.detachSubscriberHandle()
        if (!endRemoteView) {
            return ProjectionLifecycleManager.StopAction.NONE
        }
        val stopAction = lifecycleManager.onRemoteStreamStopped()
        if (stopAction == ProjectionLifecycleManager.StopAction.FULL_TEARDOWN) {
            resetProjectionLifecycle(hardware, prefs)
        }
        return stopAction
    }
}
