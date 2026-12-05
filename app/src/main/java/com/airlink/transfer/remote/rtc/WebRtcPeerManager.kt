package com.airlink.transfer.remote.rtc

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import com.airlink.transfer.remote.model.IceTransportMode
import com.airlink.transfer.remote.service.RemoteScreenShareService
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer

/**
 * Manages the Android WebRTC PeerConnection, serialized Perfect Negotiation, generation-scoped ICE queue,
 * encrypted DataChannels ("control" + "file_transfer"), and clean transitions between screen-share,
 * rear/front camera, and one-way audio tracks.
 */
class WebRtcPeerManager(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onIceCandidateGenerated(candidate: IceCandidate)
        fun onLocalDescriptionReady(sdp: SessionDescription)
        fun onIceStateChanged(state: PeerConnection.IceConnectionState, selectedPath: String?)
        fun onControlMessage(text: String)
        fun onFileTextMessage(text: String)
        fun onFileBinaryMessage(bytes: ByteArray)
        fun onRemoteVideoTrack(track: VideoTrack?)
        fun onRemoteAudioTrack(track: AudioTrack?) {}
        fun onDataChannelsReady()
        fun onScreenCaptureStopped()
        fun onCameraSwitched(isFront: Boolean)
        fun onError(message: String)
    }

    private val eglContext get() = WebRtcEglProvider.eglContext
    private val negotiation = NegotiationController()
    private val mediaLock = Any()

    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var currentGeneration: Long = 0L

    private var controlChannel: DataChannel? = null
    private var fileChannel: DataChannel? = null

    private var videoCapturer: VideoCapturer? = null
    private var cameraHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var localVideoSender: RtpSender? = null
    private var activeScreenObserver: CapturerObserver? = null

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var localAudioSender: RtpSender? = null
    private var remoteAudioTrack: AudioTrack? = null

    @Volatile
    private var isFrontCamera = false
    @Volatile
    private var isRemoteAudioMuted = false
    @Volatile
    private var remoteAudioGain: Double = 2.0

    init {
        initFactory()
    }

    private fun initFactory() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        val audioRecordErrorCallback = object : JavaAudioDeviceModule.AudioRecordErrorCallback {
            override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                listener.onError("Microphone init error: ${errorMessage ?: "unknown"}")
            }

            override fun onWebRtcAudioRecordStartError(
                errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                errorMessage: String?
            ) {
                listener.onError("Microphone start blocked/busy: ${errorMessage ?: errorCode?.name ?: "unknown"}")
            }

            override fun onWebRtcAudioRecordError(errorMessage: String?) {
                listener.onError("Microphone recording error: ${errorMessage ?: "unknown"}")
            }
        }
        val audioTrackErrorCallback = object : JavaAudioDeviceModule.AudioTrackErrorCallback {
            override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                listener.onError("Audio playback init error: ${errorMessage ?: "unknown"}")
            }

            override fun onWebRtcAudioTrackStartError(
                errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                errorMessage: String?
            ) {
                listener.onError("Audio playback start error: ${errorMessage ?: errorCode?.name ?: "unknown"}")
            }

            override fun onWebRtcAudioTrackError(errorMessage: String?) {
                listener.onError("Audio playback error: ${errorMessage ?: "unknown"}")
            }
        }
        val audioModule = JavaAudioDeviceModule.builder(context.applicationContext)
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setSampleRate(48000)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(true)
            .setAudioRecordErrorCallback(audioRecordErrorCallback)
            .setAudioTrackErrorCallback(audioTrackErrorCallback)
            .createAudioDeviceModule()

        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglContext))
            .createPeerConnectionFactory()
    }

    fun startPeerConnection(
        iceServers: List<PeerConnection.IceServer>,
        iceTransportMode: IceTransportMode,
        isInitiator: Boolean,
        polite: Boolean = !isInitiator
    ) {
        val forceRelay = (iceTransportMode == IceTransportMode.FORCE_RELAY)
        closePeerConnection()

        val f = factory ?: return
        val generation = negotiation.startSession(polite = polite)
        currentGeneration = generation

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = if (forceRelay) {
                PeerConnection.IceTransportsType.RELAY
            } else {
                PeerConnection.IceTransportsType.ALL
            }
        }

        val pc = f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                if (!negotiation.isActiveGeneration(generation) || state == null) return
                if (state == PeerConnection.IceConnectionState.CONNECTED ||
                    state == PeerConnection.IceConnectionState.COMPLETED
                ) {
                    inspectActiveCandidateType(generation) { path ->
                        if (negotiation.isActiveGeneration(generation)) {
                            listener.onIceStateChanged(state, path)
                        }
                    }
                } else {
                    listener.onIceStateChanged(state, null)
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (!negotiation.isActiveGeneration(generation) || candidate == null) return
                listener.onIceCandidateGenerated(candidate)
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}

            override fun onDataChannel(dc: DataChannel?) {
                if (!negotiation.isActiveGeneration(generation) || dc == null) return
                attachDataChannel(dc, generation)
            }

            override fun onRenegotiationNeeded() {
                if (!negotiation.isActiveGeneration(generation)) return
                requestOfferLocked(generation, iceRestart = false)
            }

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                if (!negotiation.isActiveGeneration(generation)) return
                val track = receiver?.track()
                when (track) {
                    is VideoTrack -> listener.onRemoteVideoTrack(track)
                    is AudioTrack -> {
                        remoteAudioTrack = track
                        val muted = isRemoteAudioMuted
                        runCatching {
                            track.setEnabled(!muted)
                            track.setVolume(if (muted) 0.0 else remoteAudioGain)
                        }
                        listener.onRemoteAudioTrack(track)
                    }
                }
            }
        })

        if (pc == null) {
            negotiation.closeSession(generation)
            listener.onError("Unable to initialize WebRTC PeerConnection.")
            return
        }

        peerConnection = pc

        if (isInitiator) {
            controlChannel = pc.createDataChannel("control", DataChannel.Init().apply { ordered = true })
                ?.also { attachDataChannel(it, generation) }
            fileChannel = pc.createDataChannel("file_transfer", DataChannel.Init().apply { ordered = true })
                ?.also { attachDataChannel(it, generation) }
            requestOfferLocked(generation, iceRestart = false)
        }
    }

    fun createOffer(iceRestart: Boolean = false) {
        val gen = currentGeneration
        if (!negotiation.isActiveGeneration(gen)) return
        requestOfferLocked(gen, iceRestart)
    }

    private fun requestOfferLocked(generation: Long, iceRestart: Boolean) {
        val pc = peerConnection ?: return
        when (val req = negotiation.requestLocalOffer(generation, iceRestart)) {
            is NegotiationController.OfferRequestResult.Ignored,
            is NegotiationController.OfferRequestResult.Queued -> return
            is NegotiationController.OfferRequestResult.StartOffer -> {
                val constraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    if (req.iceRestart) {
                        mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
                    }
                }
                pc.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription?) {
                        if (!negotiation.isActiveGeneration(generation) || sdp == null) {
                            negotiation.onLocalOfferCreated(generation, success = false)
                            return
                        }
                        if (!negotiation.onLocalOfferCreated(generation, success = true)) return

                        pc.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                val res = negotiation.onSetLocalSuccess(
                                    generation = generation,
                                    isOffer = true,
                                    finalSdp = pc.localDescription?.description ?: sdp.description
                                )
                                if (res.accepted) {
                                    val readySdp = pc.localDescription ?: sdp
                                    listener.onLocalDescriptionReady(readySdp)
                                }
                            }

                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(err: String?) {
                                negotiation.onSetLocalFailure(generation, isOffer = true)
                                if (negotiation.isActiveGeneration(generation)) {
                                    listener.onError("setLocalOffer failed: ${err ?: "unknown"}")
                                }
                            }
                        }, sdp)
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(err: String?) {
                        negotiation.onLocalOfferCreated(generation, success = false)
                        if (negotiation.isActiveGeneration(generation)) {
                            listener.onError("createOffer failed: ${err ?: "unknown"}")
                        }
                    }

                    override fun onSetFailure(p0: String?) {}
                }, constraints)
            }
        }
    }

    fun handleRemoteOffer(sdpString: String) {
        val pc = peerConnection ?: return
        val generation = currentGeneration
        if (!negotiation.isActiveGeneration(generation) || sdpString.isBlank()) return

        when (negotiation.onRemoteOfferReceived(generation)) {
            NegotiationController.RemoteOfferDisposition.IGNORE_STALE,
            NegotiationController.RemoteOfferDisposition.DROP_GLARE -> return

            NegotiationController.RemoteOfferDisposition.ROLLBACK_AND_ACCEPT -> {
                val rollback = SessionDescription(SessionDescription.Type.ROLLBACK, "")
                pc.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {
                        if (!negotiation.isActiveGeneration(generation)) return
                        applyRemoteOfferAndAnswer(pc, generation, sdpString)
                    }

                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(err: String?) {
                        if (!negotiation.isActiveGeneration(generation)) return
                        applyRemoteOfferAndAnswer(pc, generation, sdpString)
                    }
                }, rollback)
            }

            NegotiationController.RemoteOfferDisposition.ACCEPT -> {
                applyRemoteOfferAndAnswer(pc, generation, sdpString)
            }
        }
    }

    private fun applyRemoteOfferAndAnswer(pc: PeerConnection, generation: Long, sdpString: String) {
        val remote = SessionDescription(SessionDescription.Type.OFFER, sdpString)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                val remoteRes = negotiation.onSetRemoteDescriptionSuccess(generation, wasOffer = true)
                if (!remoteRes.accepted) return

                remoteRes.drainedIce.forEach { c ->
                    pc.addIceCandidate(IceCandidate(c.sdpMid, c.sdpMLineIndex, c.sdp))
                }

                if (!remoteRes.createAnswer) return
                pc.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(answer: SessionDescription?) {
                        if (!negotiation.isActiveGeneration(generation) || answer == null) {
                            negotiation.onLocalAnswerCreated(generation, success = false)
                            return
                        }
                        if (!negotiation.onLocalAnswerCreated(generation, success = true)) return

                        pc.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                val localRes = negotiation.onSetLocalSuccess(
                                    generation = generation,
                                    isOffer = false,
                                    finalSdp = pc.localDescription?.description ?: answer.description
                                )
                                if (localRes.accepted) {
                                    listener.onLocalDescriptionReady(pc.localDescription ?: answer)
                                    if (localRes.triggerNextOffer) {
                                        requestOfferLocked(generation, localRes.nextOfferIceRestart)
                                    }
                                }
                            }

                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(err: String?) {
                                negotiation.onSetLocalFailure(generation, isOffer = false)
                                if (negotiation.isActiveGeneration(generation)) {
                                    listener.onError("setLocalAnswer failed: ${err ?: "unknown"}")
                                }
                            }
                        }, answer)
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(err: String?) {
                        negotiation.onLocalAnswerCreated(generation, success = false)
                        if (negotiation.isActiveGeneration(generation)) {
                            listener.onError("createAnswer failed: ${err ?: "unknown"}")
                        }
                    }

                    override fun onSetFailure(p0: String?) {}
                }, MediaConstraints())
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(err: String?) {
                if (negotiation.isActiveGeneration(generation)) {
                    listener.onError("setRemoteOffer failed: ${err ?: "unknown"}")
                }
            }
        }, remote)
    }

    fun handleRemoteAnswer(sdpString: String) {
        val pc = peerConnection ?: return
        val generation = currentGeneration
        if (!negotiation.isActiveGeneration(generation) || sdpString.isBlank()) return

        if (negotiation.onRemoteAnswerReceived(generation) != NegotiationController.RemoteAnswerDisposition.ACCEPT) {
            return
        }

        val remote = SessionDescription(SessionDescription.Type.ANSWER, sdpString)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                val res = negotiation.onSetRemoteDescriptionSuccess(generation, wasOffer = false)
                if (!res.accepted) return

                res.drainedIce.forEach { c ->
                    pc.addIceCandidate(IceCandidate(c.sdpMid, c.sdpMLineIndex, c.sdp))
                }

                if (res.triggerNextOffer) {
                    requestOfferLocked(generation, res.nextOfferIceRestart)
                }
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(err: String?) {
                if (negotiation.isActiveGeneration(generation)) {
                    listener.onError("setRemoteAnswer failed: ${err ?: "unknown"}")
                }
            }
        }, remote)
    }

    fun addIceCandidate(sdpMid: String, sdpMLineIndex: Int, sdp: String) {
        val pc = peerConnection ?: return
        val generation = currentGeneration
        when (negotiation.onRemoteIceCandidateReceived(generation, sdpMid, sdpMLineIndex, sdp)) {
            NegotiationController.IceDisposition.DROP_STALE,
            NegotiationController.IceDisposition.DROP_GLARE,
            NegotiationController.IceDisposition.QUEUED -> return
            NegotiationController.IceDisposition.ADD_NOW -> {
                pc.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, sdp))
            }
        }
    }

    fun sendControlText(text: String): Boolean {
        val dc = controlChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    fun sendFileText(text: String): Boolean {
        val dc = fileChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    fun sendFileBinary(bytes: ByteArray): Boolean {
        val dc = fileChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
    }

    fun fileChannelBufferedAmount(): Long = fileChannel?.bufferedAmount() ?: 0L

    /**
     * Attaches the PeerConnection video track to RemoteScreenShareService's single existing VirtualDisplay.
     * Never calls MediaProjection.createVirtualDisplay() here.
     */
    fun startScreenShareFromProjection(@Suppress("UNUSED_PARAMETER") projection: android.media.projection.MediaProjection? = null): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false

        synchronized(mediaLock) {
            if (!RemoteScreenShareService.isCaptureReady()) {
                return false
            }

            detachVideoResourcesLocked(endRemoteScreenView = false)
            detachAudioResourcesLocked()

            val source = f.createVideoSource(true)
            val observer = source.capturerObserver
            if (!RemoteScreenShareService.attachSubscriber(observer)) {
                runCatching { source.dispose() }
                return false
            }

            val track = f.createVideoTrack("airlink_screen", source)
            track.setEnabled(true)

            videoSource = source
            activeScreenObserver = observer
            localVideoTrack = track

            localVideoSender = pc.addTrack(track, listOf("airlink_stream"))
            applyMaxBitrate(localVideoSender, 1_600_000)
        }

        requestOfferLocked(currentGeneration, iceRestart = false)
        return true
    }

    fun startScreenShareTrack(@Suppress("UNUSED_PARAMETER") mediaProjectionData: Intent) {
        // Legacy entrypoint kept no-op unless RemoteScreenShareService has already been started cleanly via Activity consent.
        if (RemoteScreenShareService.isCaptureReady()) {
            startScreenShareFromProjection(RemoteScreenShareService.activeProjection)
        } else {
            listener.onError("Screen capture service must start in foreground after user consent.")
        }
    }

    fun updateScreenResolutionOrBitrate(maxWidth: Int, fps: Int, maxBitrateBps: Int) {
        val preset = when {
            maxWidth <= 500 -> "low"
            maxWidth >= 1000 -> "high"
            else -> "balanced"
        }
        RemoteScreenShareService.setQualityPreset(preset)
        val (w, h) = RemoteScreenShareService.currentDimensions()
        synchronized(mediaLock) {
            if (activeScreenObserver != null) {
                videoSource?.adaptOutputFormat(w, h, fps)
            }
            applyMaxBitrate(localVideoSender, maxBitrateBps)
        }
    }

    fun stopScreenShareTrack(endRemoteView: Boolean = true) {
        val hadScreen = synchronized(mediaLock) {
            val active = activeScreenObserver != null
            detachVideoResourcesLocked(endRemoteScreenView = endRemoteView)
            active
        }
        if (hadScreen) {
            requestOfferLocked(currentGeneration, iceRestart = false)
        }
        listener.onScreenCaptureStopped()
    }

    fun startCameraTrack(
        front: Boolean,
        width: Int = 1280,
        height: Int = 720,
        fps: Int = 24,
        includeAudio: Boolean = false
    ): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false

        synchronized(mediaLock) {
            detachVideoResourcesLocked(endRemoteScreenView = true)
            detachAudioResourcesLocked()

            val capturer = createCameraCapturer(front) ?: run {
                listener.onError("No matching camera available on this device.")
                return false
            }
            isFrontCamera = front

            val helper = SurfaceTextureHelper.create("AirLinkCameraCapture", eglContext)
            val source = f.createVideoSource(false)
            try {
                capturer.initialize(helper, context.applicationContext, source.capturerObserver)
                capturer.startCapture(width, height, fps)
            } catch (ex: Exception) {
                runCatching { capturer.stopCapture() }
                runCatching { capturer.dispose() }
                runCatching { source.dispose() }
                runCatching { helper.dispose() }
                listener.onError("Camera unavailable or already in use by another app (${ex.message ?: "hardware busy"}).")
                return false
            }

            val track = f.createVideoTrack("airlink_cam", source)
            track.setEnabled(true)

            cameraHelper = helper
            videoCapturer = capturer
            videoSource = source
            localVideoTrack = track

            localVideoSender = pc.addTrack(track, listOf("airlink_stream"))
            applyMaxBitrate(localVideoSender, 1_200_000)

            if (includeAudio) {
                attachCleanAudioTrackLocked(pc, f, "airlink_stream")
            }
        }

        requestOfferLocked(currentGeneration, iceRestart = false)
        return true
    }

    fun startAudioOnlyTrack(): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false

        try {
            synchronized(mediaLock) {
                detachVideoResourcesLocked(endRemoteScreenView = true)
                detachAudioResourcesLocked()
                attachCleanAudioTrackLocked(pc, f, "airlink_audio_only")
            }
        } catch (ex: Exception) {
            synchronized(mediaLock) { detachAudioResourcesLocked() }
            listener.onError("Unable to open microphone audio track (${ex.message ?: "microphone busy"}).")
            return false
        }

        requestOfferLocked(currentGeneration, iceRestart = false)
        return true
    }

    fun setRemoteAudioMuted(muted: Boolean) {
        isRemoteAudioMuted = muted
        runCatching {
            remoteAudioTrack?.setEnabled(!muted)
            remoteAudioTrack?.setVolume(if (muted) 0.0 else remoteAudioGain)
        }
    }

    fun setRemoteAudioGain(gain: Float) {
        val clamped = gain.toDouble().coerceIn(0.5, 4.0)
        remoteAudioGain = clamped
        if (!isRemoteAudioMuted) {
            runCatching { remoteAudioTrack?.setVolume(clamped) }
        }
    }

    fun stopAudioTrackOnly() {
        val removed = synchronized(mediaLock) {
            val hadAudio = localAudioSender != null || localAudioTrack != null || audioSource != null
            detachAudioResourcesLocked()
            hadAudio
        }
        if (removed) {
            requestOfferLocked(currentGeneration, iceRestart = false)
        }
    }

    fun setAudioEnabled(enabled: Boolean): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false

        val needsRenegotiate = synchronized(mediaLock) {
            if (enabled) {
                if (localAudioTrack == null || localAudioSender == null) {
                    detachAudioResourcesLocked()
                    attachCleanAudioTrackLocked(pc, f, "airlink_stream")
                    true
                } else {
                    localAudioTrack?.setEnabled(true)
                    false
                }
            } else {
                val hadAudio = localAudioSender != null || localAudioTrack != null || audioSource != null
                detachAudioResourcesLocked()
                hadAudio
            }
        }
        if (needsRenegotiate) {
            requestOfferLocked(currentGeneration, iceRestart = false)
        }
        return true
    }

    private fun attachCleanAudioTrackLocked(pc: PeerConnection, f: PeerConnectionFactory, streamId: String) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        val aSource = f.createAudioSource(constraints)
        val aTrack = f.createAudioTrack("airlink_audio", aSource)
        aTrack.setEnabled(true)
        audioSource = aSource
        localAudioTrack = aTrack
        localAudioSender = pc.addTrack(aTrack, listOf(streamId))
        applyMaxBitrate(localAudioSender, 64_000)
    }

    fun switchCamera() {
        val cam = videoCapturer as? CameraVideoCapturer ?: return
        cam.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                this@WebRtcPeerManager.isFrontCamera = isFrontCamera
                listener.onCameraSwitched(isFrontCamera)
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                listener.onError("Camera switch failed: ${errorDescription ?: "unknown"}")
            }
        })
    }

    fun updateCameraQuality(width: Int, height: Int, fps: Int, maxBitrateBps: Int) {
        synchronized(mediaLock) {
            videoCapturer?.changeCaptureFormat(width, height, fps)
            applyMaxBitrate(localVideoSender, maxBitrateBps)
        }
    }

    fun stopCameraTrack() {
        val changed = synchronized(mediaLock) {
            val hadVideo = videoCapturer != null || localVideoTrack != null || activeScreenObserver != null
            val hadAudio = localAudioTrack != null || localAudioSender != null
            detachVideoResourcesLocked(endRemoteScreenView = false)
            detachAudioResourcesLocked()
            hadVideo || hadAudio
        }
        if (changed) {
            requestOfferLocked(currentGeneration, iceRestart = false)
        }
    }

    private fun detachVideoResourcesLocked(endRemoteScreenView: Boolean) {
        localVideoSender?.let { sender ->
            runCatching { sender.setTrack(null, false) }
            runCatching { peerConnection?.removeTrack(sender) }
        }
        localVideoSender = null

        activeScreenObserver?.let { obs ->
            runCatching { RemoteScreenShareService.detachSubscriber(obs, endRemoteView = endRemoteScreenView) }
        }
        activeScreenObserver = null

        videoCapturer?.let { cap ->
            runCatching { cap.stopCapture() }
            runCatching { cap.dispose() }
        }
        videoCapturer = null

        runCatching { localVideoTrack?.dispose() }
        localVideoTrack = null

        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { cameraHelper?.dispose() }
        cameraHelper = null
    }

    private fun detachAudioResourcesLocked() {
        localAudioSender?.let { sender ->
            runCatching { sender.setTrack(null, false) }
            runCatching { peerConnection?.removeTrack(sender) }
        }
        localAudioSender = null

        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null

        runCatching { audioSource?.dispose() }
        audioSource = null
    }

    private fun createCameraCapturer(preferFront: Boolean): CameraVideoCapturer? {
        val enumerator = if (Camera2Enumerator.isSupported(context)) {
            Camera2Enumerator(context)
        } else {
            Camera1Enumerator(false)
        }
        for (name in enumerator.deviceNames) {
            if (preferFront && enumerator.isFrontFacing(name)) {
                return enumerator.createCapturer(name, null)
            }
            if (!preferFront && enumerator.isBackFacing(name)) {
                return enumerator.createCapturer(name, null)
            }
        }
        return enumerator.deviceNames.firstOrNull()?.let { enumerator.createCapturer(it, null) }
    }

    private fun applyMaxBitrate(sender: RtpSender?, maxBitrateBps: Int) {
        val s = sender ?: return
        val params = s.parameters ?: return
        params.encodings.forEach { enc: RtpParameters.Encoding ->
            enc.maxBitrateBps = maxBitrateBps
        }
        s.parameters = params
    }

    private fun attachDataChannel(channel: DataChannel, generation: Long) {
        if (channel.label() == "control") controlChannel = channel
        if (channel.label() == "file_transfer") fileChannel = channel

        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (!negotiation.isActiveGeneration(generation)) return
                if (controlChannel?.state() == DataChannel.State.OPEN) {
                    listener.onDataChannelsReady()
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!negotiation.isActiveGeneration(generation)) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                if (channel.label() == "control") {
                    listener.onControlMessage(String(bytes, Charsets.UTF_8))
                } else if (channel.label() == "file_transfer") {
                    if (buffer.binary) {
                        listener.onFileBinaryMessage(bytes)
                    } else {
                        listener.onFileTextMessage(String(bytes, Charsets.UTF_8))
                    }
                }
            }
        })
    }

    private fun inspectActiveCandidateType(generation: Long, onDetected: (String) -> Unit) {
        val pc = peerConnection ?: return
        pc.getStats { report ->
            if (!negotiation.isActiveGeneration(generation)) return@getStats
            var selectedPairId: String? = null
            for (stat in report.statsMap.values) {
                if (stat.type == "transport") {
                    selectedPairId = stat.members["selectedCandidatePairId"] as? String
                }
            }
            val selectedPair = selectedPairId?.let { report.statsMap[it] }
                ?: report.statsMap.values.firstOrNull {
                    it.type == "candidate-pair" && it.members["nominated"] == true
                }
            val localId = selectedPair?.members?.get("localCandidateId") as? String
            val remoteId = selectedPair?.members?.get("remoteCandidateId") as? String
            val localType = localId?.let { report.statsMap[it]?.members?.get("candidateType") as? String }
            val remoteType = remoteId?.let { report.statsMap[it]?.members?.get("candidateType") as? String }
            val label = when {
                localType == "relay" || remoteType == "relay" -> "relay (TURN)"
                localType != null -> "$localType / ${remoteType ?: "p2p"}"
                else -> "direct"
            }
            onDetected(label)
        }
    }

    fun closePeerConnection() {
        val oldGen = currentGeneration
        currentGeneration = negotiation.closeSession(oldGen)

        synchronized(mediaLock) {
            detachVideoResourcesLocked(endRemoteScreenView = false)
            detachAudioResourcesLocked()
        }
        remoteAudioTrack = null
        listener.onRemoteAudioTrack(null)

        runCatching { controlChannel?.unregisterObserver() }
        runCatching { fileChannel?.unregisterObserver() }
        runCatching { controlChannel?.close() }
        runCatching { fileChannel?.close() }
        controlChannel = null
        fileChannel = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
    }

    fun release() {
        closePeerConnection()
        runCatching { factory?.dispose() }
        factory = null
    }
}
