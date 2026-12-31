package io.nekohasekai.sagernet.bg

import android.os.Build
import android.util.Base64
import android.util.Log
import com.easytier.jni.EasyTierJNI
import com.easytier.jni.SocketProtector
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.utils.Subnet
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Manages the embedded EasyTier native instance (Plan B: in-process JNI with
 * `no_tun = true`, built-in loopback SOCKS5 portal, and VpnService.protect(fd)
 * callback so EasyTier shares KonoBox's single Android VpnService exit).
 */
object EasyTierManager {

    const val INSTANCE_NAME = "konobox"
    const val OUTBOUND_TAG = "easytier"
    const val DEFAULT_VIRTUAL_CIDR = "10.144.144.0/24"
    const val DEFAULT_PEER = "tcp://public.easytier.top:11010"

    data class WireGuardPortalParams(
        val listenPort: Int,
        val virtualIpCidr: String,
        val clientAddress: String,
        val serverPrivateKey: String,
        val serverPublicKey: String,
        val clientPrivateKey: String,
        val clientName: String,
    )

    private val lock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var lastError: String? = null

    private var portalParams: WireGuardPortalParams? = null

    /**
     * Ensures a local WireGuard VPN portal configuration for EasyTier when a static
     * IPv4 CIDR and non-empty network_secret are configured (and custom TOML doesn't
     * already declare its own [vpn_portal_config]).
     *
     * EasyTier's built-in SOCKS5 gateway only forwards TCP (allow_udp = false); using
     * its native WireGuard portal + sing-box's WireGuard FlowOutbound endpoint gives
     * full L3 TCP/UDP/ICMP access (e.g. Parsec, Moonlight streaming) without colliding
     * with TUN's endpoint_independent UDP NAT table.
     */
    fun ensureWireGuardPortal(): WireGuardPortalParams? = synchronized(lock) {
        val custom = DataStore.easytierCustomToml.removePrefix("\uFEFF").trim()
        if (custom.isNotEmpty() && hasCustomVpnPortalSection(custom)) {
            portalParams = null
            return@synchronized null
        }

        val secret = if (custom.isNotEmpty()) {
            extractNetworkSecret(custom)
        } else {
            DataStore.easytierNetworkSecret.trim()
        }
        if (secret.isEmpty()) {
            portalParams = null
            return@synchronized null
        }

        val rawIpv4 = if (custom.isNotEmpty()) {
            extractTopLevelStringKey(custom, "ipv4")
        } else {
            DataStore.easytierIpv4.trim()
        }
        val validated = validatePortalIpv4(rawIpv4)
        if (validated == null) {
            portalParams = null
            return@synchronized null
        }
        val (virtualIpCidr, clientAddress) = validated

        val rawHostname = if (custom.isNotEmpty()) {
            extractTopLevelStringKey(custom, "hostname")
        } else {
            DataStore.easytierHostname.trim()
        }
        val clientName = sanitizePortalClientName(rawHostname)

        val existing = portalParams
        if (existing != null &&
            existing.virtualIpCidr == virtualIpCidr &&
            existing.clientName == clientName
        ) {
            return@synchronized existing
        }

        val listenPort = allocateFreeUdpPort()
        val serverPrivBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        // Clamp once up-front so serverPrivBytes is both the exact HKDF master key
        // and the clamped X25519 scalar used by EasyTier's boringtun StaticSecret.
        serverPrivBytes[0] = (serverPrivBytes[0].toInt() and 248).toByte()
        serverPrivBytes[31] = ((serverPrivBytes[31].toInt() and 127) or 64).toByte()
        val serverPubBytes = x25519BasePoint(serverPrivBytes)
        val clientPrivBytes = deriveEasyTierPortalClientKey(serverPrivBytes, clientName)

        val created = WireGuardPortalParams(
            listenPort = listenPort,
            virtualIpCidr = virtualIpCidr,
            clientAddress = clientAddress,
            serverPrivateKey = Base64.encodeToString(serverPrivBytes, Base64.NO_WRAP),
            serverPublicKey = Base64.encodeToString(serverPubBytes, Base64.NO_WRAP),
            clientPrivateKey = Base64.encodeToString(clientPrivBytes, Base64.NO_WRAP),
            clientName = clientName,
        )
        portalParams = created
        created
    }

    /**
     * Ensures a free local loopback port is assigned for EasyTier's SOCKS5 portal
     * before sing-box config generation (used as fallback when WireGuard portal
     * cannot be enabled, e.g. DHCP mode or empty network secret).
     */
    fun ensureLocalPort(): Int = synchronized(lock) {
        val current = DataStore.easytierSocksPort
        if (current in 1024..65535) {
            return current
        }
        val port = allocateFreeLoopbackPort()
        DataStore.easytierSocksPort = port
        port
    }

    private fun allocateFreeLoopbackPort(): Int {
        return try {
            ServerSocket(0).use { it.localPort }
        } catch (e: Exception) {
            Logs.w("EasyTier: failed to allocate dynamic port, falling back to 11080", e)
            11080
        }
    }

    private fun allocateFreeUdpPort(): Int {
        return try {
            DatagramSocket(0).use { it.localPort }
        } catch (e: Exception) {
            Logs.w("EasyTier: failed to allocate dynamic UDP port, falling back to 51821", e)
            51821
        }
    }

    fun start(vpnService: VpnService?): Unit = synchronized(lock) {
        if (!DataStore.isEasyTierConfigured()) return@synchronized

        if (!EasyTierJNI.isAvailable()) {
            val reason = EasyTierJNI.getLoadError()?.message ?: "libeasytier_android_jni.so not found"
            val msg = "EasyTier native library unavailable: $reason"
            lastError = msg
            throw IllegalStateException(msg)
        }

        // Stop any stale instance first, keeping ports/keys already baked into sing-box.
        stopLocked(resetPort = false)

        val portal = ensureWireGuardPortal()
        val socksPort = if (portal == null) ensureLocalPort() else 0
        val toml = buildToml(socksPort, portal)

        if (vpnService != null) {
            EasyTierJNI.setSocketProtector(SocketProtector { fd ->
                vpnService.protect(fd)
            })
        } else {
            EasyTierJNI.setSocketProtector(null)
        }

        try {
            val parseRc = EasyTierJNI.parseConfig(toml)
            if (parseRc != 0) {
                val err = EasyTierJNI.getLastError() ?: "Invalid EasyTier TOML configuration"
                throw IllegalArgumentException(err)
            }
            val rc = EasyTierJNI.runNetworkInstance(toml)
            if (rc != 0) {
                val err = EasyTierJNI.getLastError() ?: "Failed to start EasyTier instance"
                throw IllegalStateException(err)
            }
            running = true
            lastError = null
            val routes = routeCidrs()
            val transportDesc = if (portal != null) {
                "wireguard-portal=0.0.0.0:${portal.listenPort}(client=${portal.clientName}@${portal.virtualIpCidr})"
            } else {
                "socks5=0.0.0.0:$socksPort"
            }
            val msg = "EasyTier started (instance=$INSTANCE_NAME, $transportDesc, " +
                "routes=$routes, bypassLan=${DataStore.bypassLan}, " +
                "proxyApps=${DataStore.proxyApps}, bypass=${DataStore.bypass}, " +
                "bypassPerApp=${DataStore.easytierBypassPerApp})"
            Logs.i(msg)
            Log.i("EasyTierManager", msg)
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            Log.e("EasyTierManager", "EasyTier failed to start", t)
            runCatching { EasyTierJNI.stopAllInstances() }
            runCatching { EasyTierJNI.setSocketProtector(null) }
            running = false
            throw t
        }
    }

    fun stop() = synchronized(lock) {
        stopLocked(resetPort = true)
    }

    private fun stopLocked(resetPort: Boolean = true) {
        if (!EasyTierJNI.isAvailable()) {
            running = false
            if (resetPort) {
                portalParams = null
                DataStore.easytierSocksPort = 0
            }
            return
        }
        if (running) {
            runCatching {
                EasyTierJNI.deleteNetworkInstance(INSTANCE_NAME)
                EasyTierJNI.stopAllInstances()
            }.onFailure { Logs.w("EasyTier stop error", it) }
        }
        runCatching { EasyTierJNI.setSocketProtector(null) }
        running = false
        if (resetPort) {
            lastError = null
            portalParams = null
            DataStore.easytierSocksPort = 0
        }
    }

    fun configuredNetworkName(): String {
        val custom = DataStore.easytierCustomToml.removePrefix("\uFEFF").trim()
        if (custom.isNotEmpty()) {
            val match = Regex("""(?m)^\s*network_name\s*=\s*["']([^"']+)["']""").find(custom)
            if (match != null) return match.groupValues[1].trim()
        }
        return DataStore.easytierNetworkName.trim()
    }

    /**
     * Collects a JSON status snapshot from the in-process EasyTier instance for the UI
     * (bridged across processes via ISagerNetService.getEasyTierStatusJson).
     */
    fun collectStatusJson(): String = synchronized(lock) {
        val root = JSONObject()
        val configured = DataStore.isEasyTierConfigured()
        val jniAvailable = EasyTierJNI.isAvailable()
        root.put("configured", configured)
        root.put("running", running)
        root.put("jniAvailable", jniAvailable)
        root.put("instanceName", INSTANCE_NAME)
        root.put("networkName", configuredNetworkName())
        root.put("socksPort", DataStore.easytierSocksPort)
        portalParams?.let {
            root.put("transport", "wireguard")
            root.put("portalPort", it.listenPort)
            root.put("portalVirtualIp", it.virtualIpCidr)
        } ?: root.put("transport", "socks5")
        root.put("bypassPerApp", DataStore.easytierBypassPerApp)
        root.put("routes", JSONArray(routeCidrs()))
        lastError?.let { root.put("lastError", it) }

        if (running && jniAvailable) {
            val raw = runCatching { EasyTierJNI.collectNetworkInfos(16) }
                .onFailure { Log.w("EasyTierManager", "collectNetworkInfos failed", it) }
                .getOrNull()
            if (!raw.isNullOrBlank()) {
                runCatching { JSONObject(raw) }
                    .onSuccess { root.put("rawInfos", it) }
                    .onFailure { Log.w("EasyTierManager", "Failed to parse collectNetworkInfos JSON", it) }
            }
        }
        root.toString()
    }

    fun buildToml(socksPort: Int, portal: WireGuardPortalParams? = null): String {
        val custom = DataStore.easytierCustomToml.trim()
        if (custom.isNotEmpty()) {
            return normalizeCustomToml(custom, socksPort, portal)
        }

        val sb = StringBuilder()
        sb.appendLine("instance_name = \"${escapeToml(INSTANCE_NAME)}\"")

        val hostname = DataStore.easytierHostname.trim().ifEmpty {
            Build.MODEL?.replace(Regex("[^A-Za-z0-9-]"), "-")?.trim('-')?.ifEmpty { "konobox" }
                ?: "konobox"
        }
        sb.appendLine("hostname = \"${escapeToml(hostname)}\"")

        if (portal != null) {
            // Virtual IP is owned by the attached WireGuard portal client; keep the host node
            // without a virtual IP so EasyTier's portal validation accepts the client address.
            sb.appendLine("dhcp = false")
        } else {
            val ipv4 = DataStore.easytierIpv4.trim()
            if (ipv4.isNotEmpty()) {
                val formattedIpv4 = if (ipv4.contains('/')) ipv4 else "$ipv4/24"
                sb.appendLine("ipv4 = \"${escapeToml(formattedIpv4)}\"")
                sb.appendLine("dhcp = false")
            } else {
                sb.appendLine("dhcp = true")
            }
        }

        sb.appendLine("listeners = []")
        if (portal == null && socksPort > 0) {
            // Bind wildcard 0.0.0.0 instead of 127.0.0.1: EasyTier's setup_socket2_ext() resolves
            // non-unspecified bind IPs to an interface ("lo") and invokes setsockopt(SO_BINDTODEVICE),
            // which fails with EPERM (os error 1) on non-root Android. sing-box still connects via 127.0.0.1.
            sb.appendLine("socks5_proxy = \"socks5://0.0.0.0:$socksPort\"")
        }
        sb.appendLine()
        sb.appendLine("[network_identity]")
        sb.appendLine("network_name = \"${escapeToml(DataStore.easytierNetworkName.trim())}\"")
        sb.appendLine("network_secret = \"${escapeToml(DataStore.easytierNetworkSecret.trim())}\"")

        val peers = parseListEntries(DataStore.easytierPeers)
        for (peer in peers) {
            sb.appendLine()
            sb.appendLine("[[peer]]")
            sb.appendLine("uri = \"${escapeToml(peer)}\"")
        }

        sb.appendLine()
        sb.appendLine("[flags]")
        sb.appendLine("no_tun = true")
        if (portal != null) {
            appendWireGuardPortalToml(sb, portal)
        }
        return sb.toString()
    }

    /**
     * Ensures user-supplied custom TOML uses KonoBox's managed instance_name,
     * local WireGuard VPN portal (or loopback socks5_proxy fallback), and `no_tun = true`
     * so it shares KonoBox's TUN.
     */
    internal fun normalizeCustomToml(
        raw: String,
        socksPort: Int,
        portal: WireGuardPortalParams? = null,
    ): String {
        val cleaned = deduplicateDualStackListeners(raw.removePrefix("\uFEFF"))
        val lines = cleaned.lines()
        val filtered = ArrayList<String>(lines.size + 4)
        val tableHeaderRegex = Regex("""^\s*\[.+]\s*(#.*)?$""")
        val flagsHeaderRegex = Regex("""^\s*\[\s*flags\s*]\s*(#.*)?$""")
        val topManagedKeyRegex = if (portal != null) {
            Regex("""^\s*(?:instance_name|socks5_proxy|ipv4|dhcp)\s*=""")
        } else {
            Regex("""^\s*(?:instance_name|socks5_proxy)\s*=""")
        }
        val noTunKeyRegex = Regex("""^\s*(?:no_tun|noTun)\s*=""")
        var inTable = false
        var inFlags = false
        var sawFlags = false
        var insertedNoTun = false

        for (line in lines) {
            if (tableHeaderRegex.matches(line)) {
                if (inFlags && !insertedNoTun) {
                    filtered.add("no_tun = true")
                    insertedNoTun = true
                }
                inTable = true
                inFlags = flagsHeaderRegex.matches(line)
                if (inFlags) sawFlags = true
                filtered.add(line)
                continue
            }

            if (!inTable) {
                if (topManagedKeyRegex.containsMatchIn(line)) continue
            } else if (inFlags) {
                if (noTunKeyRegex.containsMatchIn(line)) continue
            }
            filtered.add(line)
        }

        if (inFlags && !insertedNoTun) {
            filtered.add("no_tun = true")
            insertedNoTun = true
        }

        val sb = StringBuilder()
        sb.appendLine("instance_name = \"${escapeToml(INSTANCE_NAME)}\"")
        if (portal != null) {
            sb.appendLine("dhcp = false")
        } else if (socksPort > 0) {
            // Use 0.0.0.0 so EasyTier skips SO_BINDTODEVICE ("lo") which returns EPERM on non-root Android.
            sb.appendLine("socks5_proxy = \"socks5://0.0.0.0:$socksPort\"")
        }
        for (line in filtered) {
            sb.appendLine(line)
        }
        if (!sawFlags) {
            sb.appendLine()
            sb.appendLine("[flags]")
            sb.appendLine("no_tun = true")
        }
        if (portal != null) {
            appendWireGuardPortalToml(sb, portal)
        }
        return sb.toString()
    }

    private fun appendWireGuardPortalToml(sb: StringBuilder, portal: WireGuardPortalParams) {
        sb.appendLine()
        sb.appendLine("[vpn_portal_config]")
        sb.appendLine("wireguard_listen = \"0.0.0.0:${portal.listenPort}\"")
        sb.appendLine("wireguard_private_key = \"${escapeToml(portal.serverPrivateKey)}\"")
        sb.appendLine()
        sb.appendLine("[[vpn_portal_config.clients]]")
        sb.appendLine("name = \"${escapeToml(portal.clientName)}\"")
        sb.appendLine("virtual_ip = \"${escapeToml(portal.virtualIpCidr)}\"")
    }

    /**
     * Returns all IPv4/IPv6 CIDRs that should route through EasyTier:
     * - the local EasyTier virtual network CIDR (derived from ipv4/dhcp/ipv6 or default 10.144.144.0/24)
     * - manual remote `routes = [...]` declared in custom TOML
     * - any additional remote/subnet proxy CIDRs configured by the user in Settings
     */
    fun routeCidrs(): List<String> {
        val cidrs = LinkedHashSet<String>()
        val custom = DataStore.easytierCustomToml.removePrefix("\uFEFF").trim()

        var addedPrimaryV4 = false
        if (custom.isNotEmpty()) {
            // Custom TOML takes precedence over the individual form fields (same as buildToml).
            val tomlIpv4 = extractTopLevelStringKey(custom, "ipv4")
            val tomlDhcpCidr = extractTopLevelStringKey(custom, "dhcp")
            val primaryV4 = tomlIpv4.ifEmpty { tomlDhcpCidr }
            if (primaryV4.isNotEmpty()) {
                val normalized = normalizeCidr(
                    if (primaryV4.contains('/')) primaryV4 else "$primaryV4/24"
                )
                if (normalized != null) {
                    cidrs.add(normalized)
                    addedPrimaryV4 = true
                }
            }
            val tomlIpv6 = extractTopLevelStringKey(custom, "ipv6")
            if (tomlIpv6.isNotEmpty()) {
                val normalizedV6 = normalizeCidr(
                    if (tomlIpv6.contains('/')) tomlIpv6 else "$tomlIpv6/64"
                )
                if (normalizedV6 != null) {
                    cidrs.add(normalizedV6)
                }
            }
            for (route in extractTopLevelStringArray(custom, "routes")) {
                val normalized = normalizeCidr(route)
                if (normalized != null) {
                    cidrs.add(normalized)
                }
            }
        } else {
            val configuredIpv4 = DataStore.easytierIpv4.trim()
            if (configuredIpv4.isNotEmpty()) {
                val normalized = normalizeCidr(
                    if (configuredIpv4.contains('/')) configuredIpv4 else "$configuredIpv4/24"
                )
                if (normalized != null) {
                    cidrs.add(normalized)
                    addedPrimaryV4 = true
                }
            }
        }

        if (!addedPrimaryV4) {
            cidrs.add(DEFAULT_VIRTUAL_CIDR)
        }

        for (entry in parseListEntries(DataStore.easytierRouteCidrs)) {
            val normalized = normalizeCidr(entry)
            if (normalized != null) {
                cidrs.add(normalized)
            }
        }

        return cidrs.toList()
    }

    /**
     * Returns non-IP hostnames from EasyTier peer URIs (and STUN servers if configured)
     * so sing-box resolves them via dns-direct rather than FakeDNS or a broken proxy node.
     */
    fun peerHostnames(): List<String> {
        val hosts = LinkedHashSet<String>()
        val uris = ArrayList<String>()
        val custom = DataStore.easytierCustomToml.removePrefix("\uFEFF").trim()
        if (custom.isNotEmpty()) {
            val uriRegex = Regex("""(?m)^\s*uri\s*=\s*["']([^"']+)["']""")
            for (match in uriRegex.findAll(custom)) {
                uris.add(match.groupValues[1])
            }
            for (stun in extractTopLevelStringArray(custom, "stun_servers") +
                extractTopLevelStringArray(custom, "tcp_stun_servers") +
                extractTopLevelStringArray(custom, "stun_servers_v6")
            ) {
                val host = stun.substringBefore(':').trim()
                if (host.isNotEmpty() && !host.isIpAddress()) {
                    hosts.add(host)
                }
            }
        } else {
            uris.addAll(parseListEntries(DataStore.easytierPeers))
        }
        for (rawUri in uris) {
            val host = runCatching { URI(rawUri).host }.getOrNull()?.trim()
            if (!host.isNullOrEmpty() && !host.isIpAddress()) {
                hosts.add(host)
            }
        }
        return hosts.toList()
    }

    private fun topLevelSection(toml: String): String {
        val sb = StringBuilder()
        val tableHeaderRegex = Regex("""^\s*\[.+]\s*(#.*)?$""")
        for (line in toml.lines()) {
            if (tableHeaderRegex.matches(line)) break
            sb.appendLine(line)
        }
        return sb.toString()
    }

    private fun extractTopLevelStringKey(toml: String, key: String): String {
        if (toml.isBlank()) return ""
        val header = topLevelSection(toml)
        val match = Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*["']([^"']+)["']""").find(header)
        return match?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractTopLevelStringArray(toml: String, key: String): List<String> {
        if (toml.isBlank()) return emptyList()
        val header = topLevelSection(toml)
        val arrayMatch = Regex(
            """(?ms)^\s*${Regex.escape(key)}\s*=\s*\[(.*?)]"""
        ).find(header) ?: return emptyList()
        val body = arrayMatch.groupValues[1]
            .lines()
            .joinToString("\n") { it.substringBefore('#') }
        val itemRegex = Regex("""["']([^"']+)["']""")
        return itemRegex.findAll(body).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
    }

    private fun parseListEntries(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split('\n', ',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    /**
     * Converts an IP or CIDR string into a canonical masked network CIDR string
     * (e.g. "10.144.144.5/24" -> "10.144.144.0/24") suitable for both sing-box
     * route rules and Android VpnService.Builder.addRoute().
     */
    fun normalizeCidr(raw: String): String? {
        val subnet = Subnet.fromString(raw.trim()) ?: return null
        val bytes = subnet.address.address.copyOf()
        val prefix = subnet.prefixSize
        var i = prefix / 8
        if (prefix % 8 > 0 && i < bytes.size) {
            val mask = (0xFF shl (8 - (prefix % 8))) and 0xFF
            bytes[i] = (bytes[i].toInt() and mask).toByte()
            i++
        }
        while (i < bytes.size) {
            bytes[i] = 0
            i++
        }
        val maskedAddr = InetAddress.getByAddress(bytes).hostAddress ?: return null
        return "$maskedAddr/$prefix"
    }

    /**
     * On Android/Linux, listing both `<scheme>://0.0.0.0:<port>` and `<scheme>://[::]:<port>`
     * in `listeners` causes the IPv6 wildcard bind to fail with EADDRINUSE (os error 98) and
     * retry every 100ms. Drop the conflicting `[::]:<port>` duplicate when `0.0.0.0:<port>`
     * is already present for the same scheme and port.
     */
    private fun findListenersArraySpan(header: String): Pair<Int, Int>? {
        val startMatch = Regex("""(?m)^\s*listeners\s*=\s*\[""").find(header) ?: return null
        val openBracketIdx = startMatch.range.last
        var inDouble = false
        var inSingle = false
        var escaped = false
        var inComment = false
        var i = openBracketIdx + 1
        while (i < header.length) {
            val c = header[i]
            when {
                inComment -> if (c == '\n') inComment = false
                inDouble -> {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') inDouble = false
                }
                inSingle -> if (c == '\'') inSingle = false
                c == '#' -> inComment = true
                c == '"' -> inDouble = true
                c == '\'' -> inSingle = true
                c == ']' -> return openBracketIdx to i
            }
            i++
        }
        return null
    }

    private fun deduplicateDualStackListeners(toml: String): String {
        val normalized = toml.replace("\r\n", "\n")
        val header = topLevelSection(normalized)
        if (header.isBlank()) return toml
        val (openIdx, closeIdx) = findListenersArraySpan(header) ?: return toml
        val body = header.substring(openIdx + 1, closeIdx)
            .lines()
            .joinToString("\n") { it.substringBefore('#') }
        val items = Regex("""["']([^"']+)["']""")
            .findAll(body)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (items.size < 2) return toml

        val wildcardRegex = Regex("""^([a-zA-Z0-9+.-]+)://(0\.0\.0\.0|\[::]):(\d+)$""")
        val v4Wildcards = HashSet<Pair<String, String>>()
        for (item in items) {
            val m = wildcardRegex.matchEntire(item) ?: continue
            if (m.groupValues[2] == "0.0.0.0") {
                v4Wildcards.add(m.groupValues[1].lowercase() to m.groupValues[3])
            }
        }
        if (v4Wildcards.isEmpty()) return toml

        val deduped = items.filter { item ->
            val m = wildcardRegex.matchEntire(item) ?: return@filter true
            !(m.groupValues[2] == "[::]" && (m.groupValues[1].lowercase() to m.groupValues[3]) in v4Wildcards)
        }
        if (deduped.size == items.size) return toml

        val replacement = "[${deduped.joinToString(", ") { "\"${escapeToml(it)}\"" }}]"
        return normalized.substring(0, openIdx) + replacement + normalized.substring(closeIdx + 1)
    }

    private fun hasCustomVpnPortalSection(toml: String): Boolean =
        Regex("""(?m)^\s*\[{1,2}\s*vpn_portal_config(?:\.|\s*])""").containsMatchIn(toml)

    private fun extractNetworkSecret(toml: String): String {
        val tableHeaderRegex = Regex("""^\s*\[.+]\s*(#.*)?$""")
        val netIdentityRegex = Regex("""^\s*\[\s*network_identity\s*]\s*(#.*)?$""")
        val secretRegex = Regex("""^\s*network_secret\s*=\s*["']([^"']*)["']""")
        var inNetIdentity = false
        for (line in toml.lines()) {
            if (tableHeaderRegex.matches(line)) {
                inNetIdentity = netIdentityRegex.matches(line)
                continue
            }
            if (inNetIdentity) {
                val m = secretRegex.find(line)
                if (m != null) return m.groupValues[1].trim()
            }
        }
        return ""
    }

    private fun validatePortalIpv4(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withPrefix = if (trimmed.contains('/')) trimmed else "$trimmed/24"
        val subnet = Subnet.fromString(withPrefix) ?: return null
        val bytes = subnet.address.address
        val prefix = subnet.prefixSize
        if (bytes.size != 4 || prefix !in 1..30) return null
        val ipInt = ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        val mask = (-1 shl (32 - prefix))
        val networkAddr = ipInt and mask
        val broadcastAddr = networkAddr or mask.inv()
        if (ipInt == networkAddr || ipInt == broadcastAddr) return null
        val host = subnet.address.hostAddress ?: return null
        return "$host/$prefix" to "$host/32"
    }

    private fun sanitizePortalClientName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9-]"), "-")
            .trim('-')
            .take(63)
            .trimEnd('-')
        return cleaned.ifEmpty { "konobox" }
    }

    // Matches easytier/src/vpn_portal/wireguard.rs::derive_named_key (RFC 5869 HKDF-SHA256).
    private fun deriveEasyTierPortalClientKey(master: ByteArray, clientName: String): ByteArray {
        val domain = "wireguard-client".toByteArray(Charsets.UTF_8)
        val nameBytes = clientName.toByteArray(Charsets.UTF_8)
        val info = ByteBuffer.allocate(4 + domain.size + 4 + nameBytes.size + 1)
            .putInt(domain.size)
            .put(domain)
            .putInt(nameBytes.size)
            .put(nameBytes)
            .put(1.toByte())
            .array()
        val prk = hmacSha256("easytier/wireguard-portal/v1".toByteArray(Charsets.UTF_8), master)
        return hmacSha256(prk, info)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    // RFC 7748 X25519 basepoint scalar multiplication (portable to Android minSdk 21).
    private fun x25519BasePoint(secret: ByteArray): ByteArray {
        val p = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        val a24 = BigInteger.valueOf(121665)
        val k = secret.copyOf(32)
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val scalar = BigInteger(1, k.reversedArray())

        val x1 = BigInteger.valueOf(9)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (scalar.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(p)
            val aa = a.multiply(a).mod(p)
            val b = x2.subtract(z2).mod(p)
            val bb = b.multiply(b).mod(p)
            val e = aa.subtract(bb).mod(p)
            val c = x3.add(z3).mod(p)
            val d = x3.subtract(z3).mod(p)
            val da = d.multiply(a).mod(p)
            val cb = c.multiply(b).mod(p)
            val daPlusCb = da.add(cb).mod(p)
            val daMinusCb = da.subtract(cb).mod(p)
            x3 = daPlusCb.multiply(daPlusCb).mod(p)
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(p)).mod(p)
            x2 = aa.multiply(bb).mod(p)
            z2 = e.multiply(aa.add(a24.multiply(e)).mod(p)).mod(p)
        }
        if (swap != 0) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val res = x2.multiply(z2.modPow(p.subtract(BigInteger.valueOf(2)), p)).mod(p)
        val be = res.toByteArray()
        val out = ByteArray(32)
        var srcIdx = be.size - 1
        var dstIdx = 0
        while (srcIdx >= 0 && dstIdx < 32) {
            out[dstIdx] = be[srcIdx]
            srcIdx--
            dstIdx++
        }
        return out
    }

    private fun escapeToml(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
