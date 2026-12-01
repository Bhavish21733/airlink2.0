package com.airlink.transfer.remote.security

import android.content.Context
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.model.ChildAuthorizationConfig

/**
 * Pure policy evaluator for Child (managed) device authorization rules.
 * Kept Android-free so unit tests verify every rule without mocking Context.
 */
object ChildAuthorizationPolicy {

    data class Decision(
        val allowed: Boolean,
        val reason: String = "",
        val requireForegroundPrompt: Boolean = false
    )

    fun evaluateSessionRequest(
        config: ChildAuthorizationConfig,
        controllerDeviceId: String,
        requireTrustedController: Boolean = false
    ): Decision {
        if (config.remoteAccessPaused) {
            return Decision(
                allowed = false,
                reason = "Remote access is paused or revoked by the managed device owner."
            )
        }
        val cleanId = controllerDeviceId.trim()
        if (cleanId.isBlank()) {
            return Decision(allowed = false, reason = "Missing controller device identity.")
        }
        val allowedSet = config.allowedControllerIds.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        if (config.restrictToAllowedControllers && cleanId !in allowedSet) {
            return Decision(
                allowed = false,
                reason = "Controller device ($cleanId) is not in the approved controller list."
            )
        }
        if (requireTrustedController) {
            val trustedSet = config.trustedControllerIds.map { it.trim() }.filter { it.isNotBlank() }.toSet()
            if (cleanId !in trustedSet && cleanId !in allowedSet) {
                return Decision(
                    allowed = false,
                    requireForegroundPrompt = true,
                    reason = "Unrecognized controller device ($cleanId) requires owner approval."
                )
            }
        }
        return Decision(allowed = true)
    }

    fun evaluateScreenShareRequest(
        config: ChildAuthorizationConfig,
        captureReady: Boolean
    ): Decision {
        if (config.remoteAccessPaused) {
            return Decision(
                allowed = false,
                reason = "Remote access is paused by the managed device owner."
            )
        }
        if (!config.allowScreenSharing) {
            return Decision(
                allowed = false,
                reason = "Screen sharing is disabled on the child device."
            )
        }
        if (!captureReady) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Child device owner must approve Android's screen-capture prompt in AirLink."
            )
        }
        return Decision(allowed = true)
    }

    fun evaluateCameraRequest(
        config: ChildAuthorizationConfig,
        frontCamera: Boolean,
        includeAudio: Boolean,
        hasCameraPermission: Boolean,
        hasMicPermission: Boolean,
        isForegroundEligible: Boolean
    ): Decision {
        if (config.remoteAccessPaused) {
            return Decision(
                allowed = false,
                reason = "Remote access is paused by the managed device owner."
            )
        }
        if (frontCamera && !config.allowFrontCamera) {
            return Decision(
                allowed = false,
                reason = "Remote front camera is disabled on the managed device."
            )
        }
        if (!frontCamera && !config.allowRearCamera) {
            return Decision(
                allowed = false,
                reason = "Remote rear camera is disabled on the managed device."
            )
        }
        if (includeAudio && !config.allowOneWayMic) {
            return Decision(
                allowed = false,
                reason = "Remote microphone audio is disabled on the managed device."
            )
        }
        if (!hasCameraPermission) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Child phone has not granted Camera permission yet."
            )
        }
        if (includeAudio && !hasMicPermission) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Child phone has not granted Microphone permission yet."
            )
        }
        // Android 14/15/16 requires foreground eligibility (SYSTEM_ALERT_WINDOW does NOT authorize background FGS).
        if (!isForegroundEligible) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Android requires AirLink to be open in the foreground on the child phone to start Camera."
            )
        }
        return Decision(allowed = true)
    }

    fun evaluateAudioOnlyRequest(
        config: ChildAuthorizationConfig,
        hasMicPermission: Boolean,
        isForegroundEligible: Boolean
    ): Decision {
        if (config.remoteAccessPaused) {
            return Decision(
                allowed = false,
                reason = "Remote access is paused by the managed device owner."
            )
        }
        if (!config.allowOneWayMic) {
            return Decision(
                allowed = false,
                reason = "Remote one-way microphone is disabled on the managed device."
            )
        }
        if (!hasMicPermission) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Child phone has not granted Microphone permission yet."
            )
        }
        if (!isForegroundEligible) {
            return Decision(
                allowed = false,
                requireForegroundPrompt = true,
                reason = "Android requires AirLink to be open in the foreground on the child phone to start Microphone."
            )
        }
        return Decision(allowed = true)
    }
}

/**
 * Persists explicit child-owner authorizations in airlink_remote_prefs (excluded from cloud Auto Backup).
 */
