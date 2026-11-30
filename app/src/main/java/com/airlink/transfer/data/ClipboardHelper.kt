package com.airlink.transfer.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.airlink.transfer.model.ServerState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ClipboardHelper {

    fun setClipboardText(context: Context, text: String) {
        ServerState.setClipboardText(text)
        runOnMain {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("AirLink", text))
        }
    }

    fun readClipboardText(context: Context): String {
        var result = ServerState.state.value.clipboardText
        runOnMain {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val clipStr = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
                if (clipStr.isNotBlank()) {
                    result = clipStr
                    ServerState.setClipboardText(clipStr)
                }
            }
        }
        return result
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }
}
