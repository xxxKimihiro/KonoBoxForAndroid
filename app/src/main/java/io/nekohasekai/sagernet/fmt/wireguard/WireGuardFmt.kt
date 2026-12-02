package io.nekohasekai.sagernet.fmt.wireguard

import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.listByLineOrComma

fun parseReserved(anyStr: String): List<Int>? {
    if (anyStr.isBlank()) return null
    try {
        val list = anyStr.listByLineOrComma()
        if (list.size == 3) {
            val ints = list.map { s ->
                s.replace("[", "")
                    .replace("]", "")
                    .replace(" ", "")
                    .toIntOrNull() ?: return decodeReservedBase64(anyStr)
            }
            return ints
        }
        return decodeReservedBase64(anyStr)
    } catch (_: Exception) {
        return null
    }
}

private fun decodeReservedBase64(anyStr: String): List<Int>? {
    return try {
        val ba = Util.b64Decode(anyStr)
        if (ba.size != 3) null else ba.map { it.toInt() and 0xFF }
    } catch (_: Exception) {
        null
    }
}

// sing-box 1.13 removed WireGuard outbound; emit an endpoint instead.
fun buildSingBoxEndpointWireguardBean(bean: WireGuardBean): SingBoxOptions.Endpoint_WireGuardOptions {
    return SingBoxOptions.Endpoint_WireGuardOptions().apply {
        type = "wireguard"
        address = bean.localAddress.listByLineOrComma()
        private_key = bean.privateKey
        mtu = bean.mtu
        peers = listOf(SingBoxOptions.Endpoint_WireGuardPeer().apply {
            address = bean.serverAddress
            port = bean.serverPort
            public_key = bean.peerPublicKey
            if (bean.peerPreSharedKey.isNotBlank()) pre_shared_key = bean.peerPreSharedKey
            allowed_ips = listOf("0.0.0.0/0", "::/0")
            parseReserved(bean.reserved)?.let { reserved = it }
        })
    }
}
