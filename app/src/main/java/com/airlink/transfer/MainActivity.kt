package com.airlink.transfer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.airlink.transfer.billing.BillingManager
import com.airlink.transfer.remote.service.RemoteCameraService
import com.airlink.transfer.remote.service.RemoteScreenShareService
import com.airlink.transfer.remote.service.RemoteSessionService
import com.airlink.transfer.service.ScreenMirrorService
import com.airlink.transfer.ui.AirLinkApp

class MainActivity : ComponentActivity() {

    private lateinit var billingManager: BillingManager
    private var pendingFileCallback: ((List<Uri>) -> Unit)? = null
    private var pendingCameraStart: Triple<Boolean, Boolean, String>? = null
    private var isDarkMode by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camRequest = pendingCameraStart
        if (camRequest != null) {
            pendingCameraStart = null
            val camGranted = results[Manifest.permission.CAMERA] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (camGranted) {
                startRemoteCameraService(camRequest.first, camRequest.second, camRequest.third)
            } else {
                RemoteSessionService.reportCameraRejected("Camera permission denied by user.")
            }
        }
    }

    private val screenMirrorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenMirrorService::class.java).apply {
                putExtra(ScreenMirrorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenMirrorService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    private val remoteScreenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, RemoteScreenShareService::class.java).apply {
                putExtra(RemoteScreenShareService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RemoteScreenShareService.EXTRA_RESULT_DATA, result.data)
                putExtra(RemoteScreenShareService.EXTRA_CONTINUOUS_MODE, false)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            RemoteSessionService.activeInstance?.stopRemoteScreenShare()
        }
    }

    private val armChildScreenLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, RemoteScreenShareService::class.java).apply {
                putExtra(RemoteScreenShareService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RemoteScreenShareService.EXTRA_RESULT_DATA, result.data)
                putExtra(RemoteScreenShareService.EXTRA_CONTINUOUS_MODE, true)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        pendingFileCallback?.invoke(uris)
        pendingFileCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val uiPrefs = getSharedPreferences("airlink_ui_prefs", Context.MODE_PRIVATE)
        isDarkMode = uiPrefs.getBoolean("dark_mode", false)

        billingManager = BillingManager(this)
        billingManager.startConnection()

        RemoteSessionService.onCameraConsentApproved = { front, audio, resolution ->
            handleCameraConsentApproved(front, audio, resolution)
        }

        requestNeededPermissions()

        val airLightPalette = lightColorScheme(
            primary = Color(0xFF3B5BDB),
            onPrimary = Color.White,
            secondary = Color(0xFF00A884),
            onSecondary = Color.White,
            background = Color(0xFFF5F7FB),
            onBackground = Color(0xFF111827),
            surface = Color.White,
            onSurface = Color(0xFF111827),
            surfaceVariant = Color(0xFFEEF2F8),
            onSurfaceVariant = Color(0xFF4B5563)
        )
        val airDarkPalette = darkColorScheme(
            primary = Color(0xFF5C7CFA),
            secondary = Color(0xFF00C896),
            background = Color(0xFF0B1120),
            surface = Color(0xFF131C31)
        )

        setContent {
            MaterialTheme(
                colorScheme = if (isDarkMode) airDarkPalette else airLightPalette
            ) {
                AirLinkApp(
                    billingManager = billingManager,
                    isDarkMode = isDarkMode,
                    onToggleDarkMode = { next ->
                        isDarkMode = next
                        uiPrefs.edit().putBoolean("dark_mode", next).apply()
                    },
                    onRequestScreenMirror = { launchScreenMirrorPrompt() },
                    onRequestRemoteScreenShare = { launchRemoteScreenPrompt() },
                    onArmChildScreenMirror = { launchArmChildScreenPrompt() },
                    onRequestMediaPermissions = { requestNeededPermissions() },
                    onRequestCameraMicPermissions = {
                        permissionLauncher.launch(
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                        )
                    },
                    onPickFilesToSend = { callback ->
                        pendingFileCallback = callback
                        pickFilesLauncher.launch("*/*")
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RemoteSessionService.isAppInForeground = true
    }

    override fun onStop() {
        RemoteSessionService.isAppInForeground = false
        super.onStop()
    }

    override fun onDestroy() {
        billingManager.endConnection()
        super.onDestroy()
    }

    private fun handleCameraConsentApproved(front: Boolean, includeAudio: Boolean, resolution: String) {
        val camOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val micOk = !includeAudio || ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        if (camOk && micOk) {
            startRemoteCameraService(front, includeAudio, resolution)
        } else {
            pendingCameraStart = Triple(front, includeAudio, resolution)
            val perms = mutableListOf(Manifest.permission.CAMERA)
            if (includeAudio) perms.add(Manifest.permission.RECORD_AUDIO)
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    private fun startRemoteCameraService(front: Boolean, includeAudio: Boolean, resolution: String) {
        val intent = Intent(this, RemoteCameraService::class.java).apply {
            putExtra(RemoteCameraService.EXTRA_FRONT, front)
            putExtra(RemoteCameraService.EXTRA_AUDIO, includeAudio)
            putExtra(RemoteCameraService.EXTRA_RESOLUTION, resolution)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun launchScreenMirrorPrompt() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenMirrorLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun launchRemoteScreenPrompt() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        remoteScreenShareLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun launchArmChildScreenPrompt() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        armChildScreenLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun requestNeededPermissions() {
        val candidates = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            candidates.add(Manifest.permission.POST_NOTIFICATIONS)
            candidates.add(Manifest.permission.READ_MEDIA_IMAGES)
            candidates.add(Manifest.permission.READ_MEDIA_VIDEO)
            candidates.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            candidates.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                candidates.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        val missing = candidates.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
