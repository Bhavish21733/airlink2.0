package com.airlink.transfer.remote.rtc

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

object CameraTorchHelper {

    fun setRearTorch(context: Context, enabled: Boolean): Result<Boolean> {
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var rearTorchCamId: String? = null
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    rearTorchCamId = id
                    break
                }
            }
            val targetId = rearTorchCamId
                ?: return Result.failure(IllegalStateException("Rear flashlight not available on this device."))
            manager.setTorchMode(targetId, enabled)
            Result.success(enabled)
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException(
                    "Torch unavailable while camera stream holds hardware (${e.message ?: "hardware busy"})."
                )
            )
        }
    }
}
