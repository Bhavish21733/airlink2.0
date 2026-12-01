package com.airlink.transfer.remote.rtc

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.airlink.transfer.remote.model.IceTransportMode
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer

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
        fun onDataChannelsReady()
        fun onScreenCaptureStopped()
        fun onCameraSwitched(isFront: Boolean)
        fun onError(message: String)
    }

    val eglBase: EglBase = EglBase.create()
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var controlChannel: DataChannel? = null
    private var fileChannel: DataChannel? = null

    // Screen sharing pipeline
    private var screenCapturer: VideoCapturer? = null
    private var screenTextureHelper: SurfaceTextureHelper? = null
    private var screenVideoSource: VideoSource? = null
    private var screenVideoTrack: VideoTrack? = null
    private var screenVideoSender: RtpSender? = null

    // Authorized Camera & optional Audio pipeline
    private var cameraCapturer: CameraVideoCapturer? = null
    private var cameraTextureHelper: SurfaceTextureHelper? = null
    private var cameraVideoSource: VideoSource? = null
    private var cameraVideoTrack: VideoTrack? = null
    private var cameraVideoSender: RtpSender? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var audioSender: RtpSender? = null

    private val pendingIceLock = Any()
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    @Volatile private var hasRemoteDescription = false
    @Volatile private var suppressRenegotiation = false

    init {
        initFactory()
    }

    private fun initFactory() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun startPeerConnection(
        iceServers: List<PeerConnection.IceServer>,
        iceTransportMode: IceTransportMode,
        isInitiator: Boolean
    ) {
        closePeerConnection()
        val f = factory ?: return

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = when (iceTransportMode) {
                IceTransportMode.AUTO_ALL -> PeerConnection.IceTransportsType.ALL
                IceTransportMode.FORCE_RELAY -> PeerConnection.IceTransportsType.RELAY
            }
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                val s = state ?: return
                if (s == PeerConnection.IceConnectionState.CONNECTED ||
                    s == PeerConnection.IceConnectionState.COMPLETED
                ) {
                    inspectActiveCandidateType { path ->
                        listener.onIceStateChanged(s, path)
                    }
                } else {
                    listener.onIceStateChanged(s, null)
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) listener.onIceCandidateGenerated(candidate)
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}

            override fun onDataChannel(dc: DataChannel?) {
                if (dc != null) attachDataChannel(dc)
            }

            override fun onRenegotiationNeeded() {
                if (suppressRenegotiation) return
                val activePc = peerConnection ?: return
                if (activePc.remoteDescription != null &&
                    activePc.signalingState() == PeerConnection.SignalingState.STABLE
                ) {
                    createOffer(iceRestart = false)
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                when (val track = receiver?.track()) {
                    is VideoTrack -> listener.onRemoteVideoTrack(track)
                    is AudioTrack -> track.setEnabled(true)
                }
            }
        }) ?: run {
            listener.onError("Failed to create WebRTC PeerConnection.")
            return
        }

        peerConnection = pc

        if (isInitiator) {
            val init = DataChannel.Init().apply { ordered = true }
            attachDataChannel(pc.createDataChannel("control", init))
            attachDataChannel(pc.createDataChannel("file_transfer", init))
            createOffer(iceRestart = false)
        }
    }

    fun createOffer(iceRestart: Boolean = false) {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            if (iceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp == null) return
                pc.setLocalDescription(simpleSdpObserver("setLocalOffer"), sdp)
                listener.onLocalDescriptionReady(sdp)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                listener.onError("Create offer failed: $error")
            }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    fun handleRemoteOffer(sdpString: String) {
        val pc = peerConnection ?: return
        val offer = SessionDescription(SessionDescription.Type.OFFER, sdpString)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {
                drainPendingIceCandidates()
                pc.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(answer: SessionDescription?) {
                        if (answer == null) return
                        pc.setLocalDescription(simpleSdpObserver("setLocalAnswer"), answer)
                        listener.onLocalDescriptionReady(answer)
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String?) {
                        listener.onError("Create answer failed: $error")
                    }
                    override fun onSetFailure(error: String?) {}
                }, MediaConstraints())
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {
                listener.onError("Set remote offer failed: $error")
            }
        }, offer)
    }

    fun handleRemoteAnswer(sdpString: String) {
        val pc = peerConnection ?: return
        val answer = SessionDescription(SessionDescription.Type.ANSWER, sdpString)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {
                drainPendingIceCandidates()
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {
                listener.onError("setRemoteAnswer set failed: $error")
            }
        }, answer)
    }

    fun addIceCandidate(sdpMid: String, sdpMLineIndex: Int, sdp: String) {
        val cand = IceCandidate(sdpMid, sdpMLineIndex, sdp)
        synchronized(pendingIceLock) {
            if (!hasRemoteDescription || peerConnection == null) {
                pendingIceCandidates.add(cand)
                return
            }
        }
        peerConnection?.addIceCandidate(cand)
    }

    private fun drainPendingIceCandidates() {
        val drained: List<IceCandidate>
        synchronized(pendingIceLock) {
            hasRemoteDescription = true
            drained = pendingIceCandidates.toList()
            pendingIceCandidates.clear()
        }
        drained.forEach { peerConnection?.addIceCandidate(it) }
    }

    fun sendControlText(text: String): Boolean {
        val ch = controlChannel ?: return false
        if (ch.state() != DataChannel.State.OPEN) return false
        return ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }

    fun sendFileText(text: String): Boolean {
        val ch = fileChannel ?: return false
        if (ch.state() != DataChannel.State.OPEN) return false
        return ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }

    fun sendFileBinary(bytes: ByteArray): Boolean {
        val ch = fileChannel ?: return false
        if (ch.state() != DataChannel.State.OPEN) return false
        return ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
    }

    fun fileChannelBufferedAmount(): Long = fileChannel?.bufferedAmount() ?: 0L

    fun startScreenShareFromProjection(projection: MediaProjection) {
        val pc = peerConnection ?: return
        val f = factory ?: return
        suppressRenegotiation = true
        try {
            stopCameraTrack()
            stopScreenShareTrack()

            val capturer = ReusableProjectionCapturer(context, projection)
            screenCapturer = capturer

            val helper = SurfaceTextureHelper.create("AirLinkRemoteScreen", eglBase.eglBaseContext)
            screenTextureHelper = helper

            val source = f.createVideoSource(true)
            screenVideoSource = source
            capturer.initialize(helper, context, source.capturerObserver)

            val (w, h) = computeScreenDimensions()
            capturer.startCapture(w, h, 15)

            val track = f.createVideoTrack("airlink_remote_screen", source)
            screenVideoTrack = track
            screenVideoSender = pc.addTrack(track, listOf("airlink_screen_stream"))
            applyMaxBitrate(screenVideoSender, 1_500_000)

            createOffer(iceRestart = false)
        } finally {
            suppressRenegotiation = false
        }
    }

    fun startScreenShareTrack(mediaProjectionData: Intent) {
        val pc = peerConnection ?: return
        val f = factory ?: return
        suppressRenegotiation = true
        try {
            stopCameraTrack()
            stopScreenShareTrack()

            val capturer = ScreenCapturerAndroid(
                mediaProjectionData,
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopScreenShareTrack()
                        listener.onScreenCaptureStopped()
                    }
                }
            )
            screenCapturer = capturer

            val helper = SurfaceTextureHelper.create("AirLinkRemoteScreen", eglBase.eglBaseContext)
            screenTextureHelper = helper

            val source = f.createVideoSource(true)
            screenVideoSource = source
            capturer.initialize(helper, context, source.capturerObserver)

            val (w, h) = computeScreenDimensions()
            capturer.startCapture(w, h, 15)

            val track = f.createVideoTrack("airlink_remote_screen", source)
            screenVideoTrack = track
            screenVideoSender = pc.addTrack(track, listOf("airlink_screen_stream"))
            applyMaxBitrate(screenVideoSender, 1_500_000)

            createOffer(iceRestart = false)
        } finally {
            suppressRenegotiation = false
        }
    }

    fun updateScreenResolutionOrBitrate(maxWidth: Int, fps: Int, maxBitrateBps: Int) {
        val (w, h) = computeScreenDimensions(maxWidth)
        runCatching { screenCapturer?.changeCaptureFormat(w, h, fps) }
        applyMaxBitrate(screenVideoSender, maxBitrateBps)
    }

    fun stopScreenShareTrack() {
        runCatching { screenVideoSender?.let { peerConnection?.removeTrack(it) } }
        screenVideoSender = null
        runCatching { screenCapturer?.stopCapture() }
        runCatching { screenCapturer?.dispose() }
        screenCapturer = null
        runCatching { screenTextureHelper?.dispose() }
        screenTextureHelper = null
        runCatching { screenVideoTrack?.dispose() }
        screenVideoTrack = null
        runCatching { screenVideoSource?.dispose() }
        screenVideoSource = null
    }

    fun startCameraTrack(
        frontFacing: Boolean,
        width: Int,
        height: Int,
        fps: Int,
        includeAudio: Boolean
    ): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false
        suppressRenegotiation = true
        try {
            stopScreenShareTrack()
            stopCameraTrack()

            val enumerator = Camera2Enumerator(context)
            val capturer = createCameraCapturer(enumerator, frontFacing) ?: run {
                listener.onError("No matching camera hardware found.")
                return false
            }
            cameraCapturer = capturer

            val helper = SurfaceTextureHelper.create("AirLinkRemoteCamera", eglBase.eglBaseContext)
            cameraTextureHelper = helper

            val source = f.createVideoSource(false)
            cameraVideoSource = source
            capturer.initialize(helper, context, source.capturerObserver)
            capturer.startCapture(width, height, fps)

            val track = f.createVideoTrack("airlink_remote_camera", source)
            cameraVideoTrack = track
            cameraVideoSender = pc.addTrack(track, listOf("airlink_camera_stream"))
            applyMaxBitrate(cameraVideoSender, 1_200_000)

            if (includeAudio &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                attachCleanAudioTrack(pc, f, "airlink_camera_stream")
            }

            createOffer(iceRestart = false)
            return true
        } finally {
            suppressRenegotiation = false
        }
    }

    fun startAudioOnlyTrack(): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            listener.onError("RECORD_AUDIO permission not granted on child phone.")
            return false
        }
        suppressRenegotiation = true
        try {
            stopAudioTrackOnly()
            attachCleanAudioTrack(pc, f, "airlink_audio_stream")
            createOffer(iceRestart = false)
            return true
        } finally {
            suppressRenegotiation = false
        }
    }

    fun stopAudioTrackOnly() {
        runCatching { audioSender?.let { peerConnection?.removeTrack(it) } }
        audioSender = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
    }

    fun setAudioEnabled(enabled: Boolean): Boolean {
        val pc = peerConnection ?: return false
        val f = factory ?: return false
        suppressRenegotiation = true
        try {
            if (enabled) {
                if (audioTrack != null) {
                    audioTrack?.setEnabled(true)
                    return true
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) return false
                attachCleanAudioTrack(pc, f, "airlink_camera_stream")
                createOffer(iceRestart = false)
                return true
            } else {
                stopAudioTrackOnly()
                createOffer(iceRestart = false)
                return true
            }
        } finally {
            suppressRenegotiation = false
        }
    }

    private fun attachCleanAudioTrack(pc: PeerConnection, f: PeerConnectionFactory, streamId: String) {
        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        val aSource = f.createAudioSource(audioConstraints)
        audioSource = aSource
        val aTrack = f.createAudioTrack("airlink_remote_audio", aSource)
        audioTrack = aTrack
        audioSender = pc.addTrack(aTrack, listOf(streamId))
    }

    fun switchCamera() {
        cameraCapturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                listener.onCameraSwitched(isFrontCamera)
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                listener.onError("Camera switch failed: ${errorDescription ?: "unknown"}")
            }
        })
    }

    fun updateCameraQuality(width: Int, height: Int, fps: Int, maxBitrateBps: Int) {
        runCatching { cameraCapturer?.changeCaptureFormat(width, height, fps) }
        applyMaxBitrate(cameraVideoSender, maxBitrateBps)
    }

    fun stopCameraTrack() {
        runCatching { cameraVideoSender?.let { peerConnection?.removeTrack(it) } }
        cameraVideoSender = null
        runCatching { audioSender?.let { peerConnection?.removeTrack(it) } }
        audioSender = null
        runCatching { cameraCapturer?.stopCapture() }
        runCatching { cameraCapturer?.dispose() }
        cameraCapturer = null
        runCatching { cameraTextureHelper?.dispose() }
        cameraTextureHelper = null
        runCatching { cameraVideoTrack?.dispose() }
        cameraVideoTrack = null
        runCatching { cameraVideoSource?.dispose() }
        cameraVideoSource = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
    }

    private fun createCameraCapturer(
        enumerator: CameraEnumerator,
        preferFront: Boolean
    ): CameraVideoCapturer? {
        val names = enumerator.deviceNames
        for (name in names) {
            if (enumerator.isFrontFacing(name) == preferFront) {
                val capturer = enumerator.createCapturer(name, null)
                if (capturer != null) return capturer
            }
        }
        for (name in names) {
            val capturer = enumerator.createCapturer(name, null)
            if (capturer != null) return capturer
        }
        return null
    }

    private fun applyMaxBitrate(sender: RtpSender?, maxBitrateBps: Int) {
        val s = sender ?: return
        runCatching {
            val params = s.parameters
            params.encodings.forEach { enc -> enc.maxBitrateBps = maxBitrateBps }
            s.parameters = params
        }
    }

    private fun computeScreenDimensions(targetMaxEdge: Int = 720): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val rawW: Int
        val rawH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            rawW = b.width()
            rawH = b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            rawW = dm.widthPixels
            rawH = dm.heightPixels
        }
        val minEdge = minOf(rawW, rawH).coerceAtLeast(320)
        return if (minEdge > targetMaxEdge) {
            val scale = targetMaxEdge.toFloat() / minEdge.toFloat()
            val w = (rawW * scale).toInt().coerceAtLeast(320)
            val h = (rawH * scale).toInt().coerceAtLeast(320)
            w to h
        } else {
            rawW.coerceAtLeast(320) to rawH.coerceAtLeast(320)
        }
    }

    private fun attachDataChannel(channel: DataChannel) {
        when (channel.label()) {
            "control" -> controlChannel = channel
            "file_transfer" -> fileChannel = channel
        }
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (controlChannel?.state() == DataChannel.State.OPEN &&
                    fileChannel?.state() == DataChannel.State.OPEN
                ) {
                    listener.onDataChannelsReady()
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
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

    private fun inspectActiveCandidateType(onDetected: (String) -> Unit) {
        val pc = peerConnection ?: return
        pc.getStats { report ->
            var selectedPairCandidateId: String? = null
            for (stat in report.statsMap.values) {
                if (stat.type == "transport") {
                    val pairId = stat.members["selectedCandidatePairId"]?.toString()
                    if (!pairId.isNullOrBlank()) {
                        selectedPairCandidateId = pairId
                        break
                    }
                }
            }
            val pairStat = selectedPairCandidateId?.let { report.statsMap[it] }
                ?: report.statsMap.values.firstOrNull {
                    it.type == "candidate-pair" && it.members["nominated"] == true
                }
            val localCandId = pairStat?.members?.get("localCandidateId")?.toString()
            val remoteCandId = pairStat?.members?.get("remoteCandidateId")?.toString()
            val localType = localCandId?.let { report.statsMap[it]?.members?.get("candidateType")?.toString() }
            val remoteType = remoteCandId?.let { report.statsMap[it]?.members?.get("candidateType")?.toString() }

            val summary = when {
                localType == "relay" || remoteType == "relay" -> "relay (TURN)"
                !localType.isNullOrBlank() -> "$localType / ${remoteType ?: "p2p"}"
                else -> "p2p"
            }
            onDetected(summary)
        }
    }

    private fun simpleSdpObserver(tag: String) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {
            listener.onError("$tag create failed: $error")
        }
        override fun onSetFailure(error: String?) {
            listener.onError("$tag set failed: $error")
        }
    }

    fun closePeerConnection() {
        synchronized(pendingIceLock) {
            hasRemoteDescription = false
            pendingIceCandidates.clear()
        }
        stopScreenShareTrack()
        stopCameraTrack()
        runCatching { controlChannel?.close(); controlChannel?.dispose() }
        runCatching { fileChannel?.close(); fileChannel?.dispose() }
        controlChannel = null
        fileChannel = null
        runCatching { peerConnection?.close(); peerConnection?.dispose() }
        peerConnection = null
    }

    fun release() {
        closePeerConnection()
        runCatching { factory?.dispose() }
        factory = null
        runCatching { eglBase.release() }
    }

    private class ReusableProjectionCapturer(
        private val context: Context,
        private val projection: MediaProjection
    ) : VideoCapturer {
        private var helper: SurfaceTextureHelper? = null
        private var observer: CapturerObserver? = null
        private var virtualDisplay: VirtualDisplay? = null
        private var surface: Surface? = null
        private val densityDpi: Int = context.resources.displayMetrics.densityDpi

        override fun initialize(
            surfaceTextureHelper: SurfaceTextureHelper?,
            applicationContext: Context?,
            capturerObserver: CapturerObserver?
        ) {
            helper = surfaceTextureHelper
            observer = capturerObserver
        }

        override fun startCapture(width: Int, height: Int, framerate: Int) {
            val h = helper ?: return
            val obs = observer ?: return
            h.setTextureSize(width.coerceAtLeast(320), height.coerceAtLeast(320))
            val surf = Surface(h.surfaceTexture)
            surface = surf
            virtualDisplay = projection.createVirtualDisplay(
                "AirLinkRemoteScreen",
                width.coerceAtLeast(320),
                height.coerceAtLeast(320),
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surf,
                null,
                h.handler
            )
            h.startListening(object : VideoSink {
                override fun onFrame(frame: VideoFrame?) {
                    if (frame != null) obs.onFrameCaptured(frame)
                }
            })
            obs.onCapturerStarted(true)
        }

        override fun stopCapture() {
            runCatching { helper?.stopListening() }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { surface?.release() }
            surface = null
            runCatching { observer?.onCapturerStopped() }
        }

        override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
            val h = helper ?: return
            val w = width.coerceAtLeast(320)
            val ht = height.coerceAtLeast(320)
            h.setTextureSize(w, ht)
            runCatching { virtualDisplay?.resize(w, ht, densityDpi) }
        }

        override fun dispose() {
            stopCapture()
        }

        override fun isScreencast(): Boolean = true
    }
}
