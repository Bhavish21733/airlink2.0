package com.airlink.transfer.remote.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.model.ScreenCaptureMode
import com.airlink.transfer.remote.rtc.ProjectionLifecycleManager
import com.airlink.transfer.remote.rtc.WebRtcEglProvider
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * Owns the Android foreground mediaProjection service, the single MediaProjection grant,
 * and the single VirtualDisplay + SurfaceTextureHelper pipeline.
 *
 * Supports:
 * - Mode A (STANDARD): Single-session capture torn down as soon as screen viewing/session stops.
 * - Mode B (CONTINUOUS): Explicitly started by the managed-device owner from an active AirLink
 *   screen, maintaining the single VirtualDisplay across controller disconnects/reconnects without
 *   ever calling createVirtualDisplay() more than once per MediaProjection.
 */
class RemoteScreenShareService : Service() {

    private val captureLock = Any()

    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var captureSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var currentWidth: Int = 720
    private var currentHeight: Int = 1280
    private var currentDensityDpi: Int = DisplayMetrics.DENSITY_HIGH
    private var maxWidthCap: Int = 720

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            tearDownAll(reason = "Screen sharing was stopped by Android system.")
            stopSelf()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0) {
                resizeCaptureTo(width, height)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            tearDownAll(reason = if (intent == null) "Capture cleared after process restart." else "Screen sharing stopped.")
            stopSelf()
            return START_NOT_STICKY
        }

        val continuousMode = intent.getBooleanExtra(EXTRA_CONTINUOUS_MODE, false) ||
            intent.getBooleanExtra(EXTRA_ARM_ONLY, false)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            tearDownAll(reason = "Screen capture permission was not granted.")
            stopSelf()
            return START_NOT_STICKY
        }

        val captureMode = if (continuousMode) ScreenCaptureMode.CONTINUOUS else ScreenCaptureMode.STANDARD
        val notification = buildNotification(captureMode)
        promoteToForeground(notification)

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            tearDownAll(reason = "Unable to obtain MediaProjection.")
            stopSelf()
            return START_NOT_STICKY
        }

        startSingleProjectionPipeline(projection, captureMode)
        return START_NOT_STICKY
    }

    // Validated across all 4 variant merged manifests by CI gate; avoids AGP 8.13.2 Lint bug #336738732 in play flavor.
    @SuppressLint("ForegroundServiceType")
    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayMetricsAndResize()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        tearDownAll(reason = "Cleared screen sharing after app task removal.")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        tearDownAll(reason = "Screen sharing service stopped.")
        super.onDestroy()
    }

    private fun startSingleProjectionPipeline(projection: MediaProjection, captureMode: ScreenCaptureMode) {
        synchronized(captureLock) {
            tearDownInternalLocked()

            activeService = this
            activeProjection = projection
            lifecycleManager.onProjectionGranted(captureMode)

            val helper = SurfaceTextureHelper.create(
                "AirLinkProjectionCapture",
                WebRtcEglProvider.eglContext
            )
            surfaceTextureHelper = helper
            projection.registerCallback(projectionCallback, helper.handler)

            val (w, h, density) = computeDisplayMetrics()
            currentWidth = w
            currentHeight = h
            currentDensityDpi = density

            val action = lifecycleManager.acquireCaptureSession()
            if (action != ProjectionLifecycleManager.AcquireAction.CREATE_SINGLE_VIRTUAL_DISPLAY_AND_ATTACH) {
                tearDownInternalLocked()
                stopSelf()
                return
            }

            helper.setTextureSize(w, h)
            val surf = Surface(helper.surfaceTexture)
            captureSurface = surf

            virtualDisplay = projection.createVirtualDisplay(
                "AirLinkRemoteScreen",
                w,
                h,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surf,
                null,
                helper.handler
            )

            helper.startListening(object : VideoSink {
                override fun onFrame(frame: VideoFrame?) {
                    if (frame == null) return
                    val sink = activeSubscriber ?: return
                    runCatching { sink.onFrameCaptured(frame) }
                }
            })

            registerDisplayListenerLocked(helper)

            // Wait for RemoteSessionService to explicitly attach if a session is live; in Mode B continuous,
            // standby begins armed with VirtualDisplay already created once and waiting with zero CPU encoding.
            lifecycleManager.onRemoteStreamStopped()

            clearArmedPrefs(applicationContext)
            ServerState.updateRemote {
                it.copy(
                    isScreenMirrorArmed = true,
                    screenCaptureMode = captureMode,
                    errorMessage = ""
                )
            }
        }

        RemoteSessionService.onScreenShareServiceStarted(captureMode == ScreenCaptureMode.CONTINUOUS)
    }

    private fun registerDisplayListenerLocked(helper: SurfaceTextureHelper) {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager = dm
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    refreshDisplayMetricsAndResize()
                }
            }
        }
        displayListener = listener
        dm.registerDisplayListener(listener, helper.handler)
    }

    private fun refreshDisplayMetricsAndResize() {
        val (w, h, density) = computeDisplayMetrics()
        synchronized(captureLock) {
            if (virtualDisplay == null) return
            if (w == currentWidth && h == currentHeight && density == currentDensityDpi) return
            currentWidth = w
            currentHeight = h
            currentDensityDpi = density
            surfaceTextureHelper?.setTextureSize(w, h)
            runCatching { virtualDisplay?.resize(w, h, density) }
        }
    }

    private fun resizeCaptureTo(rawWidth: Int, rawHeight: Int) {
        val scaled = scalePair(rawWidth, rawHeight, maxWidthCap)
        val w = scaled.first
        val h = scaled.second
        synchronized(captureLock) {
            if (virtualDisplay == null) return
            if (w == currentWidth && h == currentHeight) return
            currentWidth = w
            currentHeight = h
            surfaceTextureHelper?.setTextureSize(w, h)
            runCatching { virtualDisplay?.resize(w, h, currentDensityDpi) }
        }
    }

    private fun attachSubscriberInternal(observer: CapturerObserver): Boolean {
        synchronized(captureLock) {
            if (activeProjection == null || virtualDisplay == null || surfaceTextureHelper == null) {
                return false
            }
            val action = lifecycleManager.acquireCaptureSession()
            if (action == ProjectionLifecycleManager.AcquireAction.REQUIRE_CONSENT) {
                return false
            }
            activeSubscriber?.let { prev ->
                if (prev !== observer) {
                    runCatching { prev.onCapturerStopped() }
                }
            }
            activeSubscriber = observer
            runCatching { observer.onCapturerStarted(true) }
            return true
        }
    }

    private fun detachSubscriberInternal(observer: CapturerObserver?, endRemoteView: Boolean) {
        val shouldStopService: Boolean
        synchronized(captureLock) {
            val current = activeSubscriber
            if (observer == null || current === observer) {
                activeSubscriber = null
                runCatching { current?.onCapturerStopped() }
            }
            shouldStopService = if (endRemoteView) {
                lifecycleManager.onRemoteStreamStopped() == ProjectionLifecycleManager.StopAction.FULL_TEARDOWN
            } else {
                false
            }
        }
        if (shouldStopService) {
            tearDownAll(reason = "Standard screen-sharing session ended.")
            stopSelf()
        }
    }

    private fun tearDownAll(reason: String) {
        synchronized(captureLock) {
            tearDownInternalLocked()
        }
        clearArmedPrefs(applicationContext)
        ServerState.updateRemote {
            it.copy(
                isScreenMirrorArmed = false,
                isRemoteScreenActive = false,
                screenCaptureMode = ScreenCaptureMode.STANDARD,
                statusMessage = reason
            )
        }
    }

    private fun tearDownInternalLocked() {
        val prevSub = activeSubscriber
        activeSubscriber = null
        runCatching { prevSub?.onCapturerStopped() }

        displayListener?.let { listener ->
            runCatching { displayManager?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        displayManager = null

        runCatching { surfaceTextureHelper?.stopListening() }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { captureSurface?.release() }
        captureSurface = null

        activeProjection?.let { proj ->
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }
        activeProjection = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        lifecycleManager.onOwnerStopOrRevokedOrProcessReset()
        if (activeService === this) {
            activeService = null
        }
    }

    private fun computeDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val rawW: Int
        val rawH: Int
        val density: Int

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            rawW = bounds.width()
            rawH = bounds.height()
            density = resources.configuration.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            rawW = dm.widthPixels
            rawH = dm.heightPixels
            density = dm.densityDpi
        }

        val (w, h) = scalePair(rawW, rawH, maxWidthCap)
        return Triple(w, h, density.coerceAtLeast(DisplayMetrics.DENSITY_LOW))
    }

    private fun scalePair(rawW: Int, rawH: Int, maxW: Int): Pair<Int, Int> {
        val safeW = rawW.coerceAtLeast(320)
        val safeH = rawH.coerceAtLeast(320)
        val clampedW = if (safeW > maxW) maxW else safeW
        val scaledH = ((safeH.toLong() * clampedW) / safeW).toInt().coerceAtLeast(320)
        // Align to even pixel dimensions for hardware H264/VP8 encoders
        return (clampedW and 1.inv()) to (scaledH and 1.inv())
    }

    private fun buildNotification(mode: ScreenCaptureMode): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirLink Remote Screen Share",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RemoteScreenShareService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (mode == ScreenCaptureMode.CONTINUOUS) {
            "Continuous Screen Sharing Enabled"
        } else {
            "Screen Sharing Active"
        }
        val text = if (mode == ScreenCaptureMode.CONTINUOUS) {
            "Visibly active for authorized parent reconnects (uses battery). Tap Stop to revoke."
        } else {
            "Your screen is shared for this session only. Tap Stop anytime."
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "airlink_remote_screen"
        const val NOTIFICATION_ID = 4102
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ARM_ONLY = "arm_only"
        const val EXTRA_CONTINUOUS_MODE = "continuous_mode"
        const val ACTION_STOP = "com.airlink.transfer.remote.STOP_SCREEN_SHARE"

        private val lifecycleManager = ProjectionLifecycleManager()

        @Volatile
        private var activeService: RemoteScreenShareService? = null

        @Volatile
        var activeProjection: MediaProjection? = null
            private set

        @Volatile
        private var activeSubscriber: CapturerObserver? = null

        fun isCaptureReady(): Boolean {
            val s = activeService ?: return false
            return activeProjection != null && s.virtualDisplay != null
        }

        fun currentMode(): ScreenCaptureMode? = lifecycleManager.snapshot().mode

        fun currentDimensions(): Pair<Int, Int> {
            val s = activeService ?: return 720 to 1280
            return s.currentWidth to s.currentHeight
        }

        fun createVirtualDisplayInvocationCount(): Int =
            lifecycleManager.snapshot().createVirtualDisplayCount

        fun attachSubscriber(observer: CapturerObserver): Boolean {
            return activeService?.attachSubscriberInternal(observer) ?: false
        }

        fun detachSubscriber(observer: CapturerObserver?, endRemoteView: Boolean) {
            activeService?.detachSubscriberInternal(observer, endRemoteView)
        }

        fun setQualityPreset(preset: String) {
            val targetMaxWidth = when (preset.lowercase()) {
                "low" -> 480
                "high" -> 1080
                else -> 720
            }
            activeService?.let { svc ->
                svc.maxWidthCap = targetMaxWidth
                svc.refreshDisplayMetricsAndResize()
            }
        }

        fun stopIfStandardMode(context: Context) {
            if (currentMode() == ScreenCaptureMode.STANDARD) {
                stopAll(context)
            }
        }

        fun stopAll(context: Context) {
            clearArmedPrefs(context)
            val stopIntent = Intent(context, RemoteScreenShareService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(stopIntent) }
            activeService?.tearDownAll("Screen sharing stopped.")
        }

        fun clearArmedPrefs(context: Context) {
            // Never persist armed screen-share state across process death or device reboot.
            context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
                .edit()
                .remove("screen_mirror_armed")
                .remove("continuous_screen_armed")
                .apply()
            lifecycleManager.onOwnerStopOrRevokedOrProcessReset()
            ServerState.updateRemote {
                it.copy(
                    isScreenMirrorArmed = false,
                    isRemoteScreenActive = false,
                    screenCaptureMode = ScreenCaptureMode.STANDARD
                )
            }
        }
    }
}
