package com.airlink.transfer.service

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object ScreenStreamHub {
    private val latestJpeg = AtomicReference<ByteArray?>(null)
    private val frameSequence = AtomicLong(0L)

    fun publishFrame(jpeg: ByteArray) {
        latestJpeg.set(jpeg)
        frameSequence.incrementAndGet()
    }

    fun clear() {
        latestJpeg.set(null)
        frameSequence.set(0L)
    }

    fun getLatestFrame(): Pair<Long, ByteArray?> = frameSequence.get() to latestJpeg.get()
}
