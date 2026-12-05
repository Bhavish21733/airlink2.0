package com.airlink.transfer.remote.rtc

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Pure JVM audio routing preference resolver tested without Android Context.
 */
object AudioRoutingPolicy {
    enum class RouteChoice(val wireValue: String, val label: String) {
        SPEAKER("speaker", "Speakerphone"),
        EARPIECE("earpiece", "Phone Earpiece"),
        BLUETOOTH("bluetooth", "Headset / BT")
    }

    fun resolvePreferredRoute(
        requestedRoute: String,
        hasExternalHeadset: Boolean
    ): RouteChoice {
        return when (requestedRoute.lowercase()) {
            "bluetooth" -> if (hasExternalHeadset) RouteChoice.BLUETOOTH else RouteChoice.SPEAKER
            "earpiece" -> RouteChoice.EARPIECE
            "auto" -> if (hasExternalHeadset) RouteChoice.BLUETOOTH else RouteChoice.SPEAKER
            else -> if (hasExternalHeadset && requestedRoute == "bluetooth") {
                RouteChoice.BLUETOOTH
            } else {
                RouteChoice.SPEAKER
            }
        }
    }
}

/**
 * Manages parent-side WebRTC audio playback output routing (speakerphone default for monitoring,
 * optional earpiece or Bluetooth/wired headset switching, clean AudioManager restore on disconnect).
 */
class RemoteAudioRouter(context: Context) {

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var previousMode: Int? = null
    private var activeRoute: AudioRoutingPolicy.RouteChoice = AudioRoutingPolicy.RouteChoice.SPEAKER
    private var focusRequest: AudioFocusRequest? = null

    fun applyRoute(requestedRoute: String = "speaker"): AudioRoutingPolicy.RouteChoice {
        if (previousMode == null) {
            previousMode = runCatching { audioManager.mode }.getOrNull()
        }
        requestVoiceAudioFocus()
        runCatching { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }

        val externalDevice = findExternalHeadsetDevice()
        val chosen = AudioRoutingPolicy.resolvePreferredRoute(
            requestedRoute = requestedRoute,
            hasExternalHeadset = externalDevice != null
        )
        activeRoute = chosen

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = when (chosen) {
                AudioRoutingPolicy.RouteChoice.BLUETOOTH -> externalDevice?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                AudioRoutingPolicy.RouteChoice.EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                AudioRoutingPolicy.RouteChoice.SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            val devices = audioManager.availableCommunicationDevices
            val target = devices.firstOrNull { it.type == targetType }
                ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (target != null) {
                runCatching { audioManager.setCommunicationDevice(target) }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                when (chosen) {
                    AudioRoutingPolicy.RouteChoice.SPEAKER -> {
                        audioManager.isBluetoothScoOn = false
                        audioManager.isSpeakerphoneOn = true
                    }
                    AudioRoutingPolicy.RouteChoice.EARPIECE -> {
                        audioManager.isBluetoothScoOn = false
                        audioManager.isSpeakerphoneOn = false
                    }
                    AudioRoutingPolicy.RouteChoice.BLUETOOTH -> {
                        audioManager.isSpeakerphoneOn = false
                        audioManager.isBluetoothScoOn = true
                        audioManager.startBluetoothSco()
                    }
                }
            }
        }
        return chosen
    }

    fun hasExternalHeadset(): Boolean = findExternalHeadsetDevice() != null

    fun currentRoute(): AudioRoutingPolicy.RouteChoice = activeRoute

    fun release() {
        abandonVoiceAudioFocus()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                audioManager.stopBluetoothSco()
                audioManager.isBluetoothScoOn = false
                audioManager.isSpeakerphoneOn = false
            }
        }
        previousMode?.let { prev ->
            runCatching { audioManager.mode = prev }
        }
        previousMode = null
    }

    private fun requestVoiceAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .build()
                focusRequest = req
                runCatching { audioManager.requestAudioFocus(req) }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    private fun abandonVoiceAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { req ->
                runCatching { audioManager.abandonAudioFocusRequest(req) }
            }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(null) }
        }
    }

    private fun findExternalHeadsetDevice(): AudioDeviceInfo? {
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices
        } else {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        return candidates.firstOrNull { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }
}
