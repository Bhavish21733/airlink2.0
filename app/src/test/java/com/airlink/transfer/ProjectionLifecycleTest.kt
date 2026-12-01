package com.airlink.transfer

import com.airlink.transfer.remote.model.ScreenCaptureMode
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager.AcquireAction
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager.StopAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionLifecycleTest {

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
}
