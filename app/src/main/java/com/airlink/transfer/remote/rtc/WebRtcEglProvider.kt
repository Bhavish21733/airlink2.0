package com.airlink.transfer.remote.rtc

import org.webrtc.EglBase

/**
 * Shared OpenGL EGL root context used across PeerConnectionFactory and the
 * long-lived MediaProjection SurfaceTextureHelper so textures remain valid
 * when controller PeerConnections disconnect and reconnect.
 */
object WebRtcEglProvider {
    private val lock = Any()

    @Volatile
    private var instance: EglBase? = null

    val eglBase: EglBase
        get() = instance ?: synchronized(lock) {
            instance ?: EglBase.create().also { instance = it }
        }

    val eglContext: EglBase.Context
        get() = eglBase.eglBaseContext
}
