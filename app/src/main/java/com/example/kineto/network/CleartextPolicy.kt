package com.example.kineto.network

import java.net.URL

/**
 * Cleartext HTTP is allowed only on the local network: loopback, link-local and the
 * private IPv4/IPv6 ranges, plus `.local` names. Android's network_security_config can
 * match host names and single IP addresses, but not IP ranges, so every outgoing HTTP
 * connection checks this policy before it opens.
 */
object CleartextPolicy {

    /** True when [url] is HTTPS, or is HTTP to a local-network host. */
    fun allows(url: URL): Boolean {
        if (!url.protocol.equals("http", ignoreCase = true)) return true
        return isLocalHost(url.host.orEmpty())
    }

    /** Parses [rawUrl] and applies [allows]. A broken URL is never allowed. */
    fun allows(rawUrl: String): Boolean =
        runCatching { allows(URL(rawUrl)) }.getOrDefault(false)

    /** True for loopback, link-local, `.local` names and RFC 1918 private addresses. */
    fun isLocalHost(host: String): Boolean {
        val raw = host.trim().lowercase().trim('[', ']')
        if (raw.isEmpty()) return false
        if (raw == "localhost" || raw.endsWith(".local")) return true
        if (raw.contains(':')) {
            return raw == "::1" ||
                raw.startsWith("fe80:") ||
                raw.startsWith("fc") ||
                raw.startsWith("fd")
        }
        val parts = raw.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        val first = octets[0]
        val second = octets[1]
        return when {
            first == 10 -> true
            first == 127 -> true
            first == 169 && second == 254 -> true
            first == 172 && second in 16..31 -> true
            first == 192 && second == 168 -> true
            else -> false
        }
    }
}
