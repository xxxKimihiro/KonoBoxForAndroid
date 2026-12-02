package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.ktx.isIpAddress
import moe.matsuri.nb4a.SingBoxOptions.DNSServerOptions
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Build a sing-box 1.12+ DNS server from a legacy address string
 * (https://sing-box.sagernet.org/migration/#migrate-to-new-dns-server-formats).
 */
fun dnsServerFromAddress(
    address: String,
    tag: String,
    detour: String? = null,
    domainResolver: String? = null,
): DNSServerOptions {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) {
        throw Exception("Empty DNS address")
    }
    return DNSServerOptions().apply {
        this.tag = tag
        when {
            trimmed == "local" -> type = "local"
            trimmed == "fakeip" -> type = "fakeip"
            trimmed.startsWith("rcode://") -> {
                throw Exception("rcode DNS servers were removed in sing-box 1.14; use a predefined DNS rule")
            }
            trimmed.startsWith("dhcp://") || trimmed == "dhcp" -> {
                type = "dhcp"
                val iface = trimmed.removePrefix("dhcp://")
                if (iface.isNotEmpty() && iface != "auto" && iface != "dhcp") {
                    interface_ = iface
                }
            }
            else -> applyRemoteAddress(trimmed)
        }
        if (!detour.isNullOrBlank()) {
            this.detour = detour
        }
        if (!domainResolver.isNullOrBlank() && !server.isNullOrBlank() && !server.isIpAddress()) {
            domain_resolver = domainResolver
        }
    }
}

private fun DNSServerOptions.applyRemoteAddress(address: String) {
    val schemeSplit = address.indexOf("://")
    if (schemeSplit < 0) {
        type = "udp"
        parseHostPort(address)
        return
    }
    val scheme = address.substring(0, schemeSplit).lowercase()
    val rest = address.substring(schemeSplit + 3)
    when (scheme) {
        "udp", "tcp", "tls", "quic" -> {
            type = scheme
            parseHostPort(rest)
        }
        "https", "h3" -> {
            type = if (scheme == "h3") "h3" else "https"
            val url = address.toHttpUrlOrNull()
                ?: throw Exception("Invalid DNS URL: $address")
            server = url.host
            val defaultPort = 443
            if (url.port != defaultPort) {
                server_port = url.port
            }
            val path = url.encodedPath
            if (path.isNotBlank() && path != "/" && path != "/dns-query") {
                this.path = path
            }
        }
        else -> throw Exception("Unsupported DNS scheme: $scheme")
    }
}

private fun DNSServerOptions.parseHostPort(hostPort: String) {
    val value = hostPort.trim()
    if (value.startsWith("[")) {
        val end = value.indexOf(']')
        if (end <= 1) {
            throw Exception("Invalid DNS address: $hostPort")
        }
        server = value.substring(1, end)
        if (end + 1 < value.length) {
            if (value[end + 1] != ':') {
                throw Exception("Invalid DNS address: $hostPort")
            }
            server_port = value.substring(end + 2).toInt()
        }
        return
    }
    if (value.isIpAddress()) {
        server = value
        return
    }
    val colon = value.lastIndexOf(':')
    if (colon > 0) {
        val portPart = value.substring(colon + 1)
        if (portPart.all { it.isDigit() }) {
            server = value.substring(0, colon)
            server_port = portPart.toInt()
            return
        }
    }
    server = value
}
