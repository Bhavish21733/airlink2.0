package com.airlink.transfer

import com.airlink.transfer.remote.model.ScreenCaptureMode
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager.AcquireAction
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager.StopAction
import com.airlink.transfer.remote.rtc.ProjectionSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionLifecycleTest {

    private class FakeHardware : ProjectionSessionController.CaptureHardwareHandle {
        var projectionAlive = false
        var virtualDisplayAlive = false
        var subscriberAttached = false
        var createCalls = 0
        var releaseCalls = 0
        var detachCalls = 0

        override fun hasActiveHardware(): Boolean = projectionAlive && virtualDisplayAlive

        override fun createSingleVirtualDisplay(): Boolean {
            createCalls += 1
            projectionAlive = true
            virtualDisplayAlive = true
            return true
        }

        override fun attachSubscriber(): Boolean {
            if (!hasActiveHardware()) return false
            subscriberAttached = true
            return true
        }

        override fun detachSubscriberHandle() {
            detachCalls += 1
            subscriberAttached = false
        }

        override fun releaseAllHardware() {
            val hadHardware = projectionAlive || virtualDisplayAlive || subscriberAttached
            subscriberAttached = false
            virtualDisplayAlive = false
            projectionAlive = false
            if (hadHardware) releaseCalls += 1
        }
    }

    private class FakePrefs : ProjectionSessionController.PrefsHandle {
        var armedPref = true
        var continuousPref = true
        var clearCount = 0

        override fun clearArmedKeys() {
            clearCount += 1
            armedPref = false
            continuousPref = false
        }
    }

    @Test
    fun `mode A standard creates at most one VirtualDisplay and tears down on stop`() {
        val mgr = ProjectionLifecycleManager()
        assertEquals(AcquireAction.REQUIRE_CONSENT, mgr.acquireCaptureSession())

        mgr.onProjectionGranted(ScreenCaptureMode.STANDARD)
        assertEquals(AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH, mgr.acquireCaptureSession())
        assertEquals(1, mgr.snapshot().createVirtualDisplayCount)

        // Stopping remote view in Mode A tears down projection so second session must re-prompt
        assertEquals(StopAction.FULL_TEARDOWN, mgr.onRemoteStreamStopped())
        val after = mgr.snapshot()
        assertFalse(after.hasProjection)
        assertFalse(after.hasVirtualDisplay)
        assertEquals(0, after.createVirtualDisplayCount)
        assertEquals(AcquireAction.REQUIRE_CONSENT, mgr.acquireCaptureSession())
    }

    @Test
    fun `mode B continuous reuses single VirtualDisplay across controller disconnects without recreating`() {
        val mgr = ProjectionLifecycleManager()
        mgr.onProjectionGranted(ScreenCaptureMode.CONTINUOUS)

        // First session creates the single VirtualDisplay
        assertEquals(AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH, mgr.acquireCaptureSession())
        assertEquals(1, mgr.snapshot().createVirtualDisplayCount)

        // Controller disconnects or pauses screen view -> detach subscriber ONLY, keep single display alive
        assertEquals(StopAction.DETACH_SUBSCRIBER_KEEP_DISPLAY, mgr.onRemoteStreamStopped())
        assertTrue(mgr.snapshot().hasProjection)
        assertTrue(mgr.snapshot().hasVirtualDisplay)
        assertFalse(mgr.snapshot().hasSubscriber)
        assertEquals(1, mgr.snapshot().createVirtualDisplayCount)

        // Second & third controller reconnects reuse existing VirtualDisplay (never calls createVirtualDisplay again)
        assertEquals(AcquireAction.REUSE_EXISTING_VIRTUAL_DISPLAY, mgr.acquireCaptureSession())
        assertEquals(1, mgr.snapshot().createVirtualDisplayCount)

        assertEquals(StopAction.DETACH_SUBSCRIBER_KEEP_DISPLAY, mgr.onRemoteStreamStopped())
        assertEquals(AcquireAction.REUSE_EXISTING_VIRTUAL_DISPLAY, mgr.acquireCaptureSession())
        assertEquals(1, mgr.snapshot().createVirtualDisplayCount)
    }

    @Test
    fun `revocation or process reset clears continuous armed state and requires fresh consent`() {
        val mgr = ProjectionLifecycleManager()
        mgr.onProjectionGranted(ScreenCaptureMode.CONTINUOUS)
        assertEquals(AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH, mgr.acquireCaptureSession())

        assertEquals(StopAction.FULL_TEARDOWN, mgr.onOwnerStopOrRevokedOrProcessReset())
        assertEquals(StopAction.NONE, mgr.onOwnerStopOrRevokedOrProcessReset())

        val snap = mgr.snapshot()
        assertFalse(snap.hasProjection)
        assertFalse(snap.hasVirtualDisplay)
        assertEquals(0, snap.createVirtualDisplayCount)
        assertEquals(AcquireAction.REQUIRE_CONSENT, mgr.acquireCaptureSession())
    }

    @Test
    fun `controller mode A creates 1 VirtualDisplay, attaches subscriber, and resets everything on stop`() {
        val controller = ProjectionSessionController()
        val hw = FakeHardware()
        val prefs = FakePrefs()

        // Start pipeline (must scrub prefs without resetting the newly created VirtualDisplay / lifecycle)
        assertTrue(controller.startProjectionPipeline(ScreenCaptureMode.STANDARD, hw, prefs))
        assertEquals(1, hw.createCalls)
        assertTrue(hw.hasActiveHardware())
        assertTrue(controller.lifecycleManager.snapshot().hasProjection)
        assertEquals(1, controller.lifecycleManager.snapshot().createVirtualDisplayCount)
        assertFalse(prefs.armedPref)
        assertFalse(prefs.continuousPref)

        // Attach subscriber reuses the existing single VirtualDisplay (zero duplicate createVirtualDisplay calls)
        assertTrue(controller.attachSubscriber(hw, prefs))
        assertTrue(hw.subscriberAttached)
        assertEquals(1, hw.createCalls)
        assertEquals(1, controller.lifecycleManager.snapshot().createVirtualDisplayCount)

        // Stop standard session -> full teardown of hardware and lifecycle
        assertEquals(StopAction.FULL_TEARDOWN, controller.detachSubscriber(endRemoteView = true, hardware = hw, prefs = prefs))
        assertFalse(hw.hasActiveHardware())
        assertFalse(hw.subscriberAttached)
        assertEquals(1, hw.releaseCalls)
        assertFalse(controller.lifecycleManager.snapshot().hasProjection)
        assertFalse(controller.attachSubscriber(hw, prefs))
        assertEquals(AcquireAction.REQUIRE_CONSENT, controller.lifecycleManager.acquireCaptureSession())
    }

    @Test
    fun `controller mode B survives pref clear and RemoteSessionService recreation, releasing once on explicit stop or system revoke`() {
        val controller = ProjectionSessionController()
        val hw = FakeHardware()
        val prefs = FakePrefs()

        // Obtain Mode B grant -> creates 1 VirtualDisplay and scrubs stale armed prefs ONLY
        assertTrue(controller.startProjectionPipeline(ScreenCaptureMode.CONTINUOUS, hw, prefs))
        assertEquals(1, hw.createCalls)
        assertTrue(hw.hasActiveHardware())
        assertEquals(ScreenCaptureMode.CONTINUOUS, controller.lifecycleManager.snapshot().mode)
        assertEquals(1, controller.lifecycleManager.snapshot().createVirtualDisplayCount)

        // Attach subscriber -> streams on single display
        assertTrue(controller.attachSubscriber(hw, prefs))
        assertTrue(hw.subscriberAttached)

        // Detach on remote view end -> DETACH_SUBSCRIBER_KEEP_DISPLAY
        assertEquals(
            StopAction.DETACH_SUBSCRIBER_KEEP_DISPLAY,
            controller.detachSubscriber(endRemoteView = true, hardware = hw, prefs = prefs)
        )
        assertFalse(hw.subscriberAttached)
        assertTrue(hw.hasActiveHardware())
        assertEquals(0, hw.releaseCalls)
        assertEquals(1, controller.lifecycleManager.snapshot().createVirtualDisplayCount)

        // Simulate RemoteSessionService.onCreate() / signaling restart in-process -> must NOT reset active Mode B capture
        prefs.armedPref = true
        assertEquals(
            ProjectionSessionController.ProcessReconcileOutcome.PRESERVED_LIVE_CAPTURE,
            controller.reconcileProcessState(hw, prefs)
        )
        assertFalse(prefs.armedPref)
        assertTrue(hw.hasActiveHardware())
        assertTrue(controller.lifecycleManager.snapshot().hasProjection)

        // Controller reconnects -> attachSubscriber succeeds with createVirtualDisplayCount still == 1
        assertTrue(controller.attachSubscriber(hw, prefs))
        assertTrue(hw.subscriberAttached)
        assertEquals(1, hw.createCalls)
        assertEquals(1, controller.lifecycleManager.snapshot().createVirtualDisplayCount)

        // Explicit Stop or Android MediaProjection.Callback.onStop() -> releases hardware & resets lifecycle once
        assertEquals(StopAction.FULL_TEARDOWN, controller.resetProjectionLifecycle(hw, prefs))
        assertEquals(1, hw.releaseCalls)
        assertFalse(hw.hasActiveHardware())
        assertFalse(controller.lifecycleManager.snapshot().hasProjection)
        assertEquals(AcquireAction.REQUIRE_CONSENT, controller.lifecycleManager.acquireCaptureSession())

        // Simulate fresh process restart after process death -> no live hardware -> reconcile resets cleanly
        prefs.continuousPref = true
        assertEquals(
            ProjectionSessionController.ProcessReconcileOutcome.RESET_STALE_STATE,
            controller.reconcileProcessState(hw, prefs)
        )
        assertFalse(prefs.continuousPref)
        assertEquals(1, hw.releaseCalls)
    }
}