class ChildAuthorizationStore(context: Context) {

    private val prefs = context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)

    fun load(): ChildAuthorizationConfig {
        val rawIds = prefs.getString(KEY_ALLOWED_CONTROLLERS, "").orEmpty()
        val parsedIds = rawIds.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val rawTrusted = prefs.getString(KEY_TRUSTED_CONTROLLERS, "").orEmpty()
        val parsedTrusted = rawTrusted.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return ChildAuthorizationConfig(
            allowRearCamera = prefs.getBoolean(KEY_ALLOW_REAR_CAM, true),
            allowFrontCamera = prefs.getBoolean(KEY_ALLOW_FRONT_CAM, true),
            allowOneWayMic = prefs.getBoolean(KEY_ALLOW_MIC, true),
            allowScreenSharing = prefs.getBoolean(KEY_ALLOW_SCREEN, true),
            allowedControllerIds = parsedIds,
            trustedControllerIds = parsedTrusted,
            restrictToAllowedControllers = prefs.getBoolean(KEY_RESTRICT_CONTROLLERS, false),
            remoteAccessPaused = prefs.getBoolean(KEY_PAUSED, false)
        )
    }

    fun save(config: ChildAuthorizationConfig) {
        prefs.edit()
            .putBoolean(KEY_ALLOW_REAR_CAM, config.allowRearCamera)
            .putBoolean(KEY_ALLOW_FRONT_CAM, config.allowFrontCamera)
            .putBoolean(KEY_ALLOW_MIC, config.allowOneWayMic)
            .putBoolean(KEY_ALLOW_SCREEN, config.allowScreenSharing)
            .putBoolean(KEY_RESTRICT_CONTROLLERS, config.restrictToAllowedControllers)
            .putBoolean(KEY_PAUSED, config.remoteAccessPaused)
            .putString(KEY_ALLOWED_CONTROLLERS, config.allowedControllerIds.joinToString(","))
            .putString(KEY_TRUSTED_CONTROLLERS, config.trustedControllerIds.joinToString(","))
            .apply()
        ServerState.updateRemote {
            it.copy(
                childAuth = config,
                remoteAccessAllowed = !config.remoteAccessPaused
            )
        }
    }

    fun update(transform: (ChildAuthorizationConfig) -> ChildAuthorizationConfig): ChildAuthorizationConfig {
        val next = transform(load())
        save(next)
        return next
    }

    fun toggleAllowedController(controllerId: String, allow: Boolean): ChildAuthorizationConfig {
        val clean = controllerId.trim()
        return update { cfg ->
            val updated = if (allow) {
                (cfg.allowedControllerIds + clean).filter { it.isNotBlank() }.distinct()
            } else {
                cfg.allowedControllerIds.filterNot { it == clean }
            }
            val updatedTrusted = if (allow) {
                (cfg.trustedControllerIds + clean).filter { it.isNotBlank() }.distinct()
            } else {
                cfg.trustedControllerIds.filterNot { it == clean }
            }
            cfg.copy(allowedControllerIds = updated, trustedControllerIds = updatedTrusted)
        }
    }

    fun rememberTrustedController(controllerId: String): ChildAuthorizationConfig {
        val clean = controllerId.trim()
        if (clean.isBlank()) return load()
        return update { cfg ->
            cfg.copy(
                trustedControllerIds = (cfg.trustedControllerIds + clean).distinct()
            )
        }
    }

    fun syncTrustedControllers(
        authorizedFromRegistry: List<String>,
        revokedIds: Set<String> = emptySet()
    ): ChildAuthorizationConfig {
        val cleanAuthorized = authorizedFromRegistry.map { it.trim() }.filter { it.isNotBlank() }
        return update { cfg ->
            val merged = (cfg.trustedControllerIds + cleanAuthorized)
                .filter { it.isNotBlank() && it !in revokedIds }
                .distinct()
            cfg.copy(trustedControllerIds = merged)
        }
    }

    companion object {
        private const val KEY_ALLOW_REAR_CAM = "child_auth_allow_rear_cam"
        private const val KEY_ALLOW_FRONT_CAM = "child_auth_allow_front_cam"
        private const val KEY_ALLOW_MIC = "child_auth_allow_mic"
        private const val KEY_ALLOW_SCREEN = "child_auth_allow_screen"
        private const val KEY_RESTRICT_CONTROLLERS = "child_auth_restrict_controllers"
        private const val KEY_ALLOWED_CONTROLLERS = "child_auth_allowed_controllers"
        private const val KEY_TRUSTED_CONTROLLERS = "child_auth_trusted_controllers"
        private const val KEY_PAUSED = "child_auth_remote_paused"
    }
}
