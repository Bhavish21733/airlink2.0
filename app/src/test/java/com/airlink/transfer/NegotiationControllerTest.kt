package com.airlink.transfer

import com.airlink.transfer.remote.rtc.NegotiationController
import com.airlink.transfer.remote.rtc.NegotiationController.IceDisposition
import com.airlink.transfer.remote.rtc.NegotiationController.OfferRequestResult
import com.airlink.transfer.remote.rtc.NegotiationController.RemoteAnswerDisposition
import com.airlink.transfer.remote.rtc.NegotiationController.RemoteOfferDisposition
import com.airlink.transfer.remote.rtc.NegotiationController.SignalingPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NegotiationControllerTest {

    @Test
    fun `early ICE candidates queue until setRemoteDescription completes then drain in order`() {
        val nc = NegotiationController()
        val gen = nc.startSession(polite = true)

        assertEquals(IceDisposition.QUEUED, nc.onRemoteIceCandidateReceived(gen, "0", 0, "cand-1"))
        assertEquals(IceDisposition.QUEUED, nc.onRemoteIceCandidateReceived(gen, "1", 1, "cand-2"))
        assertEquals(2, nc.snapshot().queuedIceCount)

        assertEquals(RemoteOfferDisposition.ACCEPT, nc.onRemoteOfferReceived(gen))
        val setRes = nc.onSetRemoteDescriptionSuccess(gen, wasOffer = true)
        assertTrue(setRes.accepted)
        assertTrue(setRes.createAnswer)
        assertEquals(listOf("cand-1", "cand-2"), setRes.drainedIce.map { it.sdp })
        assertEquals(0, nc.snapshot().queuedIceCount)

        // Subsequent candidates apply immediately
        assertEquals(IceDisposition.ADD_NOW, nc.onRemoteIceCandidateReceived(gen, "0", 0, "cand-3"))
    }

    @Test
    fun `offer SDP is emitted only after setLocalDescription success and overlapping offers coalesce`() {
        val nc = NegotiationController()
        val gen = nc.startSession(polite = false)

        val start = nc.requestLocalOffer(gen)
        assertTrue(start is OfferRequestResult.StartOffer)
        assertTrue(nc.onLocalOfferCreated(gen, success = true))

        // Overlapping track switch requests offer while first offer is not yet stable -> coalesced!
        assertEquals(OfferRequestResult.Queued, nc.requestLocalOffer(gen, iceRestart = false))
        assertEquals(OfferRequestResult.Queued, nc.requestLocalOffer(gen, iceRestart = true))
        assertEquals(SignalingPhase.STABLE, nc.snapshot().phase)

        // Sdp emits ONLY when onSetLocalSuccess runs
        val setLocal = nc.onSetLocalSuccess(gen, isOffer = true, finalSdp = "sdp-offer-1")
        assertTrue(setLocal.accepted)
        assertEquals("offer", setLocal.emitType)
        assertEquals("sdp-offer-1", setLocal.sdp)
        assertEquals(SignalingPhase.HAVE_LOCAL_OFFER, nc.snapshot().phase)

        // Remote answer returns state to STABLE and fires the coalesced ICE-restart offer
        assertEquals(RemoteAnswerDisposition.ACCEPT, nc.onRemoteAnswerReceived(gen))
        val remoteAns = nc.onSetRemoteDescriptionSuccess(gen, wasOffer = false)
        assertTrue(remoteAns.triggerNextOffer)
        assertTrue(remoteAns.nextOfferIceRestart)

        val followUp = nc.requestLocalOffer(gen, iceRestart = remoteAns.nextOfferIceRestart)
        assertTrue(followUp is OfferRequestResult.StartOffer)
        assertTrue((followUp as OfferRequestResult.StartOffer).iceRestart)
    }

    @Test
    fun `simultaneous offers glare resolves deterministically for polite vs impolite roles`() {
        val impolite = NegotiationController()
        val impGen = impolite.startSession(polite = false)
        assertTrue(impolite.requestLocalOffer(impGen) is OfferRequestResult.StartOffer)
        assertEquals(RemoteOfferDisposition.DROP_GLARE, impolite.onRemoteOfferReceived(impGen))
        // Colliding remote ICE candidates during glare are ignored
        assertEquals(IceDisposition.DROP_GLARE, impolite.onRemoteIceCandidateReceived(impGen, "0", 0, "glare-ice"))

        val polite = NegotiationController()
        val polGen = polite.startSession(polite = true)
        assertTrue(polite.requestLocalOffer(polGen) is OfferRequestResult.StartOffer)
        assertEquals(RemoteOfferDisposition.ROLLBACK_AND_ACCEPT, polite.onRemoteOfferReceived(polGen))
        // Polite peer accepts incoming ICE candidates after rollback
        assertEquals(IceDisposition.QUEUED, polite.onRemoteIceCandidateReceived(polGen, "0", 0, "ok-ice"))
    }

    @Test
    fun `closing or restarting session drops stale generation callbacks and ICE candidates`() {
        val nc = NegotiationController()
        val gen1 = nc.startSession(polite = true)
        assertTrue(nc.requestLocalOffer(gen1) is OfferRequestResult.StartOffer)
        assertEquals(IceDisposition.QUEUED, nc.onRemoteIceCandidateReceived(gen1, "0", 0, "old-cand"))

        val gen2 = nc.startSession(polite = true)
        assertFalse(nc.isActiveGeneration(gen1))
        assertTrue(nc.isActiveGeneration(gen2))

        // Late gen1 callbacks must be harmless no-ops and never mutate gen2
        assertFalse(nc.onLocalOfferCreated(gen1, success = true))
        val staleLocal = nc.onSetLocalSuccess(gen1, isOffer = true, finalSdp = "stale")
        assertFalse(staleLocal.accepted)
        assertNull(staleLocal.emitType)
        assertEquals(RemoteOfferDisposition.IGNORE_STALE, nc.onRemoteOfferReceived(gen1))
        assertEquals(IceDisposition.DROP_STALE, nc.onRemoteIceCandidateReceived(gen1, "0", 0, "late"))
        assertEquals(0, nc.snapshot().queuedIceCount)

        // Closing session invalidates active generation cleanly
        nc.closeSession(gen2)
        assertFalse(nc.isActiveGeneration(gen2))
        assertEquals(IceDisposition.DROP_STALE, nc.onRemoteIceCandidateReceived(gen2, "0", 0, "after-close"))
    }
}
