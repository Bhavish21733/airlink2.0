package com.airlink.transfer.remote.rtc

/**
 * Pure, deterministic WebRTC Perfect Negotiation and generation-scoped ICE queue state machine.
 * Enforces:
 * - SDP emission only after setLocalDescription(onSetSuccess) succeeds.
 * - Serialized negotiation lock (queues local renegotiation instead of overlapping createOffer calls).
 * - Glare resolution (polite peer rolls back & accepts remote offer; impolite peer ignores colliding offer).
 * - Session generation scoping so stale callbacks/ICE candidates from disposed PeerConnections never
 *   pollute newer sessions.
 */
class NegotiationController(
    private val maxQueuedIceCandidates: Int = 256
) {
    enum class SignalingPhase {
        STABLE,
        HAVE_LOCAL_OFFER,
        HAVE_REMOTE_OFFER
    }

    data class BufferedIce(
        val generation: Long,
        val sdpMid: String,
        val sdpMLineIndex: Int,
        val sdp: String
    )

    sealed interface OfferRequestResult {
        data object Ignored : OfferRequestResult
        data object Queued : OfferRequestResult
        data class StartOffer(val generation: Long, val iceRestart: Boolean) : OfferRequestResult
    }

    data class LocalSetResult(
        val accepted: Boolean,
        val emitType: String? = null,
        val sdp: String = "",
        val triggerNextOffer: Boolean = false,
        val nextOfferIceRestart: Boolean = false
    )

    enum class RemoteOfferDisposition {
        IGNORE_STALE,
        DROP_GLARE,
        ROLLBACK_AND_ACCEPT,
        ACCEPT
    }

    enum class RemoteAnswerDisposition {
        IGNORE_STALE,
        IGNORE_WRONG_STATE,
        ACCEPT
    }

    data class RemoteSetResult(
        val accepted: Boolean,
        val createAnswer: Boolean = false,
        val drainedIce: List<BufferedIce> = emptyList(),
        val triggerNextOffer: Boolean = false,
        val nextOfferIceRestart: Boolean = false
    )

    enum class IceDisposition {
        DROP_STALE,
        DROP_GLARE,
        QUEUED,
        ADD_NOW
    }

    data class StateSnapshot(
        val activeGeneration: Long,
        val polite: Boolean,
        val phase: SignalingPhase,
        val makingOffer: Boolean,
        val settingLocalDescription: Boolean,
        val remoteDescriptionSet: Boolean,
        val ignoreOffer: Boolean,
        val pendingRenegotiation: Boolean,
        val queuedIceCount: Int
    )

    private var activeGeneration: Long = 0L
    private var sessionOpen: Boolean = false
    private var polite: Boolean = true
    private var phase: SignalingPhase = SignalingPhase.STABLE
    private var makingOffer: Boolean = false
    private var settingLocalDescription: Boolean = false
    private var remoteDescriptionSet: Boolean = false
    private var ignoreOffer: Boolean = false
    private var pendingRenegotiation: Boolean = false
    private var pendingIceRestart: Boolean = false
    private val iceQueue = ArrayDeque<BufferedIce>()

    @Synchronized
    fun startSession(polite: Boolean): Long {
        activeGeneration += 1L
        sessionOpen = true
        this.polite = polite
        phase = SignalingPhase.STABLE
        makingOffer = false
        settingLocalDescription = false
        remoteDescriptionSet = false
        ignoreOffer = false
        pendingRenegotiation = false
        pendingIceRestart = false
        iceQueue.clear()
        return activeGeneration
    }

    @Synchronized
    fun closeSession(generation: Long? = null): Long {
        if (generation != null && generation != activeGeneration) {
            return activeGeneration
        }
        activeGeneration += 1L
        sessionOpen = false
        phase = SignalingPhase.STABLE
        makingOffer = false
        settingLocalDescription = false
        remoteDescriptionSet = false
        ignoreOffer = false
        pendingRenegotiation = false
        pendingIceRestart = false
        iceQueue.clear()
        return activeGeneration
    }

    @Synchronized
    fun isActiveGeneration(generation: Long): Boolean = sessionOpen && generation == activeGeneration

    @Synchronized
    fun requestLocalOffer(generation: Long, iceRestart: Boolean = false): OfferRequestResult {
        if (!isActiveGeneration(generation)) return OfferRequestResult.Ignored
        if (makingOffer || settingLocalDescription || phase != SignalingPhase.STABLE) {
            pendingRenegotiation = true
            if (iceRestart) pendingIceRestart = true
            return OfferRequestResult.Queued
        }
        makingOffer = true
        return OfferRequestResult.StartOffer(generation, iceRestart)
    }

    @Synchronized
    fun onLocalOfferCreated(generation: Long, success: Boolean): Boolean {
        if (!isActiveGeneration(generation)) return false
        if (!success) {
            makingOffer = false
            settingLocalDescription = false
            return false
        }
        settingLocalDescription = true
        return true
    }

    @Synchronized
    fun onLocalAnswerCreated(generation: Long, success: Boolean): Boolean {
        if (!isActiveGeneration(generation)) return false
        if (!success) {
            settingLocalDescription = false
            return false
        }
        settingLocalDescription = true
        return true
    }

    @Synchronized
    fun onSetLocalSuccess(generation: Long, isOffer: Boolean, finalSdp: String): LocalSetResult {
        if (!isActiveGeneration(generation)) return LocalSetResult(accepted = false)
        settingLocalDescription = false
        return if (isOffer) {
            makingOffer = false
            phase = SignalingPhase.HAVE_LOCAL_OFFER
            LocalSetResult(
                accepted = true,
                emitType = "offer",
                sdp = finalSdp,
                triggerNextOffer = false
            )
        } else {
            phase = SignalingPhase.STABLE
            val triggerNext = pendingRenegotiation
            val nextRestart = pendingIceRestart
            pendingRenegotiation = false
            pendingIceRestart = false
            LocalSetResult(
                accepted = true,
                emitType = "answer",
                sdp = finalSdp,
                triggerNextOffer = triggerNext,
                nextOfferIceRestart = nextRestart
            )
        }
    }

    @Synchronized
    fun onSetLocalFailure(generation: Long, isOffer: Boolean) {
        if (!isActiveGeneration(generation)) return
        settingLocalDescription = false
        if (isOffer) {
            makingOffer = false
        }
    }

    @Synchronized
    fun onRemoteOfferReceived(generation: Long): RemoteOfferDisposition {
        if (!isActiveGeneration(generation)) return RemoteOfferDisposition.IGNORE_STALE
        val offerCollision = makingOffer || settingLocalDescription || phase != SignalingPhase.STABLE
        ignoreOffer = !polite && offerCollision
        if (ignoreOffer) {
            return RemoteOfferDisposition.DROP_GLARE
        }
        return if (offerCollision && polite) {
            makingOffer = false
            settingLocalDescription = false
            RemoteOfferDisposition.ROLLBACK_AND_ACCEPT
        } else {
            RemoteOfferDisposition.ACCEPT
        }
    }

    @Synchronized
    fun onRemoteAnswerReceived(generation: Long): RemoteAnswerDisposition {
        if (!isActiveGeneration(generation)) return RemoteAnswerDisposition.IGNORE_STALE
        if (phase != SignalingPhase.HAVE_LOCAL_OFFER) {
            return RemoteAnswerDisposition.IGNORE_WRONG_STATE
        }
        ignoreOffer = false
        return RemoteAnswerDisposition.ACCEPT
    }

    @Synchronized
    fun onSetRemoteDescriptionSuccess(generation: Long, wasOffer: Boolean): RemoteSetResult {
        if (!isActiveGeneration(generation)) return RemoteSetResult(accepted = false)
        remoteDescriptionSet = true
        val drained = mutableListOf<BufferedIce>()
        while (iceQueue.isNotEmpty()) {
            val item = iceQueue.removeFirst()
            if (item.generation == generation) drained.add(item)
        }
        return if (wasOffer) {
            phase = SignalingPhase.HAVE_REMOTE_OFFER
            RemoteSetResult(
                accepted = true,
                createAnswer = true,
                drainedIce = drained
            )
        } else {
            phase = SignalingPhase.STABLE
            val triggerNext = pendingRenegotiation
            val nextRestart = pendingIceRestart
            pendingRenegotiation = false
            pendingIceRestart = false
            RemoteSetResult(
                accepted = true,
                createAnswer = false,
                drainedIce = drained,
                triggerNextOffer = triggerNext,
                nextOfferIceRestart = nextRestart
            )
        }
    }

    @Synchronized
    fun onRemoteIceCandidateReceived(
        generation: Long,
        sdpMid: String,
        sdpMLineIndex: Int,
        sdp: String
    ): IceDisposition {
        if (!isActiveGeneration(generation)) return IceDisposition.DROP_STALE
        if (ignoreOffer) return IceDisposition.DROP_GLARE
        if (!remoteDescriptionSet) {
            if (iceQueue.size < maxQueuedIceCandidates) {
                iceQueue.addLast(BufferedIce(generation, sdpMid, sdpMLineIndex, sdp))
            }
            return IceDisposition.QUEUED
        }
        return IceDisposition.ADD_NOW
    }

    @Synchronized
    fun snapshot(): StateSnapshot = StateSnapshot(
        activeGeneration = activeGeneration,
        polite = polite,
        phase = phase,
        makingOffer = makingOffer,
        settingLocalDescription = settingLocalDescription,
        remoteDescriptionSet = remoteDescriptionSet,
        ignoreOffer = ignoreOffer,
        pendingRenegotiation = pendingRenegotiation,
        queuedIceCount = iceQueue.size
    )
}
