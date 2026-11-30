package com.airlink.transfer.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thread-safe broadcast hub for local Wi-Fi Camera MJPEG frames and 16kHz mono PCM microphone audio.
 */
object CameraStreamHub {
    private val lock = Any()

    @Volatile
    private var latestJpeg: ByteArray? = null

    @Volatile
    private var sequence: Long = 0L

    private val audioSubscribers = CopyOnWriteArrayList<Channel<ByteArray>>()

    fun publishFrame(jpegBytes: ByteArray) {
        synchronized(lock) {
            latestJpeg = jpegBytes
            sequence += 1L
        }
    }

    fun getLatestFrame(): Pair<Long, ByteArray?> {
        synchronized(lock) {
            return sequence to latestJpeg
        }
    }

    fun clearFrames() {
        synchronized(lock) {
            latestJpeg = null
            sequence = 0L
        }
    }

    fun subscribeAudio(): Channel<ByteArray> {
        val ch = Channel<ByteArray>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        audioSubscribers.add(ch)
        return ch
    }

    fun unsubscribeAudio(channel: Channel<ByteArray>) {
        audioSubscribers.remove(channel)
        runCatching { channel.close() }
    }

    fun publishAudio(pcmBytes: ByteArray, length: Int) {
        if (length <= 0 || audioSubscribers.isEmpty()) return
        val copy = pcmBytes.copyOf(length)
        for (ch in audioSubscribers) {
            ch.trySend(copy)
        }
    }

    fun clearAll() {
        clearFrames()
        for (ch in audioSubscribers) {
            runCatching { ch.close() }
        }
        audioSubscribers.clear()
    }
}
