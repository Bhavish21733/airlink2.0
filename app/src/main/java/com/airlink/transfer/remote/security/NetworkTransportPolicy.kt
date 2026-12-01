package com.airlink.transfer.remote.security

import java.net.URI

/**
 * Enforces transport security in Kotlin:
 * - Cloud API, Firebase, GitHub update, and signaling URLs must use HTTPS or WSS.
 * - Cleartext HTTP/WS is permitted ONLY for local Wi-Fi / LAN RFC1918, link-local, or loopback hosts.
 */
object NetworkTransportPolicy {

    fun isSecureRemoteUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        return when (scheme) {
            "https", "wss" -> true
            "http", "ws" -> isLocalLanOrLoopbackHost(host)
            else -> false
        }
    }

    fun isAllowedLanHttpUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        return (scheme == "http" || scheme == "https") && isLocalLanOrLoopbackHost(host)
    }

    fun isLocalLanOrLoopbackHost(host: String): Boolean {
        val clean = host.trim().trimStart('[').trimEnd(']').lowercase()
        if (clean == "localhost" || clean == "::1" || clean.endsWith(".local")) return true
        val parts = clean.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it < 0 || it > 255 }) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 127 -> true // 127.0.0.0/8 loopback
            a == 10 -> true // 10.0.0.0/8 RFC1918
            a == 192 && b == 168 -> true // 192.168.0.0/16 RFC1918
            a == 172 && b in 16..31 -> true // 172.16.0.0/12 RFC1918
            a == 169 && b == 254 -> true // 169.254.0.0/16 link-local / hotspot
            else -> false
        }
    }
}
