package com.airlink.transfer.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.rtc.CameraTorchHelper
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local Wi-Fi Foreground Camera + Microphone service using Android Camera2 and AudioRecord.
 * Streams live JPEG frames into [CameraStreamHub] for MJPEG/Snapshot viewing and 16kHz PCM audio
 * for live listening on the PC Browser or Android Parent controller.
 */
class LocalCameraService : Service() {

    private var handlerThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null

    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var audioThread: Thread? = null
    private val audioRunning = AtomicBoolean(false)

    @Volatile
    private var currentFront: Boolean = false

    @Volatile
    private var currentAudio: Boolean = false

    @Volatile
    private var currentTorch: Boolean = false

    @Volatile
    private var currentMicOnly: Boolean = false

    @Volatile
    private var sensorOrientation: Int = 90

    @Volatile
    private var lastFrameAtMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_MIC_ONLY -> {
                if (!hasMicPermission()) {
                    ServerState.setLocalCamera(
                        active = false,
                        front = false,
                        audio = false,
                        torch = false,
                        error = "Grant Microphone permission inside AirLink first.",
                        micOnly = false
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                closeCameraHardwareOnly()
                currentMicOnly = true
                currentAudio = true
                currentFront = false
                currentTorch = false
                if (!ensureForegroundStarted(withAudio = true, withCamera = false)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startAudioCapture()
                publishCameraState()
                return START_NOT_STICKY
            }
            ACTION_SWITCH -> {
                currentMicOnly = false
                currentFront = !currentFront
                if (currentFront) currentTorch = false
                if (ensureForegroundStarted(withAudio = currentAudio, withCamera = true)) {
                    openCameraHardware(currentFront)
                }
                return START_NOT_STICKY
            }
            ACTION_TORCH -> {
                val desired = if (intent.hasExtra(EXTRA_TORCH)) {
                    intent.getBooleanExtra(EXTRA_TORCH, false)
                } else {
                    !currentTorch
                }
                currentTorch = if (currentFront) false else desired
                applyTorchOnActiveSession()
                publishCameraState()
                return START_NOT_STICKY
            }
            ACTION_AUDIO -> {
                val desired = if (intent.hasExtra(EXTRA_AUDIO)) {
                    intent.getBooleanExtra(EXTRA_AUDIO, true)
                } else {
                    !currentAudio
                }
                updateAudioState(desired)
                return START_NOT_STICKY
            }
        }

        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCam) {
            ServerState.setLocalCamera(
                active = false,
                front = false,
                audio = false,
                torch = false,
                error = "Grant Camera permission inside AirLink first."
            )
            stopSelf()
            return START_NOT_STICKY
        }

        currentMicOnly = false
        currentFront = intent?.getBooleanExtra(EXTRA_FRONT, false) ?: false
        val wantsAudio = intent?.getBooleanExtra(EXTRA_AUDIO, false) ?: false
        currentTorch = if (currentFront) false else (intent?.getBooleanExtra(EXTRA_TORCH, false) ?: false)
        currentAudio = wantsAudio && hasMicPermission()

        if (!ensureForegroundStarted(withAudio = currentAudio, withCamera = true)) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureHandlerThread()
        openCameraHardware(currentFront)
        if (currentAudio) {
            startAudioCapture()
        } else {
            stopAudioCapture()
        }
        return START_NOT_STICKY
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    // Validated across all 4 variant merged manifests by CI gate; avoids AGP 8.13.2 Lint bug #336738732 in play flavor.
    @SuppressLint("ForegroundServiceType")
    private fun ensureForegroundStarted(withAudio: Boolean, withCamera: Boolean = true): Boolean {
        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var type = if (withCamera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
                if ((withAudio || !withCamera) && hasMicPermission()) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (type == 0) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                startForeground(NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (sec: SecurityException) {
            ServerState.setLocalCamera(
                active = false,
                front = currentFront,
                audio = false,
                torch = false,
                error = "Camera permission required or Android blocked camera service from background; open AirLink on child phone.",
                micOnly = false
            )
            false
        }
    }

    private fun ensureHandlerThread() {
        if (handlerThread == null) {
            val thread = HandlerThread("AirLinkLocalCam").apply { start() }
            handlerThread = thread
            bgHandler = Handler(thread.looper)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraHardware(front: Boolean) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        closeCameraHardwareOnly()
        ensureHandlerThread()

        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val camId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: manager.cameraIdList.firstOrNull()

        if (camId == null) {
            ServerState.setLocalCamera(
                active = false,
                front = front,
                audio = currentAudio,
                torch = false,
                error = "No camera hardware found on device."
            )
            stopSelf()
            return
        }

        val chars = manager.getCameraCharacteristics(camId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: if (front) 270 else 90
        currentFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT

        val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameAtMs < 65L) return@setOnImageAvailableListener
                lastFrameAtMs = now
                val jpeg = yuv420ImageToOrientedJpeg(img, sensorOrientation, currentFront)
                if (jpeg != null) {
                    CameraStreamHub.publishFrame(jpeg)
                }
            } catch (_: Exception) {
                // Drop malformed frame safely
            } finally {
                img.close()
            }
        }, bgHandler)

        try {
            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    startRepeatingSession(camera, reader)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                    ServerState.setLocalCamera(false, currentFront, false, false, "Camera disconnected.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    ServerState.setLocalCamera(false, currentFront, false, false, "Camera error ($error).")
                    stopSelf()
                }
            }, bgHandler)
        } catch (e: Exception) {
            ServerState.setLocalCamera(
                active = false,
                front = currentFront,
                audio = false,
                torch = false,
                error = "Unable to open camera: ${e.message}"
            )
            stopSelf()
        }
    }

    @Suppress("DEPRECATION")
    private fun startRepeatingSession(camera: CameraDevice, reader: ImageReader) {
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(reader.surface)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (!currentFront && currentTorch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
            previewBuilder = builder

            camera.createCaptureSession(
                listOf(reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(builder.build(), null, bgHandler)
                            publishCameraState()
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        ServerState.setLocalCamera(
                            active = false,
                            front = currentFront,
                            audio = false,
                            torch = false,
                            error = "Camera capture configuration failed."
                        )
                    }
                },
                bgHandler
            )
        } catch (e: Exception) {
            ServerState.setLocalCamera(
                active = false,
                front = currentFront,
                audio = false,
                torch = false,
                error = "Camera session failed: ${e.message}"
            )
        }
    }

    private fun applyTorchOnActiveSession() {
        val session = captureSession
        val builder = previewBuilder
        if (session != null && builder != null) {
            runCatching {
                builder.set(
                    CaptureRequest.FLASH_MODE,
                    if (!currentFront && currentTorch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
                session.setRepeatingRequest(builder.build(), null, bgHandler)
            }.onFailure {
                CameraTorchHelper.setRearTorch(this, !currentFront && currentTorch)
            }
        } else {
            CameraTorchHelper.setRearTorch(this, !currentFront && currentTorch)
        }
    }

    private fun updateAudioState(desiredAudio: Boolean) {
        if (desiredAudio && !hasMicPermission()) {
            currentAudio = false
            ServerState.setLocalCamera(
                active = cameraDevice != null,
                front = currentFront,
                audio = false,
                torch = currentTorch,
                error = "Grant Microphone permission in AirLink to stream live audio."
            )
            return
        }
        if (!desiredAudio && currentMicOnly) {
            currentAudio = false
            currentMicOnly = false
            stopAudioCapture()
            publishCameraState()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        currentAudio = desiredAudio
        if (ensureForegroundStarted(withAudio = currentAudio, withCamera = !currentMicOnly)) {
            if (currentAudio) {
                startAudioCapture()
            } else {
                stopAudioCapture()
            }
        } else {
            currentAudio = false
        }
        publishCameraState()
    }

    @SuppressLint("MissingPermission")
    private fun startAudioCapture() {
        if (!hasMicPermission()) return
        if (audioRunning.get()) return
        val minBuf = AudioRecord.getMinBufferSize(
            AUDIO_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        fun createRecorder(source: Int): AudioRecord? {
            val rec = runCatching {
                AudioRecord(
                    source,
                    AUDIO_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull() ?: return null
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { rec.release() }
                return null
            }
            return rec
        }

        val recorder = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            ?: createRecorder(MediaRecorder.AudioSource.MIC)
            ?: return

        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        audioRecord = recorder
        audioRunning.set(true)
        recorder.startRecording()

        audioThread = Thread {
            val buf = ByteArray(1600)
            while (audioRunning.get()) {
                val read = recorder.read(buf, 0, buf.size)
                val evenBytes = read and 1.inv()
                if (evenBytes > 0) {
                    CameraStreamHub.publishAudio(buf, evenBytes)
                }
            }
        }.apply {
            name = "AirLinkLocalMic"
            start()
        }
    }

    private fun stopAudioCapture() {
        audioRunning.set(false)
        runCatching { audioThread?.join(300) }
        audioThread = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    private fun publishCameraState() {
        ServerState.setLocalCamera(
            active = !currentMicOnly && cameraDevice != null,
            front = currentFront,
            audio = currentAudio,
            torch = currentTorch,
            error = "",
            micOnly = currentMicOnly
        )
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            mgr.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun closeCameraHardwareOnly() {
        runCatching { captureSession?.close() }
        captureSession = null
        previewBuilder = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
    }

    override fun onDestroy() {
        stopAudioCapture()
        closeCameraHardwareOnly()
        CameraStreamHub.clearAll()
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        bgHandler = null
        ServerState.setLocalCamera(active = false, front = false, audio = false, torch = false, error = "")
        super.onDestroy()
    }

    private fun yuv420ImageToOrientedJpeg(image: Image, orientationDeg: Int, isFront: Boolean): ByteArray? {
        val width = image.width
        val height = image.height
        val nv21 = yuv420ToNv21(image) ?: return null
        val yuv = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val rawBaos = ByteArrayOutputStream()
        if (!yuv.compressToJpeg(Rect(0, 0, width, height), 72, rawBaos)) {
            return null
        }
        val rawBytes = rawBaos.toByteArray()
        if (orientationDeg == 0 && !isFront) return rawBytes

        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val matrix = Matrix().apply {
            postRotate(orientationDeg.toFloat())
            if (isFront) {
                postScale(-1f, 1f)
            }
        }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (rotated !== bmp) bmp.recycle()
        val out = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, 74, out)
        rotated.recycle()
        return out.toByteArray()
    }

    private fun yuv420ToNv21(image: Image): ByteArray? {
        val w = image.width
        val h = image.height
        val ySize = w * h
        val uvSize = w * h / 4
        val nv21 = ByteArray(ySize + uvSize * 2)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        var pos = 0
        if (yRowStride == w) {
            yBuf.get(nv21, 0, ySize)
            pos = ySize
        } else {
            for (row in 0 until h) {
                yBuf.position(row * yRowStride)
                yBuf.get(nv21, pos, w)
                pos += w
            }
        }

        val uvRowStride = vPlane.rowStride
        val uvPixelStride = vPlane.pixelStride
        val halfW = w / 2
        val halfH = h / 2

        for (row in 0 until halfH) {
            for (col in 0 until halfW) {
                val vIdx = row * uvRowStride + col * uvPixelStride
                val uIdx = row * uPlane.rowStride + col * uPlane.pixelStride
                nv21[pos++] = vBuf.get(vIdx)
                nv21[pos++] = uBuf.get(uIdx)
            }
        }
        return nv21
    }

    private fun buildNotification(): Notification {
        val channelId = "airlink_local_camera"
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(channelId, "AirLink Camera & Mic", NotificationManager.IMPORTANCE_LOW)
        )
        val openIntent = PendingIntent.getActivity(
            this,
            1021,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1022,
            Intent(this, LocalCameraService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val titleText = if (currentMicOnly) {
            "AirLink One-Way Audio Active"
        } else {
            val camName = if (currentFront) "Front Camera" else "Rear Camera"
            val micLabel = if (currentAudio) " + Mic" else ""
            "AirLink $camName$micLabel Active"
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(titleText)
            .setContentText("Local Wi-Fi live feed running. Tap Stop anytime.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Camera", stopIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 1003
        const val AUDIO_SAMPLE_RATE = 16000
        const val ACTION_START = "com.airlink.transfer.LOCAL_CAM_START"
        const val ACTION_START_MIC_ONLY = "com.airlink.transfer.LOCAL_MIC_START"
        const val ACTION_STOP = "com.airlink.transfer.LOCAL_CAM_STOP"
        const val ACTION_SWITCH = "com.airlink.transfer.LOCAL_CAM_SWITCH"
        const val ACTION_TORCH = "com.airlink.transfer.LOCAL_CAM_TORCH"
        const val ACTION_AUDIO = "com.airlink.transfer.LOCAL_CAM_AUDIO"
        const val EXTRA_FRONT = "front"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_TORCH = "torch"
    }
}
