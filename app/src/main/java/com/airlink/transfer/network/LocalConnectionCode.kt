package com.airlink.transfer.network

import java.math.BigInteger

/**
 * Encodes and decodes a short Wi-Fi Connection Code containing an IPv4 address, port, and 4-digit PIN.
 * Makes Phone-to-Phone pairing on the same Wi-Fi simple without typing raw IP URLs.
 */
data class LocalConnectionInfo(
    val host: String,
    val port: Int,
    val pin: String
) {
    val baseUrl: String get() = "http://$host:$port"
}

object LocalConnectionCode {
    private const val PREFIX = "AL"
    private const val DEFAULT_PORT = 8080

    fun encode(urlOrHost: String, pin: String): String? {
        val parsed = parseHostPort(urlOrHost) ?: return null
        val cleanPin = pin.filter { it.isDigit() }
        if (cleanPin.length != 4) return null
        val pinInt = cleanPin.toIntOrNull() ?: return null
        val octets = parsed.first.split(".")
        if (octets.size != 4) return null
        val ipNums = octets.map { it.toIntOrNull() ?: return null }
        if (ipNums.any { it !in 0..255 }) return null

        val ip32 = ((ipNums[0].toLong() shl 24) or
            (ipNums[1].toLong() shl 16) or
            (ipNums[2].toLong() shl 8) or
            ipNums[3].toLong())

        return if (parsed.second == DEFAULT_PORT) {
            // Pack 32-bit IPv4 + 14-bit PIN (< 10000) + 1 check bit -> short 10-char Base36 code
            val packed = BigInteger.valueOf(ip32).shiftLeft(14).or(BigInteger.valueOf(pinInt.toLong()))
            val raw = packed.toString(36).uppercase().padStart(10, '0')
            "$PREFIX-${raw.take(5)}-${raw.drop(5)}"
        } else {
            val packed = BigInteger.valueOf(ip32)
                .shiftLeft(16).or(BigInteger.valueOf(parsed.second.toLong()))
                .shiftLeft(14).or(BigInteger.valueOf(pinInt.toLong()))
            val raw = packed.toString(36).uppercase().padStart(13, '0')
            "$PREFIX-${raw.take(4)}-${raw.drop(4).take(4)}-${raw.drop(8)}"
        }
    }

    fun decode(rawInput: String): LocalConnectionInfo? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null

        val cleaned = trimmed.uppercase().replace(Regex("[^A-Z0-9]"), "")
        val payload = if (cleaned.startsWith(PREFIX)) cleaned.removePrefix(PREFIX) else cleaned
        if (payload.length in 9..14 && !trimmed.contains(".")) {
            return runCatching {
                val value = BigInteger(payload, 36)
                val mask14 = BigInteger.valueOf(0x3FFFL)
                val pinVal = value.and(mask14).toInt()
                if (pinVal !in 1000..9999) return@runCatching null

                val shifted = value.shiftRight(14)
                val (ipLong, port) = if (payload.length <= 10) {
                    shifted.toLong() to DEFAULT_PORT
                } else {
                    val p = shifted.and(BigInteger.valueOf(0xFFFFL)).toInt()
                    shifted.shiftRight(16).toLong() to p
                }
                if (port !in 1..65535) return@runCatching null
                val host = "${(ipLong shr 24) and 0xFF}.${(ipLong shr 16) and 0xFF}.${(ipLong shr 8) and 0xFF}.${ipLong and 0xFF}"
                LocalConnectionInfo(host, port, pinVal.toString().padStart(4, '0'))
            }.getOrNull()
        }

        // Also accept "192.168.1.20:8080#1234" or "http://192.168.1.20:8080 1234"
        val parts = trimmed.split('#', ' ', '@').filter { it.isNotBlank() }
        if (parts.size == 2) {
            val hp = parseHostPort(parts[0]) ?: return null
            val pin = parts[1].filter { it.isDigit() }
            if (pin.length == 4) return LocalConnectionInfo(hp.first, hp.second, pin)
        }
        return null
    }

    private fun parseHostPort(input: String): Pair<String, Int>? {
        val noScheme = input.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
        val host = noScheme.substringBefore(":")
        val portStr = noScheme.substringAfter(":", DEFAULT_PORT.toString())
        val port = portStr.toIntOrNull() ?: return null
        if (host.split(".").size != 4) return null
        return host to port
    }
}
