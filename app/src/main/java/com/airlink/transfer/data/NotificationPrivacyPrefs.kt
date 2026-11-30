package com.airlink.transfer.data

import android.content.Context
import com.airlink.transfer.model.SyncedNotification

data class NotificationPrivacyConfig(
    val syncEnabled: Boolean = true,
    val hideSensitiveBody: Boolean = false,
    val excludedPackages: Set<String> = emptySet()
)

object NotificationPrivacyFilter {
    fun filterForRemote(
        item: SyncedNotification,
        config: NotificationPrivacyConfig
    ): SyncedNotification? {
        if (!config.syncEnabled) return null
        if (item.packageName.isNotBlank() && config.excludedPackages.contains(item.packageName)) {
            return null
        }
        return if (config.hideSensitiveBody) {
            item.copy(text = "Hidden by notification privacy setting")
        } else {
            item
        }
    }
}

class NotificationPrivacyPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("airlink_notif_privacy", Context.MODE_PRIVATE)

    fun load(): NotificationPrivacyConfig {
        return NotificationPrivacyConfig(
            syncEnabled = prefs.getBoolean("sync_enabled", true),
            hideSensitiveBody = prefs.getBoolean("hide_body", false),
            excludedPackages = prefs.getStringSet("excluded_pkgs", emptySet())?.toSet() ?: emptySet()
        )
    }

    fun setSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("sync_enabled", enabled).apply()
    }

    fun setHideSensitiveBody(hide: Boolean) {
        prefs.edit().putBoolean("hide_body", hide).apply()
    }

    fun toggleExcludedPackage(pkg: String) {
        val current = load().excludedPackages.toMutableSet()
        if (!current.add(pkg)) current.remove(pkg)
        prefs.edit().putStringSet("excluded_pkgs", current).apply()
    }
}
