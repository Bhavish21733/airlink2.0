package com.airlink.transfer.remote.security

/**
 * Pure JVM helper computing exact missing permissions without re-prompting granted ones
 * and surfacing honest guidance for Android's "Only this time" vs "While using the app" choices.
 */
object PermissionPromptPlanner {

    data class PromptPlan(
        val toRequest: List<String>,
        val shouldOpenAppSettings: Boolean = false,
        val guidanceMessage: String = ""
    )

    fun planCameraAndMicRequest(
        cameraGranted: Boolean,
        micGranted: Boolean,
        needCamera: Boolean,
        needMic: Boolean,
        cameraPermanentlyDenied: Boolean = false,
        micPermanentlyDenied: Boolean = false
    ): PromptPlan {
        val missing = mutableListOf<String>()
        var permanentlyDenied = false

        if (needCamera && !cameraGranted) {
            missing.add("android.permission.CAMERA")
            if (cameraPermanentlyDenied) permanentlyDenied = true
        }
        if (needMic && !micGranted) {
            missing.add("android.permission.RECORD_AUDIO")
            if (micPermanentlyDenied) permanentlyDenied = true
        }

        if (missing.isEmpty()) {
            return PromptPlan(
                toRequest = emptyList(),
                shouldOpenAppSettings = false,
                guidanceMessage = "Required permissions are already granted. Choose 'While using the app' (not 'Only this time') so Android remembers them."
            )
        }

        return if (permanentlyDenied) {
            PromptPlan(
                toRequest = emptyList(),
                shouldOpenAppSettings = true,
                guidanceMessage = "Android blocked further in-app prompts for this permission. Open App Settings -> Permissions and select 'While using the app'."
            )
        } else {
            PromptPlan(
                toRequest = missing,
                shouldOpenAppSettings = false,
                guidanceMessage = "Select 'While using the app' when Android asks — selecting 'Only this time' expires when AirLink leaves screen."
            )
        }
    }

    fun oemBackgroundChecklistNote(manufacturer: String): String {
        val brand = manufacturer.trim().lowercase()
        return when {
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ->
                "MIUI/HyperOS: Enable Autostart, set Battery Saver to 'No restrictions', and lock AirLink in Recents."
            brand.contains("samsung") ->
                "Samsung OneUI: Exclude AirLink from Sleeping Apps / Deep Sleeping Apps and set Battery to 'Unrestricted'."
            brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus") ->
                "ColorOS/OxygenOS: Allow Background Activity, Auto-launch, and 'Unrestricted' battery optimization."
            brand.contains("vivo") || brand.contains("iqoo") ->
                "Funtouch/OriginOS: Enable High Background Power Consumption and Autostart for AirLink."
            else ->
                "Set App Battery Usage to 'Unrestricted' in Android settings so Doze/Standby interferes less with push wakes and reconnects."
        }
    }
}
